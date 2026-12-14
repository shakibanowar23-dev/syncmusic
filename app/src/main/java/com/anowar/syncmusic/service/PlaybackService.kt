package com.anowar.syncmusic.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import com.anowar.syncmusic.MainActivity

/**
 * Foreground mediaPlayback service: keeps party + playback alive with the
 * app minimized / screen off, and shows a media-style notification
 * (song, playing/paused, party status, Play/Pause) on lock screen & shade.
 */
class PlaybackService : Service() {
    private var session: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "SyncMusic").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = sendControl(PartyState.ACT_PLAY_PAUSE)
                override fun onPause() = sendControl(PartyState.ACT_PLAY_PAUSE)
                override fun onStop() = sendControl(PartyState.ACT_LEAVE)
            })
            isActive = true
        }
    }

    private fun sendControl(action: String) {
        sendBroadcast(Intent(PartyState.ACTION_CONTROL).setPackage(packageName)
            .putExtra(PartyState.EXTRA_ACTION, action))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "syncmusic_playback"
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "SyncMusic playback", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val song = intent?.getStringExtra("song") ?: PartyState.song(this)
        val status = intent?.getStringExtra("status") ?: PartyState.status(this)
        val playing = intent?.getBooleanExtra("playing", PartyState.playing(this)) ?: false
        val isHost = intent?.getBooleanExtra("isHost", PartyState.isHost(this)) ?: false

        session?.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, song)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "SyncMusic party")
            .build())
        session?.setPlaybackState(PlaybackState.Builder()
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (playing) 1f else 0f)
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
            .build())

        val openApp = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun controlIntent(action: String, code: Int) = PendingIntent.getBroadcast(this, code,
            Intent(PartyState.ACTION_CONTROL).setPackage(packageName)
                .putExtra(PartyState.EXTRA_ACTION, action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val builder = Notification.Builder(this, channelId)
            .setContentTitle(song)
            .setContentText(status.ifEmpty { if (playing) "Playing together" else "SyncMusic party" })
            .setSubText(if (isHost) "Host" else "Listener")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (isHost) {
            builder.addAction(Notification.Action.Builder(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play",
                controlIntent(PartyState.ACT_PLAY_PAUSE, 21)).build())
        }
        builder.addAction(Notification.Action.Builder(
            android.R.drawable.ic_menu_close_clear_cancel, "Leave party",
            controlIntent(PartyState.ACT_LEAVE, 22)).build())
        val style = Notification.MediaStyle().setShowActionsInCompactView(0)
        session?.sessionToken?.let { style.setMediaSession(it) }
        builder.setStyle(style)

        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, notification)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { session?.release() } catch (e: Exception) {}
        super.onDestroy()
    }
}
