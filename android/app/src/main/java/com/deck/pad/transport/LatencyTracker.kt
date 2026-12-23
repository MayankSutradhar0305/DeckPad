package com.deck.pad.transport

/**
 * Zero-allocation ring-buffer tracker for end-to-end touch-to-SendInput latency (p50 & p95).
 */
class LatencyTracker {
    private val probeMask = 63
    private val probeIds = IntArray(64)
    private val probeSendNs = LongArray(64)
    private val probeClientAgeUs = LongArray(64)

    private val cap = 256
    private val samplesUs = LongArray(cap)
    private val scratch = LongArray(cap)
    private var sampleHead = 0
    private var sampleCount = 0

    private var nextProbeId = 1
    private var lastProbeIssuedNs = 0L

    @Volatile
    var p50Ms: Float = -1f
        private set

    @Volatile
    var p95Ms: Float = -1f
        private set

    @Volatile
    var lastServerWorkUs: Long = 0L
        private set

    @Volatile
    var totalSamplesRecorded: Int = 0
        private set

    private val lock = Any()

    /**
     * Issues a probe ID if >= minIntervalMs has elapsed since the previous probe, or returns 0.
     */
    fun maybeStartProbe(nowNs: Long, clientAgeUs: Int, force: Boolean = false, minIntervalMs: Long = 20L): Int {
        synchronized(lock) {
            if (!force && (nowNs - lastProbeIssuedNs) < minIntervalMs * 1_000_000L) {
                return 0
            }
            var id = nextProbeId++
            if (id == 0) id = nextProbeId++
            val slot = id and probeMask
            probeIds[slot] = id
            probeSendNs[slot] = nowNs
            probeClientAgeUs[slot] = clientAgeUs.coerceAtLeast(0).toLong()
            lastProbeIssuedNs = nowNs
            return id
        }
    }

    fun recordAck(probeId: Int, serverWorkUs: Long, recvNs: Long) {
        if (probeId == 0) return
        synchronized(lock) {
            val slot = probeId and probeMask
            if (probeIds[slot] != probeId) return
            probeIds[slot] = 0

            val wireRttUs = ((recvNs - probeSendNs[slot]) / 1_000L).coerceAtLeast(0L)
            val swUs = serverWorkUs.coerceIn(0L, wireRttUs)
            val oneWayWireUs = (wireRttUs - swUs) / 2L
            val endToEndUs = probeClientAgeUs[slot] + oneWayWireUs + swUs

            samplesUs[sampleHead] = endToEndUs
            sampleHead = (sampleHead + 1) % cap
            if (sampleCount < cap) sampleCount++
            totalSamplesRecorded++
            lastServerWorkUs = serverWorkUs

            recomputeStatsLocked()
        }
    }

    fun reset() {
        synchronized(lock) {
            probeIds.fill(0)
            sampleHead = 0
            sampleCount = 0
            totalSamplesRecorded = 0
            p50Ms = -1f
            p95Ms = -1f
            lastServerWorkUs = 0L
        }
    }

    private fun recomputeStatsLocked() {
        val n = sampleCount
        if (n <= 0) return
        for (i in 0 until n) {
            scratch[i] = samplesUs[i]
        }
        // Insertion sort on <= 256 longs: zero heap allocations, ~few microseconds.
        for (i in 1 until n) {
            val key = scratch[i]
            var j = i - 1
            while (j >= 0 && scratch[j] > key) {
                scratch[j + 1] = scratch[j]
                j--
            }
            scratch[j + 1] = key
        }
        val mid = scratch[n / 2]
        val idx95 = ((n - 1) * 95) / 100
        val p95 = scratch[idx95]
        p50Ms = mid / 1000f
        p95Ms = p95 / 1000f
    }
}
