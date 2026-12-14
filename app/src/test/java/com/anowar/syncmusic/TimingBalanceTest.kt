package com.anowar.syncmusic

import com.anowar.syncmusic.sync.ClockSync
import com.anowar.syncmusic.sync.TimingBalance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimingBalanceTest {

    @Test
    fun autoCompensationAlignsAudibleSound() {
        // Speaker phone (50ms delay) vs Bluetooth phone (180ms delay):
        // both must HEAR position 10_000 at the same moment, so the
        // Bluetooth phone's player runs 130ms further ahead.
        val speakerShift = TimingBalance.totalShiftMs(true, 50, 0)
        val btShift = TimingBalance.totalShiftMs(true, 180, 0)
        assertEquals(10_050L, TimingBalance.playerPositionFor(10_000, speakerShift))
        assertEquals(10_180L, TimingBalance.playerPositionFor(10_000, btShift))
        // Audible positions match exactly.
        assertEquals(10_000L, TimingBalance.audiblePosition(10_050, 50))
        assertEquals(10_000L, TimingBalance.audiblePosition(10_180, 180))
    }

    @Test
    fun autoOffMeansNoCompensation() {
        assertEquals(0L, TimingBalance.totalShiftMs(false, 180, 0))
        assertEquals(120L, TimingBalance.totalShiftMs(false, 180, 120))
    }

    @Test
    fun manualBalanceClampsAndSnaps() {
        assertEquals(500L, TimingBalance.clampManual(900))
        assertEquals(-500L, TimingBalance.clampManual(-900))
        assertEquals(120L, TimingBalance.snapManual(127))
        assertEquals(-40L, TimingBalance.snapManual(-43))
        assertEquals(500L, TimingBalance.snapManual(10_000))
    }

    @Test
    fun manualAddsOnTopOfAuto() {
        // Sounds late even after auto: +30 manual on top of 180 auto.
        assertEquals(210L, TimingBalance.totalShiftMs(true, 180, 30))
        // Sounds early: manual pulls back.
        assertEquals(150L, TimingBalance.totalShiftMs(true, 180, -30))
    }

    @Test
    fun latencySmoothingIgnoresWobbleAdoptsRouteChange() {
        assertEquals(50L, TimingBalance.smoothLatency(50, 58))   // wobble ignored
        assertEquals(180L, TimingBalance.smoothLatency(50, 180)) // BT connected
        assertEquals(75L, TimingBalance.smoothLatency(50, 100))  // halfway
        assertEquals(60L, TimingBalance.smoothLatency(0, 60))    // first measure
        assertEquals(600L, TimingBalance.smoothLatency(50, 5000)) // clamped
    }

    @Test
    fun manualLabelsArePlainEnglish() {
        assertTrue(TimingBalance.manualLabel(40).contains("earlier"))
        assertTrue(TimingBalance.manualLabel(-40).contains("later"))
        assertTrue(TimingBalance.manualLabel(0).contains("no manual"))
    }

    @Test
    fun clockJitterAndOutlierRejection() {
        val cs = ClockSync()
        // Host 2000ms ahead, tight samples.
        repeat(20) { i ->
            val t1 = 100_000L + i * 1000
            val wobble = (i % 3 - 1) * 2L // -2,0,+2 ms
            cs.addSample(t1, t1 + 2000 + 8 + wobble, t1 + 2000 + 10 + wobble, t1 + 18)
        }
        // Wild outlier with low RTT (asymmetric path): must not pull offset.
        cs.addSample(500_000, 502_400, 502_402, 500_020)
        assertEquals(2000L, cs.offsetMs())
        assertTrue(cs.jitterMs() <= 4, "jitter was ${cs.jitterMs()}")
        assertEquals(16L, cs.medianRttMs())
    }

    @Test
    fun clockKeepsMoreSamplesForContinuousRefinement() {
        val cs = ClockSync()
        repeat(60) { i ->
            val t1 = i * 1000L
            cs.addSample(t1, t1 + 1008, t1 + 1010, t1 + 18)
        }
        assertEquals(40, cs.sampleCount())
        assertEquals(1000L, cs.offsetMs())
    }
}
