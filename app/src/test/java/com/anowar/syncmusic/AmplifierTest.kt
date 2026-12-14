package com.anowar.syncmusic

import com.anowar.syncmusic.player.AmpPresets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AmplifierTest {
    @Test
    fun presetsWithinSafeRanges() {
        for (name in AmpPresets.names) {
            val s = AmpPresets.forName(name)
            assertTrue(s.boostDb in 0..15, name)
            assertTrue(s.bass in 0..100, name)
            assertTrue(s.treble in -50..50, name)
            assertTrue(s.surround in 0..100, name)
        }
    }

    @Test
    fun normalPresetIsFlat() {
        val s = AmpPresets.forName("Normal")
        assertEquals(0, s.boostDb); assertEquals(0, s.bass)
        assertEquals(0, s.treble); assertEquals(0, s.surround)
    }

    @Test
    fun unknownPresetFallsBackToNormal() {
        assertEquals("Normal", AmpPresets.forName("Whatever").preset)
    }
}
