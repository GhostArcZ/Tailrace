package com.tailrace.baselineprofile

import android.content.Intent
import android.util.Log
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.regex.Pattern
import kotlin.concurrent.thread

internal const val PACKAGE = "com.tailrace.app"
internal const val WAIT_MS = 60_000L

/** Opens the app and closes its one-time notification question, if it is up. */
internal fun MacrobenchmarkScope.openApp() {
    show()
    device.findObject(By.text("Not now"))?.click()
    waitFor(By.desc("Browser"))
}

/**
 * Brings the app up. The library gives the first picture 5 seconds, too few for an emulator without
 * hardware help; there, what the caller waits for next tells whether the app came up.
 */
private fun MacrobenchmarkScope.show(intent: Intent? = null) {
    try {
        if (intent == null) startActivityAndWait() else startActivityAndWait(intent)
    } catch (e: IllegalStateException) {
        Log.w("Journeys", "The app takes long to open", e)
    }
}

internal fun MacrobenchmarkScope.waitFor(what: BySelector) =
    checkNotNull(device.wait(Until.findObject(what), WAIT_MS)) { "Not on screen: $what" }

internal fun MacrobenchmarkScope.tap(what: BySelector) {
    waitFor(what).click()
    device.waitForIdle()
}

/** Settings, from the menu of the Downloads list. */
internal fun MacrobenchmarkScope.openSettings() {
    tap(By.desc("More options"))
    tap(By.text("Settings"))
    waitFor(By.text("Speed and connections"))
}

/** Scrolls the list on screen down and up again. */
internal fun MacrobenchmarkScope.flingList(times: Int = 1) {
    val list = device.findObject(By.scrollable(true)) ?: return
    // Away from the edges, where a swipe goes back.
    list.setGestureMargin(device.displayWidth / 5)
    repeat(times) {
        list.fling(Direction.DOWN)
        list.fling(Direction.UP)
    }
}

/**
 * Puts [count] downloads in the app, from a server on the phone itself that sends each slowly: a
 * few are running and the rest wait in line, which is what the Downloads list has to draw live.
 */
internal fun MacrobenchmarkScope.addDownloads(server: SlowServer, count: Int) {
    show(
        Intent(Intent.ACTION_SEND).setPackage(PACKAGE).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, (1..count).joinToString("\n") { "http://127.0.0.1:${server.port}/file-$it.bin" }),
    )
    // The button holds its words; "Download now" for one link, "Download 12" for several.
    tap(By.clickable(true).enabled(true).hasDescendant(By.text(Pattern.compile("Download (now|\\d+.*)"))))
    waitFor(By.textStartsWith("file-"))
}

/** A web server whose files never seem to end, for downloads that stay on screen while they are measured. */
internal class SlowServer(private val fileBytes: Long = 64L shl 20, private val bytesPerSecond: Int = 256 shl 10) : AutoCloseable {
    private val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: return@thread
                thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
            }
        }
    }

    private fun serve(client: Socket) {
        val lines = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val output = client.getOutputStream()
        while (true) {
            val method = (lines.readLine() ?: return).substringBefore(' ')
            var range: String? = null
            while (true) {
                val line = lines.readLine() ?: return
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter('=').trim()
            }
            val from = range?.substringBefore('-')?.toLongOrNull() ?: 0
            val to = range?.substringAfter('-')?.toLongOrNull() ?: (fileBytes - 1)
            val status = if (range == null) "200 OK" else "206 Partial Content\r\nContent-Range: bytes $from-$to/$fileBytes"
            output.write("HTTP/1.1 $status\r\nContent-Length: ${to - from + 1}\r\nAccept-Ranges: bytes\r\nETag: \"1\"\r\n\r\n".toByteArray())
            if (method == "HEAD") continue
            var left = to - from + 1
            val chunk = ByteArray(bytesPerSecond / CHUNKS_PER_SECOND)
            while (left > 0) {
                val n = minOf(left, chunk.size.toLong()).toInt()
                output.write(chunk, 0, n)
                left -= n
                Thread.sleep(1000L / CHUNKS_PER_SECOND)
            }
        }
    }

    override fun close() = socket.close()

    private companion object {
        const val CHUNKS_PER_SECOND = 8
    }
}
