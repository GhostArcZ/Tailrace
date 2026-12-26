package com.tailrace.app.engine

import com.tailrace.app.engine.http.TimeoutDns
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch

class TimeoutDnsTest {
    private val address = InetAddress.getByAddress("example.test", byteArrayOf(10, 0, 0, 1))

    @Test
    fun anAnswerPassesThrough() {
        val dns = TimeoutDns(1_000, Dns { listOf(address) })
        assertEquals(listOf(address), dns.lookup("example.test"))
    }

    @Test
    fun aLookupThatHangsEndsAsAnUnknownHost() {
        val hang = CountDownLatch(1)
        val dns = TimeoutDns(100, Dns {
            hang.await()
            listOf(address)
        })
        val started = System.nanoTime()
        try {
            dns.lookup("example.test")
            fail("expected a timeout")
        } catch (e: UnknownHostException) {
            assertTrue(e.message.orEmpty().contains("timed out"))
        } finally {
            hang.countDown()
        }
        assertTrue("gave up in time", (System.nanoTime() - started) / 1_000_000 < 2_000)
    }

    @Test
    fun aLookupAfterOneTimedOutAsksAfresh() {
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val hang = CountDownLatch(1)
        val dns = TimeoutDns(100, Dns {
            if (calls.incrementAndGet() == 1) hang.await()
            listOf(address)
        })
        try {
            try {
                dns.lookup("example.test")
                fail("expected a timeout")
            } catch (_: UnknownHostException) {
            }
            // The first lookup still hangs; the second doesn't wait on it.
            assertEquals(listOf(address), dns.lookup("example.test"))
            assertEquals(2, calls.get())
        } finally {
            hang.countDown()
        }
    }

    @Test
    fun aFailedLookupKeepsItsOwnError() {
        val dns = TimeoutDns(1_000, Dns { throw UnknownHostException("no such host") })
        try {
            dns.lookup("example.test")
            fail("expected a failure")
        } catch (e: UnknownHostException) {
            assertEquals("no such host", e.message)
        }
    }

    @Test
    fun concurrentLookupsForSameHostShareOneDelegateCall() {
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val dns = TimeoutDns(2_000, Dns {
            calls.incrementAndGet()
            entered.countDown()
            release.await()
            listOf(address)
        })
        val results = java.util.concurrent.CopyOnWriteArrayList<List<InetAddress>>()
        val t1 = Thread { results.add(dns.lookup("dedup.test")) }
        val t2 = Thread {
            entered.await()
            results.add(dns.lookup("dedup.test"))
        }
        t1.start()
        t2.start()
        entered.await()
        Thread.sleep(50)
        release.countDown()
        t1.join(2_000)
        t2.join(2_000)
        assertEquals(1, calls.get())
        assertEquals(2, results.size)
        assertEquals(listOf(address), results[0])
        assertEquals(listOf(address), results[1])
    }
}
