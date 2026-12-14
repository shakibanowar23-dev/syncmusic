package com.anowar.syncmusic.sync

import kotlin.math.abs

data class PingSample(val offsetMs: Long, val rttMs: Long)

/** Estimates (hostClock - clientClock) from UDP ping/pong exchanges. Pure, unit-tested. */
class ClockSync(private val maxSamples: Int = 20) {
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

    /** Median offset of the lowest-RTT half of samples (most trustworthy). */
    @Synchronized
    fun offsetMs(): Long {
        if (samples.isEmpty()) return 0
        val best = samples.sortedBy { it.rttMs }.take((samples.size + 1) / 2)
        val offsets = best.map { it.offsetMs }.sorted()
        return offsets[offsets.size / 2]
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
    fun expectedPosition(basePositionMs: Long, baseHostTimeMs: Long, hostNowMs: Long, manualOffsetMs: Long): Long =
        basePositionMs + (hostNowMs - baseHostTimeMs) + manualOffsetMs
}
