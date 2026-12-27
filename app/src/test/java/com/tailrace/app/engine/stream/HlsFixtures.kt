package com.tailrace.app.engine.stream

/** The test streams under `androidTest/assets/hls`, read as classpath resources. */
object HlsFixtures {
    fun bytes(path: String): ByteArray =
        (HlsFixtures::class.java.classLoader!!.getResourceAsStream("hls/$path") ?: error("missing fixture hls/$path")).use { it.readBytes() }

    /** [joined] as it is saved: with the end of its last picture, when it is a transport stream (see [TransportTail]). */
    fun ended(joined: ByteArray): ByteArray = joined + (TransportTail.of(joined, joined.copyOfRange(joined.size - joined.size / 188 * 188, joined.size)) ?: ByteArray(0))

    fun text(path: String): String = bytes(path).decodeToString()
}
