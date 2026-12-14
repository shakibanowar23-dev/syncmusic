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
                    prepared = true
                    onReady(true)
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
    val isPlaying: Boolean get() = try { mp?.isPlaying == true } catch (e: Exception) { false }

    /** Start at a local wall-clock time at the given position. */
    fun playAt(localStartTimeMs: Long, positionMs: Long) {
        val p = mp ?: return
        handler.removeCallbacksAndMessages(null)
        val delay = localStartTimeMs - System.currentTimeMillis()
        try {
            if (delay > 30) {
                p.seekTo(positionMs.toInt().coerceAtLeast(0))
                handler.postDelayed({ try { p.start() } catch (e: Exception) {} }, delay)
            } else {
                // Already late: jump to where we should be and start now.
                p.seekTo((positionMs - delay).toInt().coerceAtLeast(0))
                p.start()
            }
        } catch (e: Exception) { }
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
            val params = PlaybackParams().setSpeed(speed)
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
