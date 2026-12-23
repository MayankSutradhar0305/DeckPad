package com.deck.pad.transport

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import com.deck.pad.model.PairedPc
import com.deck.pad.model.PairedPcStore
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Encrypted Wi-Fi (and USB RNDIS tethered) transport:
 * - Acquires WifiLock (WIFI_MODE_FULL_LOW_LATENCY on API 29+, WIFI_MODE_FULL_HIGH_PERF below)
 * - TCP (TCP_NODELAY) for mutual ECDH/device_key auth, clicks, keys, combos, zoom, heartbeat
 * - UDP for sequence-numbered pointer move & scroll deltas + latency acks
 * - Fresh per-session, per-direction, per-channel HKDF keys with monotonic 64-bit seqs
 */
class WifiTransport(
    context: Context,
    private val pcStore: PairedPcStore,
    private val targetPc: PairedPc,
    private val deviceName: String
) : Transport {

    override val name: String = "Wi-Fi"

    @Volatile
    override var state: TransportState = TransportState.DISCONNECTED
        private set

    @Volatile
    override var statusDetail: String = "Wi-Fi idle"
        private set

    override val latency: LatencyTracker = LatencyTracker()

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var wifiLock: WifiManager.WifiLock? = null

    private val running = AtomicBoolean(false)
    private val reconnectRequested = AtomicBoolean(false)
    private val tcpQueue = FrameSendQueue(capacity = 128, maxFrameSize = 64)
    private val udpQueue = FrameSendQueue(capacity = 64, maxFrameSize = 32)
    private val moveSeq = AtomicInteger(1)
    private val scrollSeq = AtomicInteger(1)

    @Volatile
    private var listener: TransportListener? = null

    @Volatile
    private var activeTcp: Socket? = null

    @Volatile
    private var activeUdp: DatagramSocket? = null

    @Volatile
    private var workerThread: Thread? = null

    override fun start(listener: TransportListener) {
        this.listener = listener
        if (running.compareAndSet(false, true)) {
            acquireWifiLock()
            tcpQueue.open()
            udpQueue.open()
            workerThread = Thread(::runLoop, "DeckPad-WiFi").apply { start() }
        } else {
            notifyState(state, statusDetail)
        }
    }

    override fun stop() {
        running.set(false)
        tcpQueue.close()
        udpQueue.close()
        closeSockets()
        releaseWifiLock()
        workerThread?.interrupt()
        workerThread = null
        latency.reset()
        notifyState(TransportState.DISCONNECTED, "Wi-Fi stopped")
    }

    override fun reconnect() {
        reconnectRequested.set(true)
        closeSockets()
    }

    private fun acquireWifiLock() {
        val wm = wifiManager ?: return
        try {
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "DeckPad:LowLatency")
                wifiLock?.setReferenceCounted(false)
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun runLoop() {
        val ips = targetPc.ipsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (ips.isEmpty()) {
            notifyState(TransportState.DISCONNECTED, "No IP for ${targetPc.hostName}")
            return
        }

        var ipIdx = 0
        while (running.get()) {
            reconnectRequested.set(false)
            val hostIp = ips[ipIdx % ips.size]
            ipIdx++
            var tcp: Socket? = null
            var udp: DatagramSocket? = null
            try {
                notifyState(TransportState.CONNECTING, "Wi-Fi auth $hostIp...")
                tcp = Socket()
                activeTcp = tcp
                tcp.tcpNoDelay = true
                tcp.keepAlive = true
                tcp.connect(InetSocketAddress(InetAddress.getByName(hostIp), targetPc.tcpPort), 1800)

                udp = DatagramSocket()
                activeUdp = udp
                udp.connect(InetAddress.getByName(hostIp), targetPc.udpPort)

                runAuthenticatedSession(tcp, udp, hostIp)
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (running.get() && !reconnectRequested.get()) {
                    notifyState(
                        TransportState.DISCONNECTED,
                        "Wi-Fi retry ($hostIp): ${e.message ?: e.javaClass.simpleName}"
                    )
                }
            } finally {
                closeQuiet(tcp)
                closeQuiet(udp)
                activeTcp = null
                activeUdp = null
            }

            if (running.get() && !reconnectRequested.get()) {
                try {
                    Thread.sleep(750L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun runAuthenticatedSession(tcp: Socket, udp: DatagramSocket, hostIp: String) {
        tcp.soTimeout = 2500
        val out = tcp.getOutputStream()
        val dis = DataInputStream(BufferedInputStream(tcp.getInputStream(), 4096))

        val deviceId = pcStore.deviceId
        val deviceKey = PairedPcStore.hexToBytes(targetPc.deviceKeyHex)
        val clientNonce = ByteArray(32).also { CryptoPrimitives.rng.nextBytes(it) }

        // 1. Send OP_AUTH_HELLO
        val authHello = ByteArray(44)
        Protocol.putU16(authHello, 0, 42)
        authHello[2] = Protocol.OP_AUTH_HELLO
        authHello[3] = Protocol.PROTOCOL_VERSION.toByte()
        System.arraycopy(deviceId, 0, authHello, 4, 8)
        System.arraycopy(clientNonce, 0, authHello, 12, 32)
        out.write(authHello)
        out.flush()

        // 2. Read OP_AUTH_CHALLENGE
        val chalLen = dis.readUnsignedShort()
        if (chalLen <= 0 || chalLen > 512) throw IOException("Bad challenge len")
        val chal = ByteArray(chalLen)
        dis.readFully(chal)
        if (chal[0] == Protocol.OP_AUTH_FAIL) {
            throw SecurityException("Not paired on ${targetPc.hostName}; re-pair")
        }
        if (chal[0] != Protocol.OP_AUTH_CHALLENGE || chalLen < 73) {
            throw IOException("Unexpected auth response")
        }
        val sessionId = chal.copyOfRange(1, 9)
        val serverNonce = chal.copyOfRange(9, 41)
        val serverProof = chal.copyOfRange(41, 73)

        val crypto = SessionCrypto.derive(deviceKey, deviceId, clientNonce, serverNonce, sessionId)
        if (!CryptoPrimitives.constantTimeEquals(serverProof, 0, crypto.serverProofExpected, 0, 32)) {
            throw SecurityException("Server proof mismatch")
        }

        // 3. Send OP_AUTH_VERIFY
        val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
        val nameLen = nameBytes.size.coerceAtMost(64)
        val verifyLen = 1 + 32 + 2 + 1 + nameLen
        val verifyPkt = ByteArray(2 + verifyLen)
        Protocol.putU16(verifyPkt, 0, verifyLen)
        verifyPkt[2] = Protocol.OP_AUTH_VERIFY
        System.arraycopy(crypto.clientProof, 0, verifyPkt, 3, 32)
        Protocol.putU16(verifyPkt, 35, Build.VERSION.SDK_INT)
        verifyPkt[37] = nameLen.toByte()
        System.arraycopy(nameBytes, 0, verifyPkt, 38, nameLen)
        out.write(verifyPkt)
        out.flush()

        // 4. Read encrypted OP_HELLO_ACK (seq = 1)
        val ackSealedLen = dis.readUnsignedShort()
        if (ackSealedLen < 33 || ackSealedLen > 512) throw IOException("Bad encrypted HELLO_ACK len")
        val ackSealed = ByteArray(ackSealedLen)
        dis.readFully(ackSealed)
        val ackPlain = ByteArray(ackSealedLen)
        val seqOut = LongArray(1)
        val ackLen = crypto.tcpIn.open(ackSealed, 0, ackSealedLen, ackPlain, seqOut)
        if (seqOut[0] != 1L || ackLen < 4 || ackPlain[0] != Protocol.OP_HELLO_ACK) {
            throw SecurityException("Invalid encrypted HELLO_ACK")
        }

        var expectedTcpInSeq = 2L
        var hostLabel = targetPc.hostName
        val hLen = ackPlain[3].toInt() and 0xFF
        if (4 + hLen <= ackLen) {
            hostLabel = String(ackPlain, 4, hLen, Charsets.UTF_8)
        }

        tcpQueue.clear()
        udpQueue.clear()
        latency.reset()
        notifyState(TransportState.CONNECTED, "Wi-Fi AES · $hostLabel")

        val sessionAlive = AtomicBoolean(true)

        val tcpRxThread = Thread({
            val sealedBuf = ByteArray(512)
            val plainBuf = ByteArray(512)
            val rxSeq = LongArray(1)
            try {
                while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
                    val fLen = dis.readUnsignedShort()
                    if (fLen < 33 || fLen > sealedBuf.size) throw IOException("Bad TCP frame $fLen")
                    dis.readFully(sealedBuf, 0, fLen)
                    val pLen = crypto.tcpIn.open(sealedBuf, 0, fLen, plainBuf, rxSeq)
                    if (rxSeq[0] != expectedTcpInSeq) throw SecurityException("TCP replay/gap")
                    expectedTcpInSeq++
                    if (pLen >= 9 && plainBuf[0] == Protocol.OP_LATENCY_ACK) {
                        val probeId = Protocol.getI32(plainBuf, 1)
                        val workUs = Protocol.getI32(plainBuf, 5).toLong() and 0xFFFFFFFFL
                        latency.recordAck(probeId, workUs, System.nanoTime())
                    } else if (pLen >= 2 && plainBuf[0] == Protocol.OP_ACTIVE_APP) {
                        val nameLen = plainBuf[1].toInt() and 0xFF
                        if (2 + nameLen <= pLen) {
                            listener?.onActiveAppChanged(String(plainBuf, 2, nameLen, Charsets.UTF_8))
                        }
                    }
                }
            } catch (_: EOFException) {
            } catch (_: Exception) {
            } finally {
                sessionAlive.set(false)
                tcpQueue.clear()
                udpQueue.clear()
                closeQuiet(tcp)
                closeQuiet(udp)
            }
        }, "DeckPad-WiFi-TcpRx").apply { start() }

        val udpRxThread = Thread({
            val rxRaw = ByteArray(256)
            val rxPlain = ByteArray(256)
            val rxSeq = LongArray(1)
            val pkt = DatagramPacket(rxRaw, rxRaw.size)
            var highestUdpIn = 0L
            while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
                try {
                    pkt.length = rxRaw.size
                    udp.receive(pkt)
                    val pLen = crypto.udpIn.open(rxRaw, 0, pkt.length, rxPlain, rxSeq)
                    if (rxSeq[0] <= highestUdpIn) continue
                    highestUdpIn = rxSeq[0]
                    if (pLen >= 9 && rxPlain[0] == Protocol.OP_LATENCY_ACK) {
                        val probeId = Protocol.getI32(rxPlain, 1)
                        val workUs = Protocol.getI32(rxPlain, 5).toLong() and 0xFFFFFFFFL
                        latency.recordAck(probeId, workUs, System.nanoTime())
                    }
                } catch (_: SecurityException) {
                    // Silently drop bad UDP packet
                } catch (_: Exception) {
                    if (!sessionAlive.get()) break
                }
            }
        }, "DeckPad-WiFi-UdpRx").apply { start() }

        val udpTxThread = Thread({
            val plainBuf = ByteArray(72)
            val sealedBuf = ByteArray(128)
            val meta = LongArray(2)
            val dstAddr = InetAddress.getByName(hostIp)
            val pkt = DatagramPacket(sealedBuf, 0, dstAddr, targetPc.udpPort)
            var udpOutSeq = 1L
            while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
                val pLen = udpQueue.takeFrame(plainBuf, 400L, meta)
                if (pLen < 0) break
                if (pLen == 0) continue

                val nowNs = System.nanoTime()
                stampProbe(plainBuf, meta, nowNs, force = false)
                val sealedLen = crypto.udpOut.seal(udpOutSeq++, plainBuf, 2, pLen, sealedBuf, 0)
                pkt.setLength(sealedLen)
                try {
                    udp.send(pkt)
                } catch (_: Exception) {
                }
            }
        }, "DeckPad-WiFi-UdpTx").apply { start() }

        // TCP Tx runs on current session thread
        val tcpPlain = ByteArray(72)
        val tcpSealed = ByteArray(140)
        val meta = LongArray(2)
        var tcpOutSeq = 1L
        var lastTxNs = System.nanoTime()
        while (running.get() && sessionAlive.get() && !reconnectRequested.get()) {
            val pLen = tcpQueue.takeFrame(tcpPlain, 400L, meta)
            if (pLen < 0) break
            val nowNs = System.nanoTime()
            val payloadLen = if (pLen == 0) {
                if (nowNs - lastTxNs < 380_000_000L) continue
                val probeId = latency.maybeStartProbe(nowNs, 0, force = true, minIntervalMs = 200L)
                Protocol.writePing(tcpPlain, 2, probeId)
            } else {
                stampProbe(tcpPlain, meta, nowNs, force = true)
                pLen
            }
            val sealedLen = crypto.tcpOut.seal(tcpOutSeq++, tcpPlain, 2, payloadLen, tcpSealed, 2)
            Protocol.putU16(tcpSealed, 0, sealedLen)
            out.write(tcpSealed, 0, sealedLen + 2)
            out.flush()
            lastTxNs = nowNs
        }

        sessionAlive.set(false)
        closeQuiet(tcp)
        closeQuiet(udp)
        try { tcpRxThread.join(250L) } catch (_: InterruptedException) {}
        try { udpRxThread.join(250L) } catch (_: InterruptedException) {}
        try { udpTxThread.join(250L) } catch (_: InterruptedException) {}
        if (running.get() && !reconnectRequested.get()) {
            notifyState(TransportState.DISCONNECTED, "Wi-Fi disconnected")
        }
    }

    private fun stampProbe(txBuf: ByteArray, meta: LongArray, nowNs: Long, force: Boolean) {
        val op = txBuf[2]
        if (op != Protocol.OP_MOVE && op != Protocol.OP_SCROLL && op != Protocol.OP_BUTTON && op != Protocol.OP_KEY) {
            return
        }
        val entryNs = meta[0]
        val ageMs = meta[1].toInt()
        val encodeUs = if (entryNs > 0L) ((nowNs - entryNs) / 1000L).coerceIn(0L, 250_000L).toInt() else 0
        val totalClientAgeUs = ageMs * 1000 + encodeUs
        val probeId = latency.maybeStartProbe(
            nowNs = nowNs,
            clientAgeUs = totalClientAgeUs,
            force = force || op == Protocol.OP_BUTTON || op == Protocol.OP_KEY,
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

    override fun sendMove(dx: Int, dy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        udpQueue.enqueueMove(
            moveSeq.getAndIncrement(),
            dx,
            dy,
            touchEntryNs,
            FrameSendQueue.computeEventAgeMs(eventTimeMs)
        )
    }

    override fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        udpQueue.enqueueScroll(
            scrollSeq.getAndIncrement(),
            sx,
            sy,
            touchEntryNs,
            FrameSendQueue.computeEventAgeMs(eventTimeMs)
        )
    }

    override fun sendZoom(phase: Int, delta: Int) {
        if (state != TransportState.CONNECTED) return
        tcpQueue.enqueueZoom(phase, delta)
    }

    override fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        tcpQueue.enqueueButton(btn, down, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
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
        tcpQueue.enqueueKey(vk, scan, down, extended, touchEntryNs, FrameSendQueue.computeEventAgeMs(eventTimeMs))
    }

    override fun sendCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int) {
        if (state != TransportState.CONNECTED) return
        tcpQueue.enqueueCombo(vks, scans, extendeds, count)
    }

    override fun sendReleaseAll() {
        if (state != TransportState.CONNECTED) return
        tcpQueue.enqueueReleaseAll()
    }

    private fun notifyState(newState: TransportState, detail: String) {
        state = newState
        statusDetail = detail
        listener?.onStateChanged(newState, detail)
    }

    private fun closeSockets() {
        closeQuiet(activeTcp)
        activeTcp = null
        closeQuiet(activeUdp)
        activeUdp = null
    }

    private fun closeQuiet(s: Socket?) {
        try { s?.close() } catch (_: Exception) {}
    }

    private fun closeQuiet(s: DatagramSocket?) {
        try { s?.close() } catch (_: Exception) {}
    }
}
