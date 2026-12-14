package com.anowar.syncmusic.ui

/** Pure page-navigation logic (unit-testable, no Android dependencies). */
object PageNav {
    val TABS = listOf("Home", "Party", "Player", "Lyrics")
    const val HOME = 0
    const val PARTY = 1
    const val PLAYER = 2
    const val LYRICS = 3

    fun clamp(index: Int): Int = index.coerceIn(0, TABS.lastIndex)

    /** Direction of slide animation: +1 forward, -1 back, 0 none. */
    fun direction(from: Int, to: Int): Int = when {
        to > from -> 1
        to < from -> -1
        else -> 0
    }

    /**
     * Decide page change from a swipe: returns new page or null to stay.
     * dx/dy in px, durationMs of the gesture. Horizontal-dominant, fast enough.
     */
    fun swipeTarget(current: Int, dx: Float, dy: Float, durationMs: Long): Int? {
        if (durationMs > 700) return null
        if (kotlin.math.abs(dx) < 130f) return null
        if (kotlin.math.abs(dy) > kotlin.math.abs(dx) * 0.6f) return null
        val next = if (dx < 0) current + 1 else current - 1
        return if (next in TABS.indices) next else null
    }

    /** Back press: go Home first, then leave session, then exit. */
    fun backAction(current: Int, inSession: Boolean): String = when {
        current != HOME -> "home"
        inSession -> "leave"
        else -> "exit"
    }
}
