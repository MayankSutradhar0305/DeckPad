package com.deck.pad.transport

import android.os.Build
import android.os.SystemClock

enum class TransportState(val label: String) {
    DISCONNECTED("Disconnected"),
    LISTENING("Listening (USB)"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected")
}

interface TransportListener {
    fun onStateChanged(state: TransportState, detail: String)
    fun onActiveAppChanged(exeName: String) {}
}

/**
 * Common transport abstraction for USB (1a), Wi-Fi (1b), and Bluetooth HID/SPP (3).
 * Hot-path send methods avoid heap allocations.
 */
interface Transport {
    val name: String
    val state: TransportState
    val statusDetail: String
    val latency: LatencyTracker

    fun start(listener: TransportListener)
    fun stop()
    fun reconnect()

    fun sendMove(dx: Int, dy: Int, touchEntryNs: Long, eventTimeMs: Long)
    fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long)
    fun sendZoom(phase: Int, delta: Int)
    fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long)
    fun sendKey(vk: Int, scan: Int, down: Boolean, extended: Boolean, touchEntryNs: Long, eventTimeMs: Long)
    fun sendCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int)
    fun sendReleaseAll()
}

/**
 * Fixed-size, zero-allocation circular frame queue supporting in-place move coalescing.
 */
class FrameSendQueue(private val capacity: Int = 128, private val maxFrameSize: Int = 64) {
    private val frames = Array(capacity) { ByteArray(maxFrameSize) }
    private val lengths = IntArray(capacity)
    private val touchEntryNs = LongArray(capacity)
    private val eventAgeMs = IntArray(capacity)

    private var head = 0
    private var tail = 0
    private var count = 0
    private val lock = Object()

    @Volatile
    var closed = false
        private set

    fun open() {
        synchronized(lock) {
            head = 0
            tail = 0
            count = 0
            closed = false
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            head = 0
            tail = 0
            count = 0
            lock.notifyAll()
        }
    }

    fun clear() {
        synchronized(lock) {
            head = 0
            tail = 0
            count = 0
        }
    }

    /**
     * Enqueues or coalesces a move delta into the most recent pending OP_MOVE slot when possible.
     */
    fun enqueueMove(seq: Int, dx: Int, dy: Int, entryNs: Long, ageMs: Int): Boolean {
        if (dx == 0 && dy == 0) return true
        synchronized(lock) {
            if (closed) return false
            if (count > 0) {
                val lastIdx = (tail - 1 + capacity) % capacity
                val lastBuf = frames[lastIdx]
                if (lastBuf[0] == Protocol.OP_MOVE) {
                    val prevDx = Protocol.getU16(lastBuf, 5).toShort().toInt()
                    val prevDy = Protocol.getU16(lastBuf, 7).toShort().toInt()
                    val sumDx = (prevDx + dx).coerceIn(-32767, 32767)
                    val sumDy = (prevDy + dy).coerceIn(-32767, 32767)
                    Protocol.putI32(lastBuf, 1, seq)
                    Protocol.putI16(lastBuf, 5, sumDx)
                    Protocol.putI16(lastBuf, 7, sumDy)
                    touchEntryNs[lastIdx] = entryNs
                    eventAgeMs[lastIdx] = ageMs
                    return true
                }
            }
            if (count >= capacity) {
                // Drop oldest move if saturated so live input stays responsive
                head = (head + 1) % capacity
                count--
            }
            val slot = frames[tail]
            lengths[tail] = Protocol.writeMove(slot, 0, seq, dx, dy, 0, 0)
            touchEntryNs[tail] = entryNs
            eventAgeMs[tail] = ageMs
            tail = (tail + 1) % capacity
            count++
            lock.notify()
            return true
        }
    }

    fun enqueueScroll(seq: Int, sx: Int, sy: Int, entryNs: Long, ageMs: Int): Boolean {
        if (sx == 0 && sy == 0) return true
        synchronized(lock) {
            if (closed) return false
            if (count > 0) {
                val lastIdx = (tail - 1 + capacity) % capacity
                val lastBuf = frames[lastIdx]
                if (lastBuf[0] == Protocol.OP_SCROLL) {
                    val prevSx = Protocol.getU16(lastBuf, 5).toShort().toInt()
                    val prevSy = Protocol.getU16(lastBuf, 7).toShort().toInt()
                    Protocol.putI32(lastBuf, 1, seq)
                    Protocol.putI16(lastBuf, 5, (prevSx + sx).coerceIn(-32767, 32767))
                    Protocol.putI16(lastBuf, 7, (prevSy + sy).coerceIn(-32767, 32767))
                    touchEntryNs[lastIdx] = entryNs
                    eventAgeMs[lastIdx] = ageMs
                    return true
                }
            }
            if (count >= capacity) {
                head = (head + 1) % capacity
                count--
            }
            val slot = frames[tail]
            lengths[tail] = Protocol.writeScroll(slot, 0, seq, sx, sy, 0, 0)
            touchEntryNs[tail] = entryNs
            eventAgeMs[tail] = ageMs
            tail = (tail + 1) % capacity
            count++
            lock.notify()
            return true
        }
    }

    fun enqueueZoom(phase: Int, delta: Int): Boolean {
        synchronized(lock) {
            if (closed) return false
            val slot = reserveSlotLocked()
            lengths[slot] = Protocol.writeZoom(frames[slot], 0, phase, delta)
            touchEntryNs[slot] = 0L
            eventAgeMs[slot] = 0
            lock.notify()
            return true
        }
    }

    fun enqueueButton(btn: Int, down: Boolean, entryNs: Long, ageMs: Int): Boolean {
        synchronized(lock) {
            if (closed) return false
            val slot = reserveSlotLocked()
            lengths[slot] = Protocol.writeButton(frames[slot], 0, btn, down, 0, 0)
            touchEntryNs[slot] = entryNs
            eventAgeMs[slot] = ageMs
            lock.notify()
            return true
        }
    }

    fun enqueueKey(
        vk: Int,
        scan: Int,
        down: Boolean,
        extended: Boolean,
        entryNs: Long,
        ageMs: Int
    ): Boolean {
        synchronized(lock) {
            if (closed) return false
            val slot = reserveSlotLocked()
            lengths[slot] = Protocol.writeKey(frames[slot], 0, vk, scan, down, extended, 0, 0)
            touchEntryNs[slot] = entryNs
            eventAgeMs[slot] = ageMs
            lock.notify()
            return true
        }
    }

    fun enqueueCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int): Boolean {
        synchronized(lock) {
            if (closed) return false
            val slot = reserveSlotLocked()
            lengths[slot] = Protocol.writeCombo(frames[slot], 0, vks, scans, extendeds, count)
            touchEntryNs[slot] = 0L
            eventAgeMs[slot] = 0
            lock.notify()
            return true
        }
    }

    fun enqueueReleaseAll(): Boolean {
        synchronized(lock) {
            if (closed) return false
            val slot = reserveSlotLocked()
            lengths[slot] = Protocol.writeReleaseAll(frames[slot], 0)
            touchEntryNs[slot] = 0L
            eventAgeMs[slot] = 0
            lock.notify()
            return true
        }
    }

    private fun reserveSlotLocked(): Int {
        if (count >= capacity) {
            head = (head + 1) % capacity
            count--
        }
        val slot = tail
        tail = (tail + 1) % capacity
        count++
        return slot
    }

    /**
     * Pops the next frame into [outBuf] (at offset 2, reserving 2 bytes for TCP length prefix).
     * Returns payload length, or 0 on timeout, or -1 if closed.
     */
    fun takeFrame(outBuf: ByteArray, waitMs: Long, metaOut: LongArray): Int {
        synchronized(lock) {
            if (closed) return -1
            if (count == 0) {
                try {
                    lock.wait(waitMs)
                } catch (_: InterruptedException) {
                    return -1
                }
                if (closed) return -1
                if (count == 0) return 0
            }
            val len = lengths[head]
            System.arraycopy(frames[head], 0, outBuf, 2, len)
            metaOut[0] = touchEntryNs[head]
            metaOut[1] = eventAgeMs[head].toLong()
            head = (head + 1) % capacity
            count--
            return len
        }
    }

    companion object {
        fun computeEventAgeMs(eventTimeMs: Long): Int {
            if (eventTimeMs <= 0L) return 0
            val age = SystemClock.uptimeMillis() - eventTimeMs
            return age.coerceIn(0L, 250L).toInt()
        }
    }
}

/**
 * Holds active transport and survives Activity configChanges (rotation).
 */
class ConnectionManager {
    @Volatile
    var activeTransport: Transport? = null
        private set

    @Volatile
    private var lastActiveExe: String? = null

    private var listener: TransportListener? = null

    fun attachListener(l: TransportListener?) {
        listener = l
        activeTransport?.let { t ->
            l?.onStateChanged(t.state, t.statusDetail)
        }
        lastActiveExe?.let { exe ->
            l?.onActiveAppChanged(exe)
        }
    }

    fun switchTransport(transport: Transport) {
        val prev = activeTransport
        if (prev === transport) {
            prev.reconnect()
            return
        }
        prev?.stop()
        lastActiveExe = null
        activeTransport = transport
        transport.start(object : TransportListener {
            override fun onStateChanged(state: TransportState, detail: String) {
                listener?.onStateChanged(state, detail)
            }

            override fun onActiveAppChanged(exeName: String) {
                lastActiveExe = exeName
                listener?.onActiveAppChanged(exeName)
            }
        })
    }

    fun stopAll() {
        activeTransport?.stop()
        activeTransport = null
    }

    fun deviceDisplayName(): String {
        val mfg = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: "Android"
        return if (model.startsWith(mfg, ignoreCase = true)) model else "$mfg $model".trim()
    }
}
