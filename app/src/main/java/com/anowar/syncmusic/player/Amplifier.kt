package com.anowar.syncmusic.player

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer

/**
 * Sound-amplifier style controls for this phone only (like Google Sound
 * Amplifier: boost quiet sound, fine-tune low/high frequencies, presets).
 * Every phone adjusts its own sound; sync/timing is untouched.
 * All effects are best-effort: if a device lacks one, it is skipped.
 */
data class AmpSettings(
    var boostDb: Int = 0,       // 0..15 dB loudness boost beyond normal volume
    var bass: Int = 0,          // 0..100
    var treble: Int = 0,        // -50..50
    var surround: Int = 0,      // 0..100 virtualizer
    var preset: String = "Normal"
)

object AmpPresets {
    val names = listOf("Normal", "Concert", "Conversation", "Bass", "Clear", "Party Loud")
    fun forName(name: String): AmpSettings = when (name) {
        "Concert" -> AmpSettings(boostDb = 4, bass = 45, treble = 25, surround = 70, preset = name)
        // Voice clarity: gentle boost, less bass rumble, more treble.
        "Conversation" -> AmpSettings(boostDb = 6, bass = 0, treble = 35, surround = 0, preset = name)
        "Bass" -> AmpSettings(boostDb = 3, bass = 85, treble = 0, surround = 30, preset = name)
        // Soft/clear: tame harsh highs (noise-reduce feel), small boost.
        "Clear" -> AmpSettings(boostDb = 3, bass = 15, treble = -15, surround = 0, preset = name)
        "Party Loud" -> AmpSettings(boostDb = 10, bass = 60, treble = 20, surround = 50, preset = name)
        else -> AmpSettings(preset = "Normal")
    }
}

class Amplifier {
    var settings: AmpSettings = AmpSettings()
    private var sessionId: Int = 0
    private var loudness: LoudnessEnhancer? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null

    /** Attach to the player's audio session; safe to call repeatedly. */
    fun attach(session: Int) {
        if (session == 0) return
        if (session == sessionId && loudness != null) { apply(); return }
        release()
        sessionId = session
        try { loudness = LoudnessEnhancer(session) } catch (e: Exception) {}
        try { equalizer = Equalizer(0, session) } catch (e: Exception) {}
        try { bassBoost = BassBoost(0, session) } catch (e: Exception) {}
        try { virtualizer = Virtualizer(0, session) } catch (e: Exception) {}
        apply()
    }

    fun apply() {
        val s = settings
        try {
            loudness?.apply {
                setTargetGain(s.boostDb.coerceIn(0, 15) * 100) // millibels
                enabled = s.boostDb > 0
            }
        } catch (e: Exception) {}
        try {
            bassBoost?.apply {
                setStrength((s.bass.coerceIn(0, 100) * 10).toShort())
                enabled = s.bass > 0
            }
        } catch (e: Exception) {}
        try {
            virtualizer?.apply {
                setStrength((s.surround.coerceIn(0, 100) * 10).toShort())
                enabled = s.surround > 0
            }
        } catch (e: Exception) {}
        try {
            equalizer?.let { eq ->
                val bands = eq.numberOfBands.toInt()
                if (bands > 0) {
                    val range = eq.bandLevelRange
                    fun clamp(v: Int) = v.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
                    for (b in 0 until bands) {
                        val gain = when {
                            b == 0 -> s.bass * 6                 // low frequencies
                            b == bands - 1 -> s.treble * 12      // high frequencies
                            s.preset == "Conversation" -> 300    // voice presence
                            else -> 0
                        }
                        eq.setBandLevel(b.toShort(), clamp(gain))
                    }
                    eq.enabled = s.bass > 0 || s.treble != 0 || s.preset == "Conversation"
                }
            }
        } catch (e: Exception) {}
    }

    fun release() {
        listOf(loudness, equalizer, bassBoost, virtualizer).forEach {
            try { it?.release() } catch (e: Exception) {}
        }
        loudness = null; equalizer = null; bassBoost = null; virtualizer = null
        sessionId = 0
    }
}
