package com.deck.pad.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bluetooth RFCOMM/SPP fallback transport (API 19+, ideal for Galaxy Tab 4 on Android 4.4-5.x).
 * Talks directly to companion/bt_spp.py over standard SPP UUID 00001101-0000-1000-8000-00805F9B34FB.
 */
class BtSppTransport(
    private val context: Context,
    private val targetDevice: BluetoothDevice,
    private val deviceName: String
) : Transport {

    override val name: String = "BT SPP"

    @Volatile
    override var state: TransportState = TransportState.DISCONNECTED
        private set

    @Volatile
    override var statusDetail: String = "BT SPP idle"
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
    private var activeSocket: BluetoothSocket? = null

    @Volatile
    private var workerThread: Thread? = null

    override fun start(listener: TransportListener) {
        this.listener = listener
        if (!BtHelper.hasConnectPermission(context)) {
            notifyState(TransportState.DISCONNECTED, "Grant Bluetooth permission")
            return
        }
        if (running.compareAndSet(false, true)) {
            queue.open()
            workerThread = Thread(::runLoop, "DeckPad-BT-SPP").apply { start() }
        } else {
            notifyState(state, statusDetail)
        }
    }

    override fun stop() {
        running.set(false)
        queue.close()
        closeQuiet(activeSocket)
        activeSocket = null
        workerThread?.interrupt()
        workerThread = null
        latency.reset()
        notifyState(TransportState.DISCONNECTED, "BT SPP stopped")
    }

    override fun reconnect() {
        reconnectRequested.set(true)
        closeQuiet(activeSocket)
        activeSocket = null
    }

    @SuppressLint("MissingPermission")
    private fun runLoop() {
        val targetLabel = BtHelper.deviceName(context, targetDevice)
        while (running.get()) {
            reconnectRequested.set(false)
            var sock: BluetoothSocket? = null
            try {
                notifyState(TransportState.CONNECTING, "BT SPP -> $targetLabel...")
                BtHelper.getAdapter(context)?.cancelDiscovery()
                sock = connectRfcomm(targetDevice)
                activeSocket = sock
                runSession(sock, targetLabel)
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (running.get() && !reconnectRequested.get()) {
                    notifyState(TransportState.DISCONNECTED, "BT SPP retry: ${e.message ?: "failed"}")
                }
            } finally {
                closeQuiet(sock)
                activeSocket = null
            }

            if (running.get() && !reconnectRequested.get()) {
                try {
                    Thread.sleep(1000L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectRfcomm(dev: BluetoothDevice): BluetoothSocket {
        try {
            val s = dev.createRfcommSocketToServiceRecord(SPP_UUID)
            s.connect()
            return s
        } catch (primaryErr: Exception) {
            // Fallback for older Broadcom/Samsung stacks (e.g. Tab 4) where SDP channel lookup stalls
            try {
                val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                val fallback = m.invoke(dev, 4) as BluetoothSocket
                fallback.connect()
                return fallback
            } catch (_: Exception) {
                throw primaryErr
            }
        }
    }

    private fun runSession(sock: BluetoothSocket, targetLabel: String) {
        val out = sock.outputStream
        val dis = DataInputStream(BufferedInputStream(sock.inputStream, 4096))

        val helloBuf = ByteArray(128)
        val helloLen = Protocol.writeHello(helloBuf, 2, Build.VERSION.SDK_INT, deviceName)
        Protocol.putU16(helloBuf, 0, helloLen)
        out.write(helloBuf, 0, helloLen + 2)
        out.flush()

        val ackLen = dis.readUnsignedShort()
        if (ackLen <= 0 || ackLen > 256) throw IOException("Bad handshake len")
        val ackBuf = ByteArray(ackLen)
        dis.readFully(ackBuf)
        if (ackBuf[0] != Protocol.OP_HELLO_ACK) throw IOException("Expected HELLO_ACK")

        var hostName = targetLabel
        if (ackLen >= 4) {
            val hLen = ackBuf[3].toInt() and 0xFF
            if (4 + hLen <= ackLen) hostName = String(ackBuf, 4, hLen, Charsets.UTF_8)
        }

        queue.clear()
        latency.reset()
        notifyState(TransportState.CONNECTED, "BT SPP · $hostName")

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
                        val workUs = Protocol.getI32(rxBuf, 5).toLong() and 0xFFFFFFFFL
                        latency.recordAck(probeId, workUs, System.nanoTime())
                    } else if (rxBuf[0] == Protocol.OP_ACTIVE_APP && len >= 2) {
                        val nameLen = rxBuf[1].toInt() and 0xFF
                        if (2 + nameLen <= len) {
                            listener?.onActiveAppChanged(String(rxBuf, 2, nameLen, Charsets.UTF_8))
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
        }, "DeckPad-BT-SPP-Rx").apply { start() }

        writeLoop(out, sessionAlive)
        sessionAlive.set(false)
        closeQuiet(sock)
        try { readerThread.join(300L) } catch (_: InterruptedException) {}
        if (running.get() && !reconnectRequested.get()) {
            notifyState(TransportState.DISCONNECTED, "BT SPP disconnected")
        }
    }

    private fun writeLoop(out: OutputStream, sessionAlive: AtomicBoolean) {
        val txBuf = ByteArray(72)
        val meta = LongArray(2)
        var lastTxNs = System.nanoTime()
        while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
            val payloadLen = queue.takeFrame(txBuf, 450L, meta)
            if (payloadLen < 0) break
            val nowNs = System.nanoTime()
            if (payloadLen == 0) {
                if (nowNs - lastTxNs >= 420_000_000L) {
                    val probeId = latency.maybeStartProbe(nowNs, 0, force = true, minIntervalMs = 250L)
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
                    minIntervalMs = 25L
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
        queue.enqueueMove(moveSeq.getAndIncrement(), dx, dy, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
    }

    override fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueScroll(scrollSeq.getAndIncrement(), sx, sy, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
    }

    override fun sendZoom(phase: Int, delta: Int) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueZoom(phase, delta)
    }

    override fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueButton(btn, down, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
    }

    override fun sendKey(vk: Int, scan: Int, down: Boolean, extended: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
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

    private fun closeQuiet(s: BluetoothSocket?) {
        try { s?.close() } catch (_: Exception) {}
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
