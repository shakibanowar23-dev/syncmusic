package com.anowar.syncmusic.service

import android.content.Context

/** Shared party state for notification + widget (persisted for widget process). */
object PartyState {
    const val ACTION_CONTROL = "com.anowar.syncmusic.CONTROL"
    const val EXTRA_ACTION = "action"
    const val ACT_PLAY_PAUSE = "play_pause"
    const val ACT_LEAVE = "leave"

    fun save(ctx: Context, song: String, status: String, playing: Boolean, isHost: Boolean, members: Int) {
        ctx.getSharedPreferences("party_state", Context.MODE_PRIVATE).edit()
            .putString("song", song).putString("status", status)
            .putBoolean("playing", playing).putBoolean("isHost", isHost)
            .putInt("members", members).apply()
    }
    fun song(ctx: Context) = ctx.getSharedPreferences("party_state", Context.MODE_PRIVATE)
        .getString("song", "No party yet — tap to open") ?: ""
    fun status(ctx: Context) = ctx.getSharedPreferences("party_state", Context.MODE_PRIVATE)
        .getString("status", "") ?: ""
    fun playing(ctx: Context) = ctx.getSharedPreferences("party_state", Context.MODE_PRIVATE)
        .getBoolean("playing", false)
    fun isHost(ctx: Context) = ctx.getSharedPreferences("party_state", Context.MODE_PRIVATE)
        .getBoolean("isHost", false)
}
