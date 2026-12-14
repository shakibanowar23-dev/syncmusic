package com.anowar.syncmusic.player

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.PowerManager
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import java.io.File

/** MediaPlayer wrapper with scheduled start. Calls expected on main thread. */
class PlayerController(private val context: Context? = null) {
    private var mp: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    var prepared: Boolean = false; private set
    var durationMs: Long = 0; private set
    var onCompletion: (() -> Unit)? = null
    var onSessionReady: ((Int) -> Unit)? = null

    /**
     * Async prepare (sync prepare() on the UI thread could freeze/ANR the app
     * on large files — one reason the MVP felt broken). Callback on main thread.
     */
    fun prepareFile(file: File, onReady: (Boolean) -> Unit) {
        release()
        try {
            val p = MediaPlayer()
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            context?.let { p.setWakeMode(it, PowerManager.PARTIAL_WAKE_LOCK) }
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { onCompletion?.invoke() }
            p.setOnErrorListener { _, _, _ ->
                if (mp === p) { prepared = false }
                true
            }
            p.setOnPreparedListener {
                if (mp === p) {
                    durationMs = p.duration.toLong()
                    // Prime the decoder: seek to 0 and only report ready
                    // after the seek completes, so the first start is
                    // instant instead of stuttering while buffering.
                    var primed = false
                    p.setOnSeekCompleteListener {
                        if (mp === p && !primed) {
                            primed = true
                            prepared = true
                            try { onSessionReady?.invoke(p.audioSessionId) } catch (e: Exception) {}
                            onReady(true)
                        }
                    }
                    try { p.seekTo(0) } catch (e: Exception) {
                        prepared = true; onReady(true)
                    }
                    // Safety: never hang READY if seek-complete never fires.
                    handler.postDelayed({
                        if (mp === p && !primed) {
                            primed = true; prepared = true; onReady(true)
                        }
                    }, 1500)
                }
            }
            mp = p
            p.prepareAsync()
        } catch (e: Exception) {
            prepared = false
            onReady(false)
        }
    }

    val positionMs: Long get() = try { mp?.currentPosition?.toLong() ?: 0 } catch (e: Exception) { 0 }

    /** Current output device type (speaker/Bluetooth/...), API 28+. */
    fun routedDeviceType(): Int? = try {
        if (android.os.Build.VERSION.SDK_INT >= 28) mp?.routedDevice?.type else null
    } catch (e: Exception) { null }

    /** Measured output latency from the render timestamp, if plausible. */
    fun measuredLatencyMs(): Long? {
        val p = mp ?: return null
        if (!AudioLatency.timestampSupported || !isPlaying) return null
        return try {
            val ts = p.timestamp ?: return null
            AudioLatency.measuredFromTimestamp(
                ts.anchorMediaTimeUs, ts.anchorSystemNanoTime,
                ts.mediaClockRate, positionMs)
        } catch (e: Exception) { null }
    }
    val isPlaying: Boolean get() = try { mp?.isPlaying == true } catch (e: Exception) { false }

    /**
     * Start at a local wall-clock time at the given position.
     * Waits for seek-complete before starting: calling start() right after
     * seekTo() made playback begin, then jump when the seek landed —
     * a clear stutter, worst for late joiners.
     */
    fun playAt(localStartTimeMs: Long, positionMs: Long) {
        val p = mp ?: return
        if (!prepared) return
        handler.removeCallbacksAndMessages(null)
        var started = false
        fun startNow() {
            if (started || mp !== p) return
            started = true
            try { if (!p.isPlaying) p.start() } catch (e: Exception) {}
        }
        p.setOnSeekCompleteListener {
            if (mp !== p || started) return@setOnSeekCompleteListener
            val delay = localStartTimeMs - System.currentTimeMillis()
            if (delay > 20) handler.postDelayed({ startNow() }, delay) else startNow()
        }
        try {
            val delay = localStartTimeMs - System.currentTimeMillis()
            val target = if (delay > 20) positionMs else positionMs - delay
            p.seekTo(target.toInt().coerceAtLeast(0))
            // Safety net if seek-complete never fires.
            handler.postDelayed({ startNow() }, maxOf(delay, 0L) + 1200)
        } catch (e: Exception) { startNow() }
    }

    fun pauseAt(localTimeMs: Long) {
        val p = mp ?: return
        handler.removeCallbacksAndMessages(null)
        val delay = localTimeMs - System.currentTimeMillis()
        if (delay > 30) {
            handler.postDelayed({ try { if (p.isPlaying) p.pause() } catch (e: Exception) {} }, delay)
        } else {
            try { if (p.isPlaying) p.pause() } catch (e: Exception) {}
        }
    }

    fun seekTo(positionMs: Long) {
        try { mp?.seekTo(positionMs.toInt().coerceAtLeast(0)) } catch (e: Exception) {}
    }

    private var currentSpeed = 1.0f
    fun setSpeed(speed: Float) {
        val p = mp ?: return
        if (!isPlaying) return
        // Called every 500ms by the drift loop; only touch the player on change
        // (resetting PlaybackParams constantly caused audible glitches).
        if (kotlin.math.abs(speed - currentSpeed) < 0.001f) return
        currentSpeed = speed
        try {
            // Varispeed (pitch follows speed): at ±0.5% inaudible, and
            // avoids time-stretch resampling glitches on low-end phones.
            val params = PlaybackParams().setSpeed(speed).setPitch(speed)
            p.playbackParams = params
        } catch (e: Exception) { }
    }

    fun setVolume(v: Float) {
        try { mp?.setVolume(v, v) } catch (e: Exception) {}
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        try { mp?.release() } catch (e: Exception) {}
        mp = null
        currentSpeed = 1.0f
        prepared = false
        durationMs = 0
    }
}
