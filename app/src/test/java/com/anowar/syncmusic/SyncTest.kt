package com.anowar.syncmusic

import com.anowar.syncmusic.sync.ClockSync
import com.anowar.syncmusic.sync.Drift
import com.anowar.syncmusic.sync.DriftAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SyncTest {

    @Test
    fun clockOffsetExactWithSymmetricDelay() {
        val cs = ClockSync()
        // Host clock is 5000ms ahead; one-way delay 10ms each way, host processing 2ms.
        // t1=1000 (client), t2=6010 (host), t3=6012 (host), t4=1022 (client)
        cs.addSample(1000, 6010, 6012, 1022)
        assertEquals(5000L, cs.offsetMs())
        assertEquals(6000L, cs.hostNowMs(1000))
        assertEquals(1000L, cs.toLocalTimeMs(6000))
    }

    @Test
    fun clockOffsetIgnoresHighRttOutliers() {
        val cs = ClockSync()
        repeat(5) { i ->
            val t1 = 10_000L + i * 1000
            cs.addSample(t1, t1 + 2000 + 8, t1 + 2000 + 10, t1 + 18) // offset 2000, rtt 16
        }
        // One bad sample with huge asymmetric delay (offset would read 2600)
        cs.addSample(50_000, 52_900, 52_902, 50_302)
        assertEquals(2000L, cs.offsetMs())
    }

    @Test
    fun clockOffsetEmptyIsZero() {
        assertEquals(0L, ClockSync().offsetMs())
    }

    @Test
    fun driftDecisions() {
        // Wide deadband: small drift must NOT touch playback (stutter fix).
        assertEquals(DriftAction.NONE, Drift.decide(0))
        assertEquals(DriftAction.NONE, Drift.decide(80))
        assertEquals(DriftAction.NONE, Drift.decide(-80))
        assertEquals(DriftAction.SPEED_UP, Drift.decide(81))
        assertEquals(DriftAction.SPEED_UP, Drift.decide(350))
        assertEquals(DriftAction.SLOW_DOWN, Drift.decide(-200))
        assertEquals(DriftAction.SEEK, Drift.decide(351))
        assertEquals(DriftAction.SEEK, Drift.decide(-500))
        // Gentle nudges only.
        assertEquals(1.005f, Drift.speedFor(DriftAction.SPEED_UP))
        assertEquals(0.995f, Drift.speedFor(DriftAction.SLOW_DOWN))
    }

    @Test
    fun expectedPositionMath() {
        // Started at position 10s at host time 100s; at host time 103s expect 13s.
        assertEquals(13_000L, Drift.expectedPosition(10_000, 100_000, 103_000, 0))
        // Manual offset +200ms shifts expectation ahead.
        assertEquals(13_200L, Drift.expectedPosition(10_000, 100_000, 103_000, 200))
        assertEquals(12_800L, Drift.expectedPosition(10_000, 100_000, 103_000, -200))
    }
}
