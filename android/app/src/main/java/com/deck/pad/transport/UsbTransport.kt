package com.deck.pad.transport

import android.os.Build
import com.deck.pad.model.SettingsStore
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * USB Transport over ADB:
 * - Android 5.0+ (API >= 21): connects outbound to 127.0.0.1:5005 via `adb reverse tcp:5005 tcp:5005`.
 * - Android 4.4 (API < 21, e.g. Galaxy Tab 4): binds ServerSocket on 127.0.0.1:5005 so Windows
 *   companion connects in via `adb forward tcp:<hostPort> tcp:5005`.
 */
class UsbTransport(
    private val settings: SettingsStore,
    private val deviceName: String,
    private val port: Int = Protocol.DEFAULT_TCP_PORT
) : Transport {

    override val name: String = "USB"

    @Volatile
    override var state: TransportState = TransportState.DISCONNECTED
        private set

    @Volatile
    override var statusDetail: String = "Idle"
        private set

    override val latency: LatencyTracker = LatencyTracker()

    private val running = AtomicBoolean(false)
    private val reconnectRequested = AtomicBoolean(false)
    private val queue = FrameSendQueue(capacity = 128, maxFrameSize = 64)
    private val moveSeq = AtomicInteger(1)
    private val scrollSeq = AtomicInteger(1)

    @Volatile
    private var listener: TransportListener? = null

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeServerSocket: ServerSocket? = null

    @Volatile
    private var workerThread: Thread? = null

    override fun start(listener: TransportListener) {
        this.listener = listener
        if (running.compareAndSet(false, true)) {
            queue.open()
            workerThread = Thread(::runLoop, "DeckPad-USB").apply { start() }
        } else {
            notifyState(state, statusDetail)
        }
    }

    override fun stop() {
        running.set(false)
        queue.close()
        closeSockets()
        workerThread?.interrupt()
        workerThread = null
        latency.reset()
        notifyState(TransportState.DISCONNECTED, "USB stopped")
    }

    override fun reconnect() {
        reconnectRequested.set(true)
        closeSockets()
    }

    private fun useForwardListenMode(): Boolean {
        return when (settings.usbMode) {
            SettingsStore.UsbMode.AUTO -> Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP
            SettingsStore.UsbMode.ADB_FORWARD -> true
            SettingsStore.UsbMode.ADB_REVERSE -> false
        }
    }

    private fun runLoop() {
        while (running.get()) {
            reconnectRequested.set(false)
            val forwardMode = useForwardListenMode()
            var sock: Socket? = null
            try {
                sock = if (forwardMode) {
                    acceptViaAdbForward()
                } else {
                    connectViaAdbReverse()
                }
                if (sock == null || !running.get()) continue
                runSession(sock)
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (running.get() && !reconnectRequested.get()) {
                    notifyState(TransportState.DISCONNECTED, "USB waiting for companion...")
                }
            } finally {
                closeQuiet(sock)
                activeSocket = null
            }

            if (running.get() && !reconnectRequested.get()) {
                try {
                    Thread.sleep(650L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun connectViaAdbReverse(): Socket? {
        notifyState(TransportState.CONNECTING, "USB waiting (adb reverse)")
        val s = Socket()
        activeSocket = s
        s.tcpNoDelay = true
        s.keepAlive = true
        s.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1200)
        return s
    }

    private fun acceptViaAdbForward(): Socket? {
        notifyState(TransportState.LISTENING, "USB listening 127.0.0.1:$port (adb forward)")
        val srv = ServerSocket()
        srv.reuseAddress = true
        srv.soTimeout = 1000
        srv.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        activeServerSocket = srv
        try {
            while (running.get() && !reconnectRequested.get()) {
                try {
                    val s = srv.accept()
                    s.tcpNoDelay = true
                    s.keepAlive = true
                    activeSocket = s
                    return s
                } catch (_: SocketTimeoutException) {
                    // Check loop flags and continue waiting
                }
            }
            return null
        } finally {
            closeQuiet(srv)
            activeServerSocket = null
        }
    }

    private fun runSession(sock: Socket) {
        sock.soTimeout = 2200
        val out = sock.getOutputStream()
        val dis = DataInputStream(BufferedInputStream(sock.getInputStream(), 4096))

        // Handshake: client always initiates OP_HELLO
        val helloBuf = ByteArray(128)
        val helloLen = Protocol.writeHello(helloBuf, 2, Build.VERSION.SDK_INT, deviceName)
        Protocol.putU16(helloBuf, 0, helloLen)
        out.write(helloBuf, 0, helloLen + 2)
        out.flush()

        // Expect OP_HELLO_ACK
        val ackLen = dis.readUnsignedShort()
        if (ackLen <= 0 || ackLen > 256) throw IOException("Invalid handshake length")
        val ackBuf = ByteArray(ackLen)
        dis.readFully(ackBuf)
        if (ackBuf[0] != Protocol.OP_HELLO_ACK) throw IOException("Expected HELLO_ACK")

        var hostName = "Windows"
        if (ackLen >= 4) {
            val hostLen = ackBuf[3].toInt() and 0xFF
            if (4 + hostLen <= ackLen) {
                hostName = String(ackBuf, 4, hostLen, Charsets.UTF_8)
            }
        }

        queue.clear()
        latency.reset()
        val modeTag = if (useForwardListenMode()) "USB Forward" else "USB Reverse"
        notifyState(TransportState.CONNECTED, "$modeTag · $hostName")

        val sessionAlive = AtomicBoolean(true)
        val readerThread = Thread({
            val rxBuf = ByteArray(64)
            try {
                while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
                    val len = dis.readUnsignedShort()
                    if (len <= 0 || len > rxBuf.size) throw IOException("Bad frame len $len")
                    dis.readFully(rxBuf, 0, len)
                    if (rxBuf[0] == Protocol.OP_LATENCY_ACK && len >= 9) {
                        val probeId = Protocol.getI32(rxBuf, 1)
                        val serverWorkUs = Protocol.getI32(rxBuf, 5).toLong() and 0xFFFFFFFFL
                        latency.recordAck(probeId, serverWorkUs, System.nanoTime())
                    } else if (rxBuf[0] == Protocol.OP_ACTIVE_APP && len >= 2) {
                        val nameLen = rxBuf[1].toInt() and 0xFF
                        if (2 + nameLen <= len) {
                            val exe = String(rxBuf, 2, nameLen, Charsets.UTF_8)
                            listener?.onActiveAppChanged(exe)
                        }
                    }
                }
            } catch (_: EOFException) {
            } catch (_: Exception) {
            } finally {
                sessionAlive.set(false)
                queue.clear()
                closeQuiet(sock)
            }
        }, "DeckPad-USB-Rx").apply { start() }

        writeLoop(out, sessionAlive)
        sessionAlive.set(false)
        closeQuiet(sock)
        try {
            readerThread.join(300L)
        } catch (_: InterruptedException) {
        }
        if (running.get() && !reconnectRequested.get()) {
            notifyState(TransportState.DISCONNECTED, "USB disconnected")
        }
    }

    private fun writeLoop(out: OutputStream, sessionAlive: AtomicBoolean) {
        val txBuf = ByteArray(72)
        val meta = LongArray(2)
        var lastTxNs = System.nanoTime()
        while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
            val payloadLen = queue.takeFrame(txBuf, 400L, meta)
            if (payloadLen < 0) break
            val nowNs = System.nanoTime()
            if (payloadLen == 0) {
                if (nowNs - lastTxNs >= 380_000_000L) {
                    val probeId = latency.maybeStartProbe(nowNs, 0, force = true, minIntervalMs = 200L)
                    val pingLen = Protocol.writePing(txBuf, 2, probeId)
                    Protocol.putU16(txBuf, 0, pingLen)
                    out.write(txBuf, 0, pingLen + 2)
                    out.flush()
                    lastTxNs = nowNs
                }
                continue
            }

            val op = txBuf[2]
            if (op == Protocol.OP_MOVE || op == Protocol.OP_SCROLL || op == Protocol.OP_BUTTON || op == Protocol.OP_KEY) {
                val entryNs = meta[0]
                val ageMs = meta[1].toInt()
                val encodeUs = if (entryNs > 0L) ((nowNs - entryNs) / 1000L).coerceIn(0L, 250_000L).toInt() else 0
                val totalClientAgeUs = ageMs * 1000 + encodeUs
                val probeId = latency.maybeStartProbe(
                    nowNs = nowNs,
                    clientAgeUs = totalClientAgeUs,
                    force = (op == Protocol.OP_BUTTON || op == Protocol.OP_KEY),
                    minIntervalMs = 20L
                )
                val probeOffset = when (op) {
                    Protocol.OP_MOVE, Protocol.OP_SCROLL -> 2 + 9
                    Protocol.OP_BUTTON -> 2 + 3
                    Protocol.OP_KEY -> 2 + 6
                    else -> -1
                }
                if (probeOffset > 0) {
                    Protocol.putI32(txBuf, probeOffset, probeId)
                    Protocol.putI32(txBuf, probeOffset + 4, totalClientAgeUs)
                }
            }

            Protocol.putU16(txBuf, 0, payloadLen)
            out.write(txBuf, 0, payloadLen + 2)
            out.flush()
            lastTxNs = nowNs
        }
    }

    override fun sendMove(dx: Int, dy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueMove(
            seq = moveSeq.getAndIncrement(),
            dx = dx,
            dy = dy,
            entryNs = touchEntryNs,
            ageMs = FrameSendQueue.computeEventAgeMs(eventTimeMs)
        )
    }

    override fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueScroll(
            seq = scrollSeq.getAndIncrement(),
            sx = sx,
            sy = sy,
            entryNs = touchEntryNs,
            ageMs = FrameSendQueue.computeEventAgeMs(eventTimeMs)
        )
    }

    override fun sendZoom(phase: Int, delta: Int) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueZoom(phase, delta)
    }

    override fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueButton(btn, down, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
    }

    override fun sendKey(
        vk: Int,
        scan: Int,
        down: Boolean,
        extended: Boolean,
        touchEntryNs: Long,
        eventTimeMs: Long
    ) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueKey(vk, scan, down, extended, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
    }

    override fun sendCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueCombo(vks, scans, extendeds, count)
    }

    override fun sendReleaseAll() {
        if (state != TransportState.CONNECTED) return
        queue.enqueueReleaseAll()
    }

    private fun notifyState(newState: TransportState, detail: String) {
        state = newState
        statusDetail = detail
        listener?.onStateChanged(newState, detail)
    }

    private fun closeSockets() {
        closeQuiet(activeSocket)
        activeSocket = null
        closeQuiet(activeServerSocket)
        activeServerSocket = null
    }

    private fun closeQuiet(s: Socket?) {
        try {
            s?.close()
        } catch (_: Exception) {
        }
    }

    private fun closeQuiet(s: ServerSocket?) {
        try {
            s?.close()
        } catch (_: Exception) {
        }
    }
}
