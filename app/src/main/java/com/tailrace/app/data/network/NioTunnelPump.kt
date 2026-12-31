package com.tailrace.app.data.network

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Carries the bytes of every established tunnel of the Browser's relay between the WebView and
 * the proxy on one thread, with non-blocking channels, rather than two threads for each
 * connection (a page holds a dozen or more open). Each direction has a buffer; a side is read from
 * only while the buffer has room, so a slow end slows the other (back pressure) and nothing
 * piles up. An end that stops sending is passed on as a half-close; if nothing more comes the other
 * way for [lingerMs] the tunnel ends, as the end that closed is most likely gone altogether.
 *
 * A channel handed over is the pump's from then on: nothing else may read or write it. Bytes
 * already read beyond what the caller used (after a request's head) go in as the initial data.
 */
internal class NioTunnelPump(private val lingerMs: Long = LINGER_MS) {
    private class Tunnel(
        val client: SocketChannel,
        val remote: SocketChannel,
        clientToRemote: ByteArray,
        remoteToClient: ByteArray,
        /** Only what [remote] sends is passed on; the client is just watched for its end. */
        val answerOnly: Boolean,
        val onClose: () -> Unit,
    ) {
        /** Buffers in append mode: `position` is how many bytes wait to be written. */
        val c2r: ByteBuffer = ByteBuffer.allocate(maxOf(BUFFER, clientToRemote.size)).also { it.put(clientToRemote) }
        val r2c: ByteBuffer = ByteBuffer.allocate(maxOf(BUFFER, remoteToClient.size)).also { it.put(remoteToClient) }
        var clientEof = false
        var remoteEof = false
        var remoteOutShut = false
        var clientOutShut = false

        /** When bytes last went through, in [System.nanoTime]. */
        var movedAt = System.nanoTime()
        @Volatile var clientKey: SelectionKey? = null
        @Volatile var remoteKey: SelectionKey? = null
        val closed = AtomicBoolean(false)
    }

    private val pending = ConcurrentLinkedQueue<Tunnel>()
    private val active: MutableSet<Tunnel> = ConcurrentHashMap.newKeySet()

    private var thread: Thread? = null
    @Volatile
    private var selector: Selector? = null
    private var currentStop: AtomicBoolean? = null

    /**
     * Takes over [client] and [remote], which are connected; [onClose] runs once, when the tunnel is gone.
     * [answerOnly]: the client's one request is through, and nothing else it sends may reach [remote].
     */
    fun bridge(
        client: SocketChannel,
        remote: SocketChannel,
        initialClientToRemote: ByteArray = ByteArray(0),
        initialRemoteToClient: ByteArray = ByteArray(0),
        answerOnly: Boolean = false,
        onClose: () -> Unit = {},
    ) {
        val tunnel = Tunnel(client, remote, if (answerOnly) ByteArray(0) else initialClientToRemote, initialRemoteToClient, answerOnly, onClose)
        try {
            client.configureBlocking(false)
            remote.configureBlocking(false)
            client.socket().tcpNoDelay = true
            remote.socket().tcpNoDelay = true
        } catch (e: IOException) {
            finish(tunnel)
            return
        }
        // Active before it is registered: [closeAll] must find it at every moment from here on.
        active.add(tunnel)
        pending.add(tunnel)
        ensureRunning().wakeup()
    }

    @Synchronized
    private fun ensureRunning(): Selector {
        val running = selector
        val stop = currentStop
        if (running != null && stop != null && !stop.get() && thread?.isAlive == true) return running
        val opened = Selector.open()
        val nextStop = AtomicBoolean(false)
        selector = opened
        currentStop = nextStop
        thread = Thread({ loop(opened, nextStop) }, "browser-relay-nio").apply {
            isDaemon = true
            start()
        }
        return opened
    }

    private fun loop(sel: Selector, stop: AtomicBoolean) {
        val halfClosed = HashSet<Tunnel>()
        try {
            while (!stop.get()) {
                sel.select(if (halfClosed.isEmpty()) IDLE_MS else untilAbandoned(halfClosed))
                if (stop.get()) break
                register(sel, halfClosed)
                if (sel.keys().isEmpty() && letGo(sel)) break
                val keys = sel.selectedKeys().iterator()
                while (keys.hasNext()) {
                    val key = keys.next()
                    keys.remove()
                    (key.attachment() as? Tunnel)?.let { service(it, halfClosed) }
                }
                if (halfClosed.isNotEmpty()) endAbandoned(halfClosed)
            }
        } catch (e: IOException) {
            // The selector failed: its tunnels end, and the next one starts a new selector.
        } finally {
            // Only finish tunnels owned by this selector; a new selector may already have pending work.
            sel.keys().mapNotNull { it.attachment() as? Tunnel }.distinct().forEach(::finish)
            runCatching { sel.close() }
            synchronized(this) {
                if (selector === sel) {
                    selector = null
                    currentStop = null
                    thread = null
                }
            }
        }
    }

    /**
     * Nothing is open: the thread and its selector go, unless a tunnel has come meanwhile. The next one
     * starts new ones, also one handed over just as the relay was closed, which nobody would end them for.
     */
    @Synchronized
    private fun letGo(sel: Selector): Boolean {
        if (pending.isNotEmpty()) return false
        if (selector === sel) {
            selector = null
            currentStop = null
            thread = null
        }
        return true
    }

    /** How long until the first of [halfClosed] may be ended. */
    private fun untilAbandoned(halfClosed: Set<Tunnel>): Long {
        val now = System.nanoTime()
        val idle = halfClosed.maxOf { now - it.movedAt } / 1_000_000L
        return (lingerMs - idle).coerceIn(1L, lingerMs)
    }

    private fun endAbandoned(halfClosed: MutableSet<Tunnel>) {
        val now = System.nanoTime()
        halfClosed.removeIf { t ->
            if (now - t.movedAt >= lingerMs * 1_000_000L) finish(t)
            t.closed.get()
        }
    }

    private fun register(sel: Selector, halfClosed: MutableSet<Tunnel>) {
        while (true) {
            val tunnel = pending.poll() ?: return
            if (tunnel.closed.get()) continue
            try {
                tunnel.clientKey = tunnel.client.register(sel, 0, tunnel)
                tunnel.remoteKey = tunnel.remote.register(sel, 0, tunnel)
                service(tunnel, halfClosed)
            } catch (e: IOException) {
                finish(tunnel)
            } catch (e: CancelledKeyException) {
                finish(tunnel)
            }
        }
    }

    /** Moves what can be moved in both directions, then says what each end is waited for. One that is closed at one end goes into [halfClosed]. */
    private fun service(t: Tunnel, halfClosed: MutableSet<Tunnel>) {
        if (t.closed.get()) return
        t.movedAt = System.nanoTime()
        try {
            if (!t.clientEof && t.c2r.hasRemaining() && t.client.read(t.c2r) < 0) t.clientEof = true
            if (t.answerOnly) t.c2r.clear()
            if (!t.remoteEof && t.r2c.hasRemaining() && t.remote.read(t.r2c) < 0) t.remoteEof = true
            flush(t.c2r, t.remote)
            flush(t.r2c, t.client)
            // Everything an end sent has been passed on: it is told that nothing more comes.
            if (t.clientEof && t.c2r.position() == 0 && !t.remoteOutShut) {
                t.remoteOutShut = true
                // Its request is long through: some servers take this for the page having gone.
                if (!t.answerOnly) t.remote.shutdownOutput()
            }
            if (t.remoteEof && t.r2c.position() == 0 && !t.clientOutShut) {
                t.clientOutShut = true
                t.client.shutdownOutput()
            }
            if (t.remoteOutShut && t.clientOutShut) {
                finish(t)
                return
            }
            if (t.remoteOutShut || t.clientOutShut) halfClosed += t
            t.clientKey?.interestOps(
                (if (!t.clientEof && t.c2r.hasRemaining()) SelectionKey.OP_READ else 0) or
                    (if (t.r2c.position() > 0) SelectionKey.OP_WRITE else 0),
            )
            t.remoteKey?.interestOps(
                (if (!t.remoteEof && t.r2c.hasRemaining()) SelectionKey.OP_READ else 0) or
                    (if (t.c2r.position() > 0) SelectionKey.OP_WRITE else 0),
            )
        } catch (e: IOException) {
            finish(t)
        } catch (e: CancelledKeyException) {
            finish(t)
        }
    }

    private fun flush(buffer: ByteBuffer, to: SocketChannel) {
        if (buffer.position() == 0) return
        buffer.flip()
        try {
            to.write(buffer)
        } finally {
            buffer.compact()
        }
    }

    private fun finish(t: Tunnel) {
        if (!t.closed.compareAndSet(false, true)) return
        active.remove(t)
        t.clientKey?.cancel()
        t.remoteKey?.cancel()
        runCatching { t.client.close() }
        runCatching { t.remote.close() }
        runCatching { t.onClose() }
    }

    /** Ends every tunnel at once (the proxy changed); the pump stays ready for new ones. */
    fun closeAll() {
        pending.clear()
        // A copy (not toList(), which can fail when the set shrinks while it reads one element).
        ArrayList(active).forEach(::finish)
        selector?.wakeup()
    }

    /** Ends every tunnel and stops the thread; the next [bridge] starts it again. */
    fun shutdown() {
        val stop: AtomicBoolean?
        val sel: Selector?
        synchronized(this) {
            stop = currentStop
            sel = selector
        }
        stop?.set(true)
        closeAll()
        sel?.wakeup()
    }

    private companion object {
        const val BUFFER = 32 * 1024
        const val LINGER_MS = 120_000L

        /** How long the thread stays with nothing open: a page's next request is seldom far. */
        const val IDLE_MS = 30_000L
    }
}
