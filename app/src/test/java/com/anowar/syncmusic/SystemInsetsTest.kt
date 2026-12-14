package com.anowar.syncmusic

import com.anowar.syncmusic.ui.SystemInsets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SystemInsetsTest {

    private fun pad(l: Int, t: Int, r: Int, b: Int) = SystemInsets.Pad(l, t, r, b)

    @Test fun `status and navigation bars pad top and bottom`() {
        // Typical phone: 80px status bar, 120px 3-button nav bar.
        val p = SystemInsets.combine(pad(0, 80, 0, 120), pad(0, 0, 0, 0), 0)
        assertEquals(pad(0, 80, 0, 120), p)
    }

    @Test fun `gesture nav bar still pads bottom`() {
        val p = SystemInsets.combine(pad(0, 80, 0, 40), pad(0, 0, 0, 0), 0)
        assertEquals(40, p.bottom)
    }

    @Test fun `cutout wins when larger than bars`() {
        val p = SystemInsets.combine(pad(0, 60, 0, 40), pad(90, 100, 0, 0), 0)
        assertEquals(pad(90, 100, 0, 40), p)
    }

    @Test fun `keyboard lifts content above nav bar`() {
        val p = SystemInsets.combine(pad(0, 80, 0, 120), pad(0, 0, 0, 0), 700)
        assertEquals(700, p.bottom)
        assertEquals(80, p.top)
    }

    @Test fun `zero insets give zero padding and negatives clamp`() {
        assertEquals(pad(0, 0, 0, 0),
            SystemInsets.combine(pad(0, 0, 0, 0), pad(0, 0, 0, 0), 0))
        assertEquals(pad(0, 0, 0, 0),
            SystemInsets.combine(pad(-5, -1, -2, -3), pad(0, 0, 0, 0), -10))
    }
}
