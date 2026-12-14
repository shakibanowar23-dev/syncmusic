package com.anowar.syncmusic

import com.anowar.syncmusic.ui.PageNav
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PageNavTest {
    @Test fun tabsAreHomePartyPlayerLyrics() {
        assertEquals(listOf("Home", "Party", "Player", "Lyrics"), PageNav.TABS)
    }
    @Test fun clampKeepsInRange() {
        assertEquals(0, PageNav.clamp(-3)); assertEquals(3, PageNav.clamp(9)); assertEquals(2, PageNav.clamp(2))
    }
    @Test fun swipeLeftGoesForwardRightGoesBack() {
        assertEquals(1, PageNav.swipeTarget(0, -200f, 20f, 300))
        assertEquals(0, PageNav.swipeTarget(1, 200f, 10f, 300))
    }
    @Test fun swipeAtEdgesStays() {
        assertNull(PageNav.swipeTarget(0, 200f, 0f, 300))
        assertNull(PageNav.swipeTarget(3, -200f, 0f, 300))
    }
    @Test fun smallOrVerticalOrSlowSwipeIgnored() {
        assertNull(PageNav.swipeTarget(1, -60f, 0f, 200))
        assertNull(PageNav.swipeTarget(1, -200f, 180f, 200))
        assertNull(PageNav.swipeTarget(1, -200f, 0f, 900))
    }
    @Test fun backGoesHomeThenLeaveThenExit() {
        assertEquals("home", PageNav.backAction(2, true))
        assertEquals("leave", PageNav.backAction(0, true))
        assertEquals("exit", PageNav.backAction(0, false))
    }
    @Test fun directionSigns() {
        assertEquals(1, PageNav.direction(0, 2)); assertEquals(-1, PageNav.direction(3, 1)); assertEquals(0, PageNav.direction(1, 1))
    }
}
