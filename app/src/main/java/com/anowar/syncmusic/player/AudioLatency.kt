package com.anowar.syncmusic.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.anowar.syncmusic.sync.TimingBalance

/**
 * Estimates this phone's audio OUTPUT latency: the delay between the player
 * position and the sound actually leaving the speaker/headphones. This is
 * the main reason one phone sounds a bit early and another a bit late even
 * when their player positions match — Bluetooth especially adds 150-300ms.
 *
 * Android has no public getOutputLatency(), so we combine:
 *  1. the current output route (speaker / wired / Bluetooth / USB ...),
 *  2. the hardware output buffer size (frames-per-buffer / sample rate),
 *  3. while playing, MediaPlayer.getTimestamp() (API 28+) to refine it.
 */
object AudioLatency {

    data class Estimate(val latencyMs: Long, val routeName: String)

    /** Typical output latency per route, ms (conservative mid-values). */
    fun routeDefaultMs(deviceType: Int): Long = when (deviceType) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 180L
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> 110L
        AudioDeviceInfo.TYPE_HEARING_AID -> 90L
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC -> 80L
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> 50L
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> 40L
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE -> 30L
        else -> 60L
    }

    fun routeName(deviceType: Int): String = when (deviceType) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> "Bluetooth LE"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid"
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "Speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB audio"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
        else -> "Audio output"
    }

    /**
     * Current best estimate. [routedDeviceType] is MediaPlayer's routed
     * device when available (most accurate); otherwise we look at the
     * system's output devices, preferring Bluetooth/wired over speaker
     * (if they are connected, media almost certainly goes there).
     */
    fun estimate(context: Context, routedDeviceType: Int? = null): Estimate {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var type = routedDeviceType
        if (type == null && am != null) {
            try {
                val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .filter { it.isSink }
                val priority = listOf(
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_HEARING_AID,
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
                )
                type = priority.firstOrNull { p -> outs.any { it.type == p } }
                    ?: outs.firstOrNull()?.type
            } catch (e: Exception) { }
        }
        val t = type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        var latency = routeDefaultMs(t)
        // Hardware buffer can only add delay; if it is bigger than the route
        // default, trust it more.
        try {
            val frames = am?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
                ?.toIntOrNull() ?: 0
            val rate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toIntOrNull() ?: 0
            if (frames > 0 && rate > 0) {
                val bufferMs = frames * 1000L / rate
                // Double-buffered output path.
                latency = maxOf(latency, bufferMs * 2)
            }
        } catch (e: Exception) { }
        return Estimate(TimingBalance.clampAutoLatency(latency), routeName(t))
    }

    /**
     * Refine from MediaPlayer's render timestamp while playing (API 28+).
     * Returns null when unavailable or implausible; caller keeps estimate.
     */
    fun measuredFromTimestamp(anchorMediaTimeUs: Long, anchorSystemNanoTime: Long,
                              clockRate: Float, playerPositionMs: Long,
                              nowNanoTime: Long = System.nanoTime()): Long? {
        if (anchorMediaTimeUs < 0 || clockRate <= 0f) return null
        val audibleUs = anchorMediaTimeUs +
            ((nowNanoTime - anchorSystemNanoTime) / 1000.0 * clockRate).toLong()
        val latencyMs = playerPositionMs - audibleUs / 1000L
        // Plausible output latency only; anything else means the timestamp
        // anchor is not describing the render path on this device.
        return if (latencyMs in 5..TimingBalance.MAX_AUTO_LATENCY_MS) latencyMs else null
    }

    val timestampSupported: Boolean get() = Build.VERSION.SDK_INT >= 28
}
