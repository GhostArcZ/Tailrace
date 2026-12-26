package com.tailrace.app.engine.torrent

import com.tailrace.app.ui.details.flagOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class PeerCountriesTest {
    /** The table the app ships. */
    private val table = File("src/main/res/raw/countries.bin").inputStream().use(CountryTable::read)

    @Test
    fun `finds the country of addresses with well-known owners`() {
        // RIPE NCC and Deutsche Telekom, NIC.br, JPRS, the University of Cape Town.
        assertEquals("NL", table.countryOf("193.0.6.139:6881"))
        assertEquals("DE", table.countryOf("217.0.0.1:51413"))
        assertEquals("BR", table.countryOf("200.160.2.3:6881"))
        assertEquals("ZA", table.countryOf("137.158.0.1:6881"))
        assertEquals("NL", table.countryOf("[2001:67c:2e8:22::c100:68b]:6881"))
        assertEquals("BR", table.countryOf("[2001:12ff:0:2::3]:6881"))
    }

    @Test
    fun `an IPv4 address written as IPv6 is found as IPv4`() {
        assertEquals("NL", table.countryOf("[::ffff:193.0.6.139]:6881"))
    }

    @Test
    fun `private, unassigned and nonsense addresses have no country`() {
        listOf("192.168.1.20:6881", "10.0.0.1:6881", "172.16.4.4:6881", "100.64.1.2:6881", "169.254.1.1:6881", "127.0.0.1:80", "0.0.0.0:1", "255.255.255.255:1", "[fe80::1%wlan0]:6881", "[fd12:3456::1]:6881", "[::1]:6881", "", "6881", "1.2.3:4")
            .forEach { assertNull(it, table.countryOf(it)) }
    }

    @Test
    fun `a name is never looked up`() {
        // "de.ad" and "face.cafe" are made of hexadecimal digits only.
        listOf("cdn.example.org:443", "localhost:80", "de.ad:80", "face.cafe:80").forEach { assertNull(it, table.countryOf(it)) }
    }

    @Test
    fun `a flag is the country's two letters as regional indicators`() {
        assertEquals("\uD83C\uDDE9\uD83C\uDDEA", flagOf("DE"))
    }

    @Test
    fun `the next announce is counted on the clock libtorrent uses`() {
        val now = 5_000_000_000_000L // 5000 s, in nanoseconds
        assertEquals(1800L, secondsUntil(6_800_000, now))
        assertEquals("a part of a second counts as one", 1L, secondsUntil(5_000_100, now))
        assertNull("due now", secondsUntil(5_000_000, now))
        assertNull("passed", secondsUntil(4_000_000, now))
        assertNull("never set", secondsUntil(Long.MIN_VALUE, now))
        assertNull("libtorrent's far future", secondsUntil(Long.MAX_VALUE, now))
    }
}
