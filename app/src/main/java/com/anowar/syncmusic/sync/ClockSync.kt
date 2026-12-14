package com.anowar.syncmusic.sync

import kotlin.math.abs

data class PingSample(val offsetMs: Long, val rttMs: Long)

/** Estimates (hostClock - clientClock) from UDP ping/pong exchanges. Pure, unit-tested. */
class ClockSync(private val maxSamples: Int = 40) {
    private val samples = ArrayDeque<PingSample>()

    @Synchronized
    fun addSample(t1: Long, t2: Long, t3: Long, t4: Long) {
        val rtt = (t4 - t1) - (t3 - t2)
        val offset = ((t2 - t1) + (t3 - t4)) / 2
        if (rtt in 0..300) {
            samples.addLast(PingSample(offset, rtt))
            while (samples.size > maxSamples) samples.removeFirst()
        }
    }

    /** Lowest-RTT half of samples (most trustworthy), outliers removed. */
    @Synchronized
    private fun trusted(): List<PingSample> {
        if (samples.isEmpty()) return emptyList()
        val best = samples.sortedBy { it.rttMs }.take((samples.size + 1) / 2)
        val offsets = best.map { it.offsetMs }.sorted()
        val median = offsets[offsets.size / 2]
        // Reject offset outliers (asymmetric-delay spikes): keep samples
        // within 3x median-absolute-deviation (floor 20ms) of the median.
        val devs = best.map { kotlin.math.abs(it.offsetMs - median) }.sorted()
        val mad = devs[devs.size / 2]
        val limit = maxOf(20L, mad * 3)
        val kept = best.filter { kotlin.math.abs(it.offsetMs - median) <= limit }
        return if (kept.isEmpty()) best else kept
    }

    /** Median offset of the trusted samples. */
    @Synchronized
    fun offsetMs(): Long {
        val t = trusted()
        if (t.isEmpty()) return 0
        val offsets = t.map { it.offsetMs }.sorted()
        return offsets[offsets.size / 2]
    }

    /** Timing uncertainty of the offset estimate, ms (shown as ± on host). */
    @Synchronized
    fun jitterMs(): Long {
        val t = trusted()
        if (t.size < 2) return 0
        val offsets = t.map { it.offsetMs }.sorted()
        val median = offsets[offsets.size / 2]
        val devs = t.map { kotlin.math.abs(it.offsetMs - median) }.sorted()
        return devs[devs.size / 2]
    }

    @Synchronized
    fun medianRttMs(): Long {
        if (samples.isEmpty()) return 0
        val rtts = samples.map { it.rttMs }.sorted()
        return rtts[rtts.size / 2]
    }

    @Synchronized fun sampleCount(): Int = samples.size
    fun hostNowMs(localNowMs: Long = System.currentTimeMillis()): Long = localNowMs + offsetMs()
    fun toLocalTimeMs(hostTimeMs: Long): Long = hostTimeMs - offsetMs()
}

enum class DriftAction { NONE, SPEED_UP, SLOW_DOWN, SEEK }

/** Pure drift-correction decision, unit-tested. driftMs = expected - actual. */
object Drift {
    // Wide deadband + gentle nudges: the old 25ms/120ms thresholds with a
    // check every 500ms caused constant speed toggles and hard seeks on
    // real phones (clock jitter + position granularity) = audible stutter.
    // Within 80ms nobody hears a difference; speed nudges of 0.5% are
    // inaudible; hard seek only when clearly out of sync.
    const val DEADBAND_MS = 80L
    const val SEEK_MS = 350L
    fun decide(driftMs: Long): DriftAction = when {
        abs(driftMs) <= DEADBAND_MS -> DriftAction.NONE
        abs(driftMs) <= SEEK_MS -> if (driftMs > 0) DriftAction.SPEED_UP else DriftAction.SLOW_DOWN
        else -> DriftAction.SEEK
    }

    fun speedFor(action: DriftAction): Float = when (action) {
        DriftAction.SPEED_UP -> 1.005f
        DriftAction.SLOW_DOWN -> 0.995f
        else -> 1.0f
    }

    /** Expected playback position at a given host time. */
    /** shiftMs = total timing-balance shift (auto latency + manual). */
    fun expectedPosition(basePositionMs: Long, baseHostTimeMs: Long, hostNowMs: Long, shiftMs: Long): Long =
        basePositionMs + (hostNowMs - baseHostTimeMs) + shiftMs
}
