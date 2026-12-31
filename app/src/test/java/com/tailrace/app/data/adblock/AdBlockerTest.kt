package com.tailrace.app.data.adblock

import com.tailrace.app.domain.model.AdBlockServers
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class DnsMessageTest {
    @Test
    fun aQuestionIsWrittenAsRfc1035Says() {
        val q = DnsMessage.query("ads.example.com")
        val expected = byteArrayOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
            byteArrayOf(3) + "ads".toByteArray() + byteArrayOf(7) + "example".toByteArray() + byteArrayOf(3) + "com".toByteArray() +
            byteArrayOf(0, 0, 1, 0, 1)
        assertArrayEquals(expected, q)
    }

    /** An answer as a server writes it: the question, then A records pointing back at its name. */
    private fun answer(rcode: Int, vararg records: Pair<ByteArray, Long>): ByteArray {
        val question = DnsMessage.query("ads.example.com").copyOfRange(12, DnsMessage.query("ads.example.com").size)
        var out = byteArrayOf(0, 0, 0x81.toByte(), (0x80 or rcode).toByte(), 0, 1, 0, records.size.toByte(), 0, 0, 0, 0) + question
        for ((address, ttl) in records) {
            val type = if (address.size == 4) 1 else 28
            out += byteArrayOf(0xC0.toByte(), 12, 0, type.toByte(), 0, 1) +
                byteArrayOf((ttl shr 24).toByte(), (ttl shr 16).toByte(), (ttl shr 8).toByte(), ttl.toByte()) +
                byteArrayOf(0, address.size.toByte()) + address
        }
        return out
    }

    @Test
    fun theNullAddressAndNoSuchDomainAreBlockedARealAddressIsNot() {
        val adguard = DnsMessage.parse(answer(0, byteArrayOf(0, 0, 0, 0) to 3600))
        assertTrue(adguard.blocked)
        assertEquals(3600L, adguard.ttlSeconds)
        assertTrue("Mullvad: no such domain", DnsMessage.parse(answer(3)).blocked)
        val real = DnsMessage.parse(answer(0, byteArrayOf(93, 184.toByte(), 216.toByte(), 34) to 300, byteArrayOf(1, 2, 3, 4) to 120))
        assertFalse(real.blocked)
        assertEquals(2, real.addresses.size)
        assertEquals(120L, real.ttlSeconds)
        assertFalse("no answer at all isn't a block", DnsMessage.parse(answer(0)).blocked)
        assertTrue(DnsMessage.parse(answer(0, ByteArray(16) to 60)).blocked)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aCutShortAnswerIsRefused() {
        val whole = answer(0, byteArrayOf(1, 2, 3, 4) to 60)
        DnsMessage.parse(whole.copyOf(whole.size - 3))
    }

    @Test
    fun whatIsNoAnswerIsRefused() {
        val whole = answer(0, byteArrayOf(1, 2, 3, 4) to 60)
        val question = whole.copyOf().also { it[2] = 1 }
        val pointerAtTheEnd = answer(0) .copyOf(13).also { it[12] = 0xC0.toByte() }
        val reserved = whole.copyOf().also { it[12] = 0x41 }
        val questionCutShort = answer(0).let { it.copyOf(it.size - 2) }
        for (bad in listOf(question, pointerAtTheEnd, reserved, questionCutShort)) {
            assertThrows(IllegalArgumentException::class.java) { DnsMessage.parse(bad) }
        }
    }

    @Test
    fun onlyAHostNameIsAskedAbout() {
        assertThrows(IllegalArgumentException::class.java) { DnsMessage.query("caf\u00e9.example") }
        assertThrows(IllegalArgumentException::class.java) { DnsMessage.query(List(130) { "a" }.joinToString(".")) }
        assertEquals(255 + 16, DnsMessage.query(List(127) { "a" }.joinToString(".")).size)
    }

    /** A server the user typed may send anything, and it is all read into memory. */
    @Test
    fun anAnswerLongerThanADnsMessageIsRefused() {
        val whole = answer(0, byteArrayOf(0, 0, 0, 0) to 60)
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/dns-message").body(Buffer().write(whole)).build())
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/dns-message").body(Buffer().write(whole.copyOf(1_000_000))).build())
            val lookup = OkHttpDohLookup(OkHttpClient())
            val address = server.url("/dns-query").toString()
            assertTrue(lookup.lookup(address, "ads.example.com").blocked)
            assertThrows(IOException::class.java) { lookup.lookup(address, "ads.example.com") }
        }
    }
}

class AdBlockerTest {
    private var now = 0L
    private val asked = AtomicInteger()
    private var down = false
    private val blockedHosts = setOf("ads.example.com", "tracker.example.net")
    private val blocker = AdBlocker(
        lookup = { _, host ->
            asked.incrementAndGet()
            if (down) throw IOException("down")
            if (host in blockedHosts) DnsMessage.Answer(0, listOf(ByteArray(4)), 3600) else DnsMessage.Answer(0, listOf(byteArrayOf(1, 2, 3, 4)), 120)
        },
        time = { now },
    )

    @Test
    fun offItBlocksNothingAndAsksNothing() {
        assertFalse(blocker.blocks("https://ads.example.com/a.js"))
        assertEquals(0, asked.get())
    }

    @Test
    fun onItBlocksWhatTheServerListsAndAsksOncePerHost() {
        blocker.configure(true, AdBlockServers.DEFAULT)
        assertTrue(blocker.blocks("https://ads.example.com/a.js"))
        assertTrue(blocker.blocks("https://ads.example.com/b.png?x=1"))
        assertFalse(blocker.blocks("https://news.example.org/"))
        assertEquals(2, asked.get())
        // Kept as long as the server said (a real address: 120 s, at least a minute).
        now += 119_000
        blocker.blocks("https://news.example.org/")
        assertEquals(2, asked.get())
        now += 2_000
        blocker.blocks("https://news.example.org/")
        assertEquals(3, asked.get())
    }

    @Test
    fun whatIsKnownCanBeAskedWithoutWaiting() {
        blocker.configure(true, AdBlockServers.DEFAULT)
        assertFalse("not asked yet: not known", blocker.knownBlocked("https://ads.example.com/"))
        blocker.blocks("https://ads.example.com/")
        assertTrue(blocker.knownBlocked("https://ads.example.com/page"))
        assertEquals(1, asked.get())
    }

    @Test
    fun localAddressesAreNeverAskedAbout() {
        blocker.configure(true, AdBlockServers.DEFAULT)
        listOf("http://127.0.0.1:8080/", "http://192.168.1.1/", "http://[::1]/", "http://localhost/", "http://router.local/", "http://nas.lan/", "http://intranet/")
            .forEach { assertFalse(it, blocker.blocks(it)) }
        assertEquals(0, asked.get())
    }

    @Test
    fun aServerThatIsDownBlocksNothingAndIsNotAskedAgainAtOnce() {
        blocker.configure(true, AdBlockServers.DEFAULT)
        down = true
        assertFalse(blocker.blocks("https://ads.example.com/a.js"))
        assertFalse(blocker.blocks("https://ads.example.com/b.js"))
        assertEquals(1, asked.get())
        down = false
        now += 31_000
        assertTrue(blocker.blocks("https://ads.example.com/a.js"))
    }

    @Test
    fun anotherServerStartsFromNothing() {
        blocker.configure(true, AdBlockServers.DEFAULT)
        blocker.blocks("https://ads.example.com/a.js")
        blocker.configure(true, AdBlockServers.MULLVAD)
        blocker.blocks("https://ads.example.com/a.js")
        assertEquals(2, asked.get())
    }

    @Test
    fun serverAddressesAreChecked() {
        assertTrue(AdBlockServers.isValid("https://dns.adguard-dns.com/dns-query"))
        assertTrue(AdBlockServers.isValid(" https://doh.example.org:8443/q "))
        assertFalse(AdBlockServers.isValid("http://dns.adguard-dns.com/dns-query"))
        assertFalse(AdBlockServers.isValid("https://localhost/dns-query"))
        assertFalse(AdBlockServers.isValid("https://dns example.com/"))
        assertFalse(AdBlockServers.isValid("dns.adguard-dns.com"))
        for (bad in listOf("https://.", "https://a..b/", "https://doh.example.org:99999/", "https://user:word@doh.example.org/")) {
            assertFalse(bad, AdBlockServers.isValid(bad))
        }
    }

    @Test
    fun severalHostsWithoutAnAnswerAndNoOtherWaitsForTheServer() {
        blocker.configure(true, AdBlockServers.DEFAULT)
        down = true
        repeat(3) { blocker.blocks("https://site$it.example.org/") }
        assertEquals(3, asked.get())
        repeat(20) { assertFalse(blocker.blocks("https://other$it.example.org/")) }
        assertEquals("taken to be down", 3, asked.get())
        // After a while one asks, the others go on at once.
        now += 30_000
        blocker.blocks("https://a.example.org/")
        blocker.blocks("https://b.example.org/")
        assertEquals(4, asked.get())
        down = false
        now += 30_000
        blocker.blocks("https://c.example.org/")
        assertTrue("it answers again", blocker.blocks("https://ads.example.com/a.js"))
    }
}
