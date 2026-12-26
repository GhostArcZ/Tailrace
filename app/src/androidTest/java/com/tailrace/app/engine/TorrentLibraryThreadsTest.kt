package com.tailrace.app.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentBuilder
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.libtorrent
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * libtorrent hashes on several threads at once (its network, disk and hashing threads, and the app's
 * own that read a .torrent). The library from Maven has an OpenSSL made without threads, whose shared
 * SHA-1 was freed under them: a crash on phones with memory tagging, damaged memory on the others.
 * With that library this test takes the whole process down (see third_party/libtorrent4j).
 */
@RunWith(AndroidJUnit4::class)
class TorrentLibraryThreadsTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "torrent-threads-test")

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun hashesOnManyThreadsAtOnce() {
        dir.mkdirs()
        val info = "d6:lengthi16384e4:name4:test12:piece lengthi16384e6:pieces20:".toByteArray() + ByteArray(20) { it.toByte() } + "e".toByteArray()
        val torrent = File(dir, "test.torrent").apply { writeBytes("d4:info".toByteArray() + info + "e".toByteArray()) }
        val expected = MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02x".format(it) }

        val start = CountDownLatch(1)
        val right = AtomicInteger()
        val threads = List(THREADS) {
            thread {
                start.await()
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS)
                while (System.nanoTime() < until) {
                    // Reading it hashes its info part: that is the torrent's info-hash.
                    val hash = TorrentInfo(libtorrent.load_torrent_file(torrent.absolutePath).ti_ptr()).infoHash().toHex()
                    assertEquals(expected, hash)
                    right.incrementAndGet()
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertTrue("read ${right.get()} times", right.get() > THREADS)
    }

    /** A session checks files that are all there: the disk and hashing threads read and hash every piece. */
    @Test
    fun checksFilesInASession() {
        dir.mkdirs()
        val content = File(dir, "content").apply { mkdirs() }
        val random = Random(1)
        repeat(4) { File(content, "$it.bin").writeBytes(random.nextBytes(8 shl 20)) }
        val bytes = TorrentBuilder().path(content).pieceSize(64 shl 10).generate().entry().bencode()
        val torrent = File(dir, "content.torrent").apply { writeBytes(bytes) }

        val session = SessionManager(false)
        session.start(SessionParams(SettingsPack().listenInterfaces("127.0.0.1:0")))
        try {
            val info = TorrentInfo(libtorrent.load_torrent_file(torrent.absolutePath).ti_ptr())
            session.download(info, dir)
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (session.find(info.infoHash())?.status()?.isSeeding != true && System.nanoTime() < until) Thread.sleep(200)
            val status = session.find(info.infoHash()).status()
            assertTrue("${status.state()} ${status.progress()}", status.isSeeding)
        } finally {
            session.stop()
        }
    }

    private companion object {
        const val THREADS = 8
        const val SECONDS = 20L
    }
}
