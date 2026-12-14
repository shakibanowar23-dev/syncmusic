package com.anowar.syncmusic

import com.anowar.syncmusic.network.Protocol
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProtocolTest {

    @Test
    fun joinLinkRoundTrip() {
        val link = Protocol.joinLink("192.168.43.1", 47821, "1234")
        val parsed = Protocol.parseJoinLink(link)!!
        assertEquals("192.168.43.1", parsed.ip)
        assertEquals(47821, parsed.port)
        assertEquals("1234", parsed.code)
    }

    @Test
    fun joinLinkRejectsGarbage() {
        assertNull(Protocol.parseJoinLink("hello"))
        assertNull(Protocol.parseJoinLink("syncmusic://join?ip=1.2.3.4"))
        assertNull(Protocol.parseJoinLink("syncmusic://other?ip=1.2.3.4&code=1"))
        assertNull(Protocol.parseJoinLink(""))
    }

    @Test
    fun joinLinkWithHotspotRoundTrip() {
        val link = Protocol.joinLink("192.168.43.1", 47821, "4321",
            hostName = "Redmi 12", ssid = "My Hotspot", pass = "p@ss word&1")
        val parsed = Protocol.parseJoinLink(link)!!
        assertEquals("Redmi 12", parsed.hostName)
        assertEquals("My Hotspot", parsed.ssid)
        assertEquals("p@ss word&1", parsed.pass)
        assertEquals("4321", parsed.code)
    }

    @Test
    fun joinLinkDefaultsPort() {
        val parsed = Protocol.parseJoinLink("syncmusic://join?ip=10.0.0.5&code=9999")!!
        assertEquals(Protocol.TCP_PORT, parsed.port)
    }
}