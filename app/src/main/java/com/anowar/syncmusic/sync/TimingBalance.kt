package com.anowar.syncmusic.sync

import kotlin.math.abs

/**
 * Timing balance math (pure, unit-tested).
 *
 * Sign convention, used everywhere:
 *  - A positive shift means this phone's player runs AHEAD of the shared
 *    timeline, so the sound is heard EARLIER.
 *  - Every phone's speaker/Bluetooth path delays the sound by its output
 *    latency. To make the AUDIBLE sound line up on all phones, each phone
 *    must run ahead by its own output latency (auto compensation), plus any
 *    manual balance the user dialled in.
 *  - Manual balance: positive = "this phone sounds late, play earlier".
 */
object TimingBalance {
    const val MANUAL_MIN_MS = -500L
    const val MANUAL_MAX_MS = 500L
    const val MANUAL_STEP_MS = 10L
    const val MAX_AUTO_LATENCY_MS = 600L

    fun clampManual(ms: Long): Long = ms.coerceIn(MANUAL_MIN_MS, MANUAL_MAX_MS)

    /** Snap to the 10ms grid the slider/buttons use, clamped to range. */
    fun snapManual(ms: Long): Long =
        clampManual((ms / MANUAL_STEP_MS) * MANUAL_STEP_MS)

    fun clampAutoLatency(ms: Long): Long = ms.coerceIn(0L, MAX_AUTO_LATENCY_MS)

    /**
     * Total amount this phone's player position must run ahead of the shared
     * (audible) timeline. Auto part only counts when auto balance is ON.
     */
    fun totalShiftMs(autoEnabled: Boolean, autoLatencyMs: Long, manualMs: Long): Long =
        clampManual(manualMs) + if (autoEnabled) clampAutoLatency(autoLatencyMs) else 0L

    /** Player position that makes the audible sound match [audiblePositionMs]. */
    fun playerPositionFor(audiblePositionMs: Long, totalShiftMs: Long): Long =
        (audiblePositionMs + totalShiftMs).coerceAtLeast(0L)

    /** What the listener actually hears right now, given the player position. */
    fun audiblePosition(playerPositionMs: Long, autoLatencyMs: Long): Long =
        playerPositionMs - clampAutoLatency(autoLatencyMs)

    /**
     * Blend a fresh latency measurement into the running estimate.
     * Small wobble is ignored (chasing it would make drift correction hunt);
     * real changes (e.g. Bluetooth connected) are adopted quickly.
     */
    fun smoothLatency(currentMs: Long, measuredMs: Long): Long {
        val m = clampAutoLatency(measuredMs)
        if (currentMs <= 0L) return m
        val diff = m - currentMs
        return when {
            abs(diff) <= 15L -> currentMs
            abs(diff) >= 80L -> m
            else -> currentMs + diff / 2
        }
    }

    /** Plain-English readout for the manual balance value. */
    fun manualLabel(manualMs: Long): String = when {
        manualMs > 0 -> "+$manualMs ms — this phone plays earlier"
        manualMs < 0 -> "$manualMs ms — this phone plays later"
        else -> "0 ms — no manual change"
    }
}
