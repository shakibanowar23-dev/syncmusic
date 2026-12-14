package com.anowar.syncmusic.ui

/**
 * Pure padding math for system-window insets (unit-testable, no Android types).
 *
 * targetSdk 35 makes Android draw the app edge-to-edge by default, so without
 * this the header slides under the status bar (battery/charging icons) and
 * the bottom navigation slides under the system navigation bar. The root
 * view gets padding equal to the largest inset on each side, which keeps all
 * content inside the safe area on every Android version / gesture mode.
 */
object SystemInsets {

    data class Pad(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /**
     * @param bars    status-bar + navigation-bar insets
     * @param cutout  display-cutout (notch/punch-hole) insets
     * @param imeBottom on-screen keyboard height (0 when hidden); content
     *                  lifts above the keyboard instead of hiding behind it
     */
    fun combine(bars: Pad, cutout: Pad, imeBottom: Int): Pad = Pad(
        left = maxOf(bars.left, cutout.left, 0),
        top = maxOf(bars.top, cutout.top, 0),
        right = maxOf(bars.right, cutout.right, 0),
        bottom = maxOf(bars.bottom, cutout.bottom, imeBottom, 0)
    )
}
