package com.tailrace.app.engine.stream

/** The test streams under `androidTest/assets/hls`, read as classpath resources. */
object HlsFixtures {
    fun bytes(path: String): ByteArray =
        (HlsFixtures::class.java.classLoader!!.getResourceAsStream("hls/$path") ?: error("missing fixture hls/$path")).use { it.readBytes() }

    fun text(path: String): String = bytes(path).decodeToString()
}
