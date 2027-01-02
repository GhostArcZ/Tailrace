package com.tailrace.app.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tailrace.app.engine.android.AndroidRemuxer
import com.tailrace.app.engine.stream.GrowingFile
import com.tailrace.app.engine.stream.PacketNumbers
import com.tailrace.app.engine.stream.PartContent
import com.tailrace.app.engine.stream.PictureEnds
import com.tailrace.app.engine.stream.TransportHead
import com.tailrace.app.engine.stream.TransportTail
import com.tailrace.app.engine.stream.mux
import com.tailrace.app.engine.stream.muxFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Proves on a real device that joined HLS pieces become one playable MP4. */
@RunWith(AndroidJUnit4::class)
class RemuxerTest {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun join(name: String, vararg assetPaths: String): File {
        val file = File(dir, name).also { it.delete() }
        file.outputStream().use { out -> assetPaths.forEach { p -> assets.open("hls/$p").use { it.copyTo(out) } } }
        return file
    }

    private fun tracks(file: File): List<String> {
        val e = MediaExtractor()
        try {
            e.setDataSource(file.path)
            return (0 until e.trackCount).map { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
        } finally {
            e.release()
        }
    }

    private fun durationMs(file: File): Long {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            return r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        } finally {
            r.release()
        }
    }

    /** The audio as an MP4 player reads it: bare AAC frames, one per sample, about a frame length apart. */
    private fun assertBareAacFrames(out: File, seconds: Double = 6.0) {
        val e = MediaExtractor()
        try {
            e.setDataSource(out.path)
            val track = (0 until e.trackCount).first { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            val rate = e.getTrackFormat(track).getInteger(MediaFormat.KEY_SAMPLE_RATE)
            e.selectTrack(track)
            val buffer = java.nio.ByteBuffer.allocate(1 shl 16)
            var count = 0
            var first = -1L
            var last = -1L
            while (true) {
                val size = e.readSampleData(buffer, 0)
                if (size < 0) break
                // An ADTS header (0xFFF) at the start would mean frames still in their transport wrapper.
                val b0 = buffer.get(0).toInt() and 0xFF
                val b1 = buffer.get(1).toInt() and 0xF6
                assertTrue("sample $count starts with an ADTS header", !(b0 == 0xFF && b1 == 0xF0))
                assertTrue("sample $count is $size bytes", size < 3000)
                if (first < 0) first = e.sampleTime
                last = e.sampleTime
                count++
                e.advance()
            }
            // About six seconds of 1024-sample frames, one frame per sample.
            val expected = seconds * rate / 1024
            assertEquals("audio samples", expected, count.toDouble(), expected * 0.1)
            val frameUs = 1024_000_000.0 / rate
            assertEquals("spacing", frameUs, (last - first) / (count - 1).toDouble(), frameUs * 0.05)
        } finally {
            e.release()
        }
    }

    private fun assertPlayable(out: File, seconds: Double = 6.0) {
        assertTrue(out.length() > 10_000)
        val kinds = tracks(out)
        assertTrue("video in $kinds", kinds.any { it.startsWith("video/") })
        assertTrue("audio in $kinds", kinds.any { it.startsWith("audio/") })
        // Six seconds of source, give or take a frame or an audio packet.
        assertEquals(seconds * 1000, durationMs(out).toDouble(), 600.0 * seconds / 6)
    }

    @Test
    fun transportStreamSegmentsBecomeOneMp4() {
        val ts = join("t.ts", "ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts")
        val out = File(dir, "t.mp4")
        AndroidRemuxer().muxFiles(listOf(ts), out)
        assertPlayable(out)
        assertBareAacFrames(out)
    }

    /** Android 8 can't say how big a sample is: a refused read is tried again with more room. */
    @Test
    fun aSampleBiggerThanTheBufferIsStillCopiedWithoutKnowingItsSize() {
        val ts = join("big8.ts", "ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts")
        val out = File(dir, "big8.mp4")
        AndroidRemuxer(sampleBufferBytes = 256, knowsSampleSize = false).muxFiles(listOf(ts), out)
        assertPlayable(out)
        assertBareAacFrames(out)

        val f = join("big8-f.mp4", "fmp4/init.mp4", "fmp4/seg0.m4s", "fmp4/seg1.m4s", "fmp4/seg2.m4s")
        val outF = File(dir, "big8-f-out.mp4")
        AndroidRemuxer(sampleBufferBytes = 256, knowsSampleSize = false).muxFiles(listOf(f), outF)
        assertPlayable(outF)
        assertBareAacFrames(outF)
    }

    @Test
    fun aSampleBiggerThanTheBufferIsStillCopied() {
        // A buffer far smaller than any picture: what a 4K key frame is to the usual megabyte.
        val ts = join("big.ts", "ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts")
        val out = File(dir, "big.mp4")
        AndroidRemuxer(sampleBufferBytes = 256).muxFiles(listOf(ts), out)
        assertPlayable(out)
        assertBareAacFrames(out)

        val f = join("big-f.mp4", "fmp4/init.mp4", "fmp4/seg0.m4s", "fmp4/seg1.m4s", "fmp4/seg2.m4s")
        val outF = File(dir, "big-f-out.mp4")
        AndroidRemuxer(sampleBufferBytes = 256).muxFiles(listOf(f), outF)
        assertPlayable(outF)
        assertBareAacFrames(outF)
    }

    @Test
    fun fragmentedMp4SegmentsBecomeOneMp4() {
        val f = join("f.mp4", "fmp4/init.mp4", "fmp4/seg0.m4s", "fmp4/seg1.m4s", "fmp4/seg2.m4s")
        val out = File(dir, "f-out.mp4")
        AndroidRemuxer().muxFiles(listOf(f), out)
        assertPlayable(out)
        assertBareAacFrames(out)
    }

    @Test
    fun separateVideoAndAudioAreCombined() {
        val v = join("v.ts", "split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")
        val a = join("a.ts", "split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")
        val out = File(dir, "va.mp4")
        AndroidRemuxer().muxFiles(listOf(v, a), out)
        assertPlayable(out)
        assertBareAacFrames(out)
    }

    @Test
    fun aSeparateTrackTheMp4CantHoldGivesWayToTheVideosOwnSound() {
        // The video's file has AAC; the separate track is AC-3, which MP4 files written here can't hold.
        val video = join("own.ts", "ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts")
        val ac3 = join("ac3.ts", "ac3/audio.ts")
        assumeTrue("the extractor reads AC-3 here", tracks(ac3).any { it == "audio/ac3" })
        val out = File(dir, "fallback.mp4")

        AndroidRemuxer().muxFiles(listOf(video, ac3), out)

        assertPlayable(out)
        assertTrue(tracks(out).contains("audio/mp4a-latm"))
    }

    @Test
    fun vp9AndOpusBecomeOneWebm() {
        val v = join("w.webm", "webm/video.webm")
        val a = join("wa.webm", "webm/audio.webm")
        val out = File(dir, "out.webm")
        AndroidRemuxer().muxFiles(listOf(v, a), out)
        // Matroska's magic bytes, and both tracks in it.
        assertTrue(out.readBytes().take(4) == listOf(0x1A, 0x45, 0xDF, 0xA3).map { it.toByte() })
        assertEquals(setOf("video/x-vnd.on2.vp9", "audio/opus"), tracks(out).toSet())
        assertTrue(durationMs(out) in 2_500..3_500)
    }

    @Test
    fun dashVideoAndAudioFilesAreCombined() {
        val v = join("dv.mp4", "dash/tpl/init-stream0.m4s", "dash/tpl/chunk-stream0-00001.m4s", "dash/tpl/chunk-stream0-00002.m4s", "dash/tpl/chunk-stream0-00003.m4s")
        val a = join(
            "da.mp4", "dash/tpl/init-stream1.m4s", "dash/tpl/chunk-stream1-00001.m4s", "dash/tpl/chunk-stream1-00002.m4s",
            "dash/tpl/chunk-stream1-00003.m4s", "dash/tpl/chunk-stream1-00004.m4s",
        )
        val out = File(dir, "dash.mp4")
        AndroidRemuxer().muxFiles(listOf(v, a), out)
        assertPlayable(out)
        assertBareAacFrames(out)
    }

    @Test
    fun aSeparateAudioTrackWinsOverSoundTheVideoCarries() {
        // The video's own sound is six seconds; the chosen audio track is twelve, so they can be told apart.
        val video = join("mv.ts", "ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts")
        val a1 = join("ma1", "split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")
        val a2 = join("ma2", "split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")
        val out = File(dir, "muxed-plus-audio.mp4")
        AndroidRemuxer().mux(listOf(listOf(video), listOf(a1, a2)), out)
        val kinds = tracks(out)
        assertEquals("one video and one audio track in $kinds", 2, kinds.size)
        assertBareAacFrames(out, seconds = 12.0)
    }

    private val first = arrayOf("ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts")
    private val shifted = arrayOf("disc/seg0.ts", "disc/seg1.ts", "disc/seg2.ts")

    @Test
    fun aStreamWhoseClockJumpsForwardIsPutEndToEnd() {
        val a = join("ja", *first)
        val b = join("jb", *shifted)
        val out = File(dir, "jump-forward.mp4")
        AndroidRemuxer().mux(listOf(listOf(a, b)), out)
        // Twelve seconds, not a hundred and six with a frozen picture in between.
        assertPlayable(out, seconds = 12.0)
        assertBareAacFrames(out, seconds = 12.0)
    }

    @Test
    fun aStreamWhoseClockJumpsBackwardIsPutEndToEnd() {
        val a = join("ja2", *shifted)
        val b = join("jb2", *first)
        val out = File(dir, "jump-back.mp4")
        AndroidRemuxer().mux(listOf(listOf(a, b)), out)
        assertPlayable(out, seconds = 12.0)
        assertBareAacFrames(out, seconds = 12.0)
    }

    @Test
    fun separateTracksEachWithADiscontinuityStayInStep() {
        val v1 = join("sv1", "split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")
        val v2 = join("sv2", "split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")
        val a1 = join("sa1", "split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")
        val a2 = join("sa2", "split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")
        val out = File(dir, "tracks-disc.mp4")
        AndroidRemuxer().mux(listOf(listOf(v1, v2), listOf(a1, a2)), out)
        assertPlayable(out, seconds = 12.0)
    }

    @Test
    fun aLaterFileWithoutTheFirstOnesTracksFailsInsteadOfDroppingThem() {
        val both = join("ob", *first)
        val videoOnly = join("ov", "split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")
        val out = File(dir, "mismatch.mp4")
        try {
            AndroidRemuxer().mux(listOf(listOf(both, videoOnly)), out)
            org.junit.Assert.fail("the second file has no audio")
        } catch (e: java.io.IOException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("audio"))
        }
    }

    /** The sound breaks off on its own reading thread, with the picture's still busy: a failure, not a wait for good. */
    @Test(timeout = 60_000)
    fun aFailureInOneOfTwoInputsReachesTheCaller() {
        val v = join("v2.ts", "split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")
        val a = join("a2.ts", "split/audio_seg0.ts")
        val out = File(dir, "broken.mp4")
        try {
            AndroidRemuxer().mux(listOf(listOf(v), listOf(a, v)), out)
            org.junit.Assert.fail("the sound's second file has no sound")
        } catch (e: java.io.IOException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("audio"))
        }
        assertTrue("nothing goes on reading", Thread.getAllStackTraces().keys.none { it.name == "Tailrace-demux" })
    }

    /**
     * Pieces whose sound overlaps by half a second at the join, as in a badly stitched ad break:
     * the MP4 writer refuses sound that goes back in time, so the overlap is left out instead of
     * the whole video failing (it used to be saved as .ts).
     */
    @Test
    fun soundThatOverlapsAtAJoinIsTrimmed() {
        val ts = join("overlap.ts", "overlap/seg0.ts", "overlap/seg1.ts")
        val out = File(dir, "overlap.mp4")
        AndroidRemuxer().muxFiles(listOf(ts), out)
        assertPlayable(out, seconds = 4.0)
        val e = MediaExtractor()
        try {
            e.setDataSource(out.path)
            val track = (0 until e.trackCount).first { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            e.selectTrack(track)
            var last = -1L
            var count = 0
            while (e.sampleTrackIndex >= 0) {
                assertTrue("audio sample $count at ${e.sampleTime} after $last", e.sampleTime > last)
                last = e.sampleTime
                count++
                e.advance()
            }
            // About 3.5 s of 1024-sample frames at 44.1 kHz: the half second of overlap is gone.
            assertEquals(3.5 * 44100 / 1024, count.toDouble(), 8.0)
        } finally {
            e.release()
        }
    }

    /**
     * Pieces whose clocks each start over with no discontinuity tag (a server that cuts every piece
     * on its own): written as they came, the pictures of a piece land on those of the one before
     * and the video plays at a fraction of its frame rate.
     */
    @Test
    fun piecesWhoseClocksEachStartOverKeepTheirFrameRate() {
        val ts = join("reset.ts", "reset/seg0.ts", "reset/seg1.ts", "reset/seg2.ts")
        val out = File(dir, "reset.mp4")
        AndroidRemuxer().muxFiles(listOf(ts), out)
        // The platform's transport stream reader drops the unfinished last packet before a restart
        // of the clock: a frame and a fraction of a second of sound per piece, so no exact counts.
        assertPlayable(out, seconds = 6.0)
        fun times(kind: String): List<Long> {
            val e = MediaExtractor()
            try {
                e.setDataSource(out.path)
                val track = (0 until e.trackCount).first { e.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(kind) }
                e.selectTrack(track)
                val result = ArrayList<Long>()
                while (e.sampleTrackIndex >= 0) {
                    result += e.sampleTime
                    e.advance()
                }
                return result
            } finally {
                e.release()
            }
        }
        val video = times("video/")
        assertEquals("frames", 180.0, video.size.toDouble(), 5.0)
        // Every picture has a time of its own, about a frame (33 ms) from the next, from start to end.
        val gaps = video.sorted().zipWithNext { a, b -> b - a }
        assertTrue("largest gap ${gaps.max()} us", gaps.max() < 80_000)
        assertTrue("smallest gap ${gaps.min()} us", gaps.min() > 25_000)
        val audio = times("audio/")
        assertTrue("audio goes forward", audio.zipWithNext().all { (a, b) -> b > a })
        assertTrue("audio covers the video: ${audio.last()} us", audio.last() > 5_500_000)
    }

    /** Every sample of [file]: its track's type, time, size and flags. */
    private fun samples(file: File): List<String> {
        val e = MediaExtractor()
        try {
            e.setDataSource(file.path)
            val mimes = (0 until e.trackCount).map { e.selectTrack(it); e.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            val buffer = java.nio.ByteBuffer.allocate(1 shl 20)
            val result = ArrayList<String>()
            while (true) {
                val size = e.readSampleData(buffer, 0)
                if (size < 0) return result
                val hash = java.util.zip.CRC32().apply { update(buffer.array(), 0, size) }.value
                result += "${mimes[e.sampleTrackIndex]} ${e.sampleTime} $size ${e.sampleFlags} $hash"
                e.advance()
            }
        } finally {
            e.release()
        }
    }

    /**
     * Combines [inputs] while they are written, a piece every few milliseconds, and expects the very
     * samples that combining the finished files gives.
     */
    private fun assertGrowingIsTheSame(name: String, inputs: List<List<File>>) {
        val whole = File(dir, "$name-whole")
        AndroidRemuxer().mux(inputs, whole)
        val copies = inputs.map { files -> files.map { File(dir, "$name-${it.name}.growing").also(File::delete) } }
        val growing = copies.map { files -> files.map { GrowingFile(it) } }
        val writer = kotlin.concurrent.thread {
            for ((source, i) in inputs.flatMapIndexed { k, files -> files.mapIndexed { r, f -> f to (k to r) } }.sortedBy { it.second.second }) {
                val (k, r) = i
                val bytes = source.readBytes()
                copies[k][r].outputStream().use { out ->
                    val step = (bytes.size / 20).coerceAtLeast(1)
                    for (from in bytes.indices step step) {
                        val n = minOf(step, bytes.size - from)
                        out.write(bytes, from, n)
                        growing[k][r].grew((from + n).toLong(), complete = false)
                        Thread.sleep(5)
                    }
                }
                growing[k][r].grew(bytes.size.toLong(), complete = true)
            }
        }
        val live = File(dir, "$name-live")
        java.io.RandomAccessFile(live, "rw").use { out ->
            out.setLength(0)
            assertTrue(AndroidRemuxer().muxGrowing(growing, out.fd))
        }
        writer.join()
        assertTrue("$name was read to its end", growing.all { files -> files.all { it.isReadThrough && !it.isStopped } })
        val expected = samples(whole)
        assertTrue("$name has samples", expected.size > 50)
        assertEquals(name, expected, samples(live))
    }

    @Test
    fun aTransportStreamCombinedWhileItGrowsIsTheSame() =
        assertGrowingIsTheSame("g-ts", listOf(listOf(join("g1.ts", "ts/seg0.ts", "ts/seg1.ts", "ts/seg2.ts"))))

    @Test
    fun aFragmentedMp4CombinedWhileItGrowsIsTheSame() =
        assertGrowingIsTheSame("g-f", listOf(listOf(join("g2.mp4", "fmp4/init.mp4", "fmp4/seg0.m4s", "fmp4/seg1.m4s", "fmp4/seg2.m4s"))))

    @Test
    fun separateTracksCombinedWhileTheyGrowAreTheSame() = assertGrowingIsTheSame(
        "g-va",
        listOf(
            listOf(join("g3v.ts", "split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")),
            listOf(join("g3a.ts", "split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")),
        ),
    )

    @Test
    fun runsOfAnotherTimelineCombinedWhileTheyGrowAreTheSame() =
        assertGrowingIsTheSame("g-disc", listOf(listOf(join("g4a.ts", *first), join("g4b.ts", *shifted))))

    @Test
    fun piecesWhoseClocksStartOverCombinedWhileTheyGrowAreTheSame() =
        assertGrowingIsTheSame("g-reset", listOf(listOf(join("g5.ts", "reset/seg0.ts", "reset/seg1.ts", "reset/seg2.ts"))))

    @Test
    fun aDashFileCombinedWhileItGrowsIsTheSame() = assertGrowingIsTheSame(
        "g-dash",
        listOf(listOf(join("g6v.mp4", "dash/single/manifest-stream0.mp4")), listOf(join("g6a.mp4", "dash/single/manifest-stream1.mp4"))),
    )

    @Test
    fun aWebmCombinedWhileItGrowsIsTheSame() =
        assertGrowingIsTheSame("g-webm", listOf(listOf(join("g7v.webm", "webm/video.webm")), listOf(join("g7a.webm", "webm/audio.webm"))))

    /** A pause closes the files: whoever waits for more is let go at once. */
    @Test
    fun combiningAGrowingFileCanBeStopped() {
        val source = join("g8.ts", "ts/seg0.ts", "ts/seg1.ts").readBytes()
        val file = File(dir, "g8.growing").also { it.writeBytes(source) }
        val growing = GrowingFile(file)
        growing.grew(source.size.toLong(), complete = false)
        var result: Result<Boolean>? = null
        val muxing = kotlin.concurrent.thread {
            java.io.RandomAccessFile(File(dir, "g8-live"), "rw").use { out ->
                result = runCatching { AndroidRemuxer().muxGrowing(listOf(listOf(growing)), out.fd) }
            }
        }
        Thread.sleep(3_000)
        assertTrue("it waits for more", muxing.isAlive)
        growing.close()
        muxing.join(10_000)
        assertTrue("stopped", !muxing.isAlive)
        assertTrue("and says so: $result", result!!.isFailure || growing.isStopped)
    }

    /** [join] as a download does it: with its packets numbered on, and the end of the last picture and sound. */
    private fun joinEnded(name: String, vararg assetPaths: String): File = joinEnded(name, assetPaths.map { p -> assets.open("hls/$p").use { it.readBytes() } })

    private fun joinEnded(name: String, parts: List<ByteArray>): File {
        val numbers = PacketNumbers()
        val pictures = PictureEnds()
        val bytes = (listOfNotNull(TransportHead.of(parts.first())) + parts).map { part ->
            part.copyOf().also {
                numbers.carryOn(it, it.size)
                pictures.trim(it, it.size) { false }
            }
        }.reduce(ByteArray::plus)
        return File(dir, name).also { it.writeBytes(bytes + TransportTail.of(bytes, bytes)!!) }
    }

    private fun checksum(bytes: ByteArray) = bytes.size to java.util.zip.CRC32().apply { update(bytes) }.value

    /** Every AAC frame in [parts], read without the platform: the first stream that carries sound, unwrapped. */
    private fun soundOf(parts: List<ByteArray>): List<Pair<Int, Long>> {
        val sound = java.io.ByteArrayOutputStream()
        var pid = -1
        for (b in parts) {
            for (at in 0..b.size - 188 step 188) {
                fun u(i: Int) = b[at + i].toInt() and 0xff
                val id = (u(1) and 0x1f shl 8) or u(2)
                if (u(3) and 0x10 == 0) continue
                var from = 4 + if (u(3) and 0x20 != 0) 1 + u(4) else 0
                if (u(1) and 0x40 != 0 && from + 9 <= 188 && u(from) == 0 && u(from + 1) == 0 && u(from + 2) == 1) {
                    if (pid < 0 && u(from + 3) and 0xe0 == 0xc0) pid = id
                    from += 9 + u(from + 8)
                }
                if (id == pid && from < 188) sound.write(b, at + from, 188 - from)
            }
        }
        val all = sound.toByteArray()
        val frames = ArrayList<Pair<Int, Long>>()
        var i = 0
        while (i + 7 <= all.size) {
            fun u(n: Int) = all[i + n].toInt() and 0xff
            assertTrue("a frame at $i", u(0) == 0xff && u(1) and 0xf6 == 0xf0)
            val size = (u(3) and 3 shl 11) or (u(4) shl 3) or (u(5) shr 5)
            frames += checksum(all.copyOfRange(i + if (u(1) and 1 == 0) 9 else 7, i + size))
            i += size
        }
        return frames
    }

    /** What an MP4 player gets of the sound. */
    private fun soundIn(file: File): List<Pair<Int, Long>> =
        samples(file).filter { it.startsWith("audio/") }.map { line -> line.split(' ').let { it[2].toInt() to it[4].toLong() } }

    private fun bytesOf(vararg assetPaths: String) = assetPaths.map { p -> assets.open("hls/$p").use { it.readBytes() } }

    /** [part] with its packets numbered from 0, as many servers make every part. */
    private fun restarted(part: ByteArray): ByteArray = part.copyOf().also { b ->
        val next = HashMap<Int, Int>()
        for (at in b.indices step 188) {
            if (b[at + 3].toInt() and 0x10 == 0) continue
            val pid = (b[at + 1].toInt() and 0x1f shl 8) or (b[at + 2].toInt() and 0xff)
            val number = next[pid] ?: 0
            next[pid] = number + 1 and 0xf
            b[at + 3] = (b[at + 3].toInt() and 0xf0 or number).toByte()
        }
    }

    /** How long after its picture the sound of [file] starts, in microseconds. */
    private fun soundAfterPicture(file: File): Long {
        fun start(kind: String) = samples(file).filter { it.startsWith(kind) }.minOf { it.split(' ')[1].toLong() }
        return start("audio/") - start("video/")
    }

    /**
     * The MP4's own tables say that all its pictures play: a player that goes by them leaves out what
     * lies behind the end of the track. The picture is the first track, and has no edits.
     */
    private fun assertAllPicturesPlay(file: File) {
        val b = file.readBytes()
        fun u(at: Int) = (0..3).fold(0L) { n, i -> n shl 8 or (b[at + i].toLong() and 0xff) }
        fun box(name: String, from: Int = 0) = (from until b.size - 4).first { at -> name.indices.all { b[at + it] == name[it].code.toByte() } } + 8
        val (movie, track) = box("moov") to box("trak")
        val perMovieSecond = u(box("mvhd", movie) + 8).toDouble()
        val perSecond = u(box("mdhd", track) + 8).toDouble()
        val end = u(box("tkhd", track) + 16) / perMovieSecond
        fun table(name: String) = box(name, track).let { at -> (0 until u(at).toInt()).flatMap { i -> List(u(at + 4 + i * 8).toInt()) { u(at + 8 + i * 8) } } }
        val shown = table("stts").runningFold(0L, Long::plus).zip(table("ctts")) { stored, later -> (stored + later) / perSecond }
        // Fifteen a second: the last one shows as long as the others, no less and no more.
        assertEquals("the track ends when the last picture is over", shown.max() + 1 / 15.0, end, 0.005)
    }

    /**
     * The pictures of [file] start [us] after its sound by its own tables, said so that every player takes it:
     * the pictures have no edits, and the sound an empty one at most. The picture is the first track.
     */
    private fun assertPicturesStart(us: Double, file: File) {
        val b = file.readBytes()
        fun u(at: Int) = (0..3).fold(0L) { n, i -> n shl 8 or (b[at + i].toLong() and 0xff) }
        fun find(name: String, from: Int, to: Int) = (from until to - 4).firstOrNull { at -> name.indices.all { b[at + it] == name[it].code.toByte() } }?.plus(8)
        val movie = find("moov", 0, b.size)!!
        val picture = find("trak", movie, b.size)!!
        val sound = find("trak", picture, b.size)!!
        assertEquals("edits of the pictures", null, find("edts", picture, sound))
        // They are stored from a key frame on, which shows first.
        val pictures = u(find("ctts", picture, sound)!! + 8) * 1e6 / u(find("mdhd", picture, sound)!! + 8)
        val pause = find("elst", sound, b.size)?.let { edit ->
            assertEquals("a pause and all of it", listOf(2L, -1, 0), listOf(u(edit), u(edit + 8).toInt().toLong(), u(edit + 20)))
            assertEquals("one clock", u(find("mdhd", sound, b.size)!! + 8), u(find("mvhd", movie, b.size)!! + 8))
            u(edit + 4) * 1e6 / u(find("mvhd", movie, b.size)!! + 8)
        } ?: 0.0
        assertEquals("how much later", us, pictures - pause, 1_000.0)
    }

    /** Nothing of what was sent may be missing from the video, whatever the server does with its numbers. */
    @Test
    fun allSoundAndPicturesOfTheSourceAreInTheVideo() {
        val parts = bytesOf(*first)
        for ((name, source) in listOf("in one go" to parts, "each from the start" to parts.map(::restarted))) {
            val out = File(dir, "all.mp4")
            AndroidRemuxer().muxFiles(listOf(joinEnded("all.ts", source)), out)
            assertEquals("$name: sound", soundOf(source), soundIn(out))
            assertEquals("$name: pictures", 90, pictures(out).size)
            assertEquals("$name: in step", SOUND_AHEAD_US, soundAfterPicture(out).toDouble(), 1_000.0)
            assertPicturesStart(-SOUND_AHEAD_US, out)
            assertAllPicturesPlay(out)
        }
    }

    /** [part] with its pictures [ticks] of 90 kHz later. */
    private fun picturesLater(part: ByteArray, ticks: Long): ByteArray = part.copyOf().also { b ->
        for (at in b.indices step 188) {
            fun u(i: Int) = b[at + i].toLong() and 0xff
            val from = 4 + if (u(3) and 0x20 != 0L) 1 + u(4).toInt() else 0
            if (u(1) and 0x40 == 0L || from + 19 > 188 || u(from + 2) != 1L || u(from + 3) and 0xf0 != 0xe0L) continue
            // When it shows, and with bit 6 when it is decoded.
            for (time in listOfNotNull(9.takeIf { u(from + 7) and 0x80 != 0L }, 14.takeIf { u(from + 7) and 0x40 != 0L })) {
                val i = from + time
                val t = ((u(i) shr 1 and 7 shl 30) or (u(i + 1) shl 22) or (u(i + 2) shr 1 shl 15) or (u(i + 3) shl 7) or (u(i + 4) shr 1)) + ticks
                b[at + i] = (u(i) and 0xf0 or (t shr 30 shl 1) or 1).toByte()
                b[at + i + 1] = (t shr 22).toByte()
                b[at + i + 2] = (t shr 15 shl 1 or 1).toByte()
                b[at + i + 3] = (t shr 7).toByte()
                b[at + i + 4] = (t shl 1 or 1).toByte()
            }
        }
    }

    @Test
    fun picturesThatStartLongAfterTheSoundKeepTheirTime() {
        for (ms in listOf(100L, 250L, 1_500L)) {
            val source = bytesOf(*first).map { picturesLater(it, ms * 90) }
            val out = File(dir, "later.mp4")
            AndroidRemuxer().muxFiles(listOf(joinEnded("later.ts", source)), out)
            assertEquals("$ms ms: sound", soundOf(source), soundIn(out))
            assertEquals("$ms ms: pictures", 90, pictures(out).size)
            assertEquals("$ms ms: in step", SOUND_AHEAD_US - ms * 1000, soundAfterPicture(out).toDouble(), 1_000.0)
            assertPicturesStart(ms * 1000 - SOUND_AHEAD_US, out)
            assertAllPicturesPlay(out)
        }
    }

    /** The sound starts 1, 127 and 477 ms after the pictures. */
    @Test
    fun soundThatStartsWithThePicturesOrAfterThemKeepsItsTime() {
        for (ms in listOf(24L, 150L, 500L)) {
            val source = bytesOf(*first).map { picturesLater(it, -ms * 90) }
            val out = File(dir, "earlier.mp4")
            AndroidRemuxer().muxFiles(listOf(joinEnded("earlier.ts", source)), out)
            assertEquals("$ms ms: sound", soundOf(source), soundIn(out))
            assertEquals("$ms ms: pictures", 90, pictures(out).size)
            assertEquals("$ms ms: in step", SOUND_AHEAD_US + ms * 1000, soundAfterPicture(out).toDouble(), 1_000.0)
            assertPicturesStart(-ms * 1000 - SOUND_AHEAD_US, out)
            assertAllPicturesPlay(out)
        }
    }

    @Test
    fun allSoundAndPicturesOfSeparateTracksAreInTheVideo() {
        val video = bytesOf("split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts").map(::restarted)
        val audio = bytesOf("split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts").map(::restarted)
        val out = File(dir, "all2.mp4")
        AndroidRemuxer().muxFiles(listOf(joinEnded("all-v.ts", video), joinEnded("all-a.ts", audio)), out)
        assertEquals("sound", soundOf(audio), soundIn(out))
        assertEquals("pictures", 90, pictures(out).size)
        assertEquals("in step", SOUND_AHEAD_US, soundAfterPicture(out).toDouble(), 1_000.0)
    }

    /** Either playlist may send both sound and picture; the sound still comes from the one and the picture from the other. */
    @Test
    fun separateTracksThatEachHoldMoreStayInStepOnBothSidesOfABreak() {
        val both = bytesOf(*first)
        val video = bytesOf("split/video_seg0.ts", "split/video_seg1.ts", "split/video_seg2.ts")
        val audio = bytesOf("split/audio_seg0.ts", "split/audio_seg1.ts", "split/audio_seg2.ts", "split/audio_seg3.ts")
        for ((name, tracks) in listOf("one each" to (video to audio), "sound with the picture" to (both to audio), "picture with the sound" to (video to both), "both" to (both to both))) {
            val all = soundOf(tracks.second)
            for (runs in 1..2) {
                val out = File(dir, "all5.mp4")
                val inputs = listOf(tracks.first, tracks.second).mapIndexed { i, parts -> (1..runs).map { joinEnded("all5-$i-$it.ts", parts) } }
                AndroidRemuxer().mux(inputs, out)
                assertEquals("$name, $runs: in step", SOUND_AHEAD_US, soundAfterPicture(out).toDouble(), 1_000.0)
                fun end(kind: String) = samples(out).filter { it.startsWith(kind) }.maxOf { it.split(' ')[1].toLong() }
                // The last frame of sound starts at 7.524 s, the last picture at 7.467 s.
                assertEquals("$name, $runs: in step at the end", 57_411.0, (end("audio/") - end("video/")).toDouble(), 1_000.0)
                assertEquals("$name, $runs: pictures", 90 * runs, pictures(out).size)
                for (gap in gaps(out, "video/")) assertEquals("$name, $runs: one picture after the other", 1e6 / 15, gap.toDouble(), 1_000.0)
                // A run's sound is 37 ms longer than its picture: what overlaps the sound before is left out.
                val sound = soundIn(out)
                val left = all.size * runs - sound.size
                assertTrue("$name, $runs: $left frames left out", left in 0..2 * (runs - 1))
                assertEquals("$name, $runs: sound", if (runs == 1) all else all + all.drop(left), sound)
            }
        }
    }

    @Test
    fun allSoundAndPicturesOfPiecesWhoseClocksStartOverAreInTheVideo() {
        val source = bytesOf("reset/seg0.ts", "reset/seg1.ts", "reset/seg2.ts")
        val out = File(dir, "all4.mp4")
        AndroidRemuxer().muxFiles(listOf(joinEnded("all-reset.ts", source)), out)
        // Each piece has 43 ms more sound than picture. Kept, it would put the sound further behind with
        // every piece: the two frames that overlap the piece before are left out, and nothing else.
        assertEquals("sound", source.flatMapIndexed { i, piece -> soundOf(listOf(piece)).drop(if (i == 0) 0 else 2) }, soundIn(out))
        assertEquals("pictures", 180, pictures(out).size)
        assertEquals("in step", SOUND_AHEAD_US, soundAfterPicture(out).toDouble(), 1_000.0)
    }

    @Test
    fun allSoundOnBothSidesOfABreakIsInTheVideo() {
        val (a, b) = bytesOf(*first).map(::restarted) to bytesOf(*shifted).map(::restarted)
        val out = File(dir, "all3.mp4")
        AndroidRemuxer().mux(listOf(listOf(joinEnded("all-1.ts", a), joinEnded("all-2.ts", b))), out)
        assertEquals("sound", soundOf(a) + soundOf(b), soundIn(out))
        assertEquals("pictures", 180, pictures(out).size)
    }

    /** How far apart the samples of a track play. */
    private fun gaps(file: File, kind: String): List<Long> =
        samples(file).filter { it.startsWith(kind) }.map { it.split(' ')[1].toLong() }.sorted().zipWithNext { a, b -> b - a }

    /** Neither may a break be heard: where the sound is the longer one, it is the picture that waits, and only for that. */
    @Test
    fun theSoundGoesOnWithoutAGapAfterABreak() {
        val runs = listOf(first, shifted, first).mapIndexed { i, parts -> joinEnded("gap-$i.ts", *parts) }
        val out = File(dir, "gap.mp4")
        AndroidRemuxer().mux(listOf(runs), out)
        assertEquals("sound", runs.flatMap { soundOf(listOf(it.readBytes())) }, soundIn(out))
        for (gap in gaps(out, "audio/")) assertEquals("sound", 1024 * 1e6 / 44_100, gap.toDouble(), 1_000.0)
        assertEquals("pictures", 270, pictures(out).size)
        val longest = gaps(out, "video/").max()
        assertTrue("a picture stands for $longest us", longest < 1e6 / 15 + 45_000)
    }

    private fun pictures(file: File) = samples(file).filter { it.startsWith("video/") }

    @Test
    fun theLastPictureOfATransportStreamIsKept() {
        val out = File(dir, "last.mp4")
        AndroidRemuxer().muxFiles(listOf(joinEnded("last.ts", *first)), out)
        assertEquals("pictures", 90, pictures(out).size)
        assertPlayable(out)
        assertBareAacFrames(out)
    }

    @Test
    fun theLastPictureBeforeEachBreakIsKept() {
        val out = File(dir, "last2.mp4")
        AndroidRemuxer().mux(listOf(listOf(joinEnded("last-a.ts", *first), joinEnded("last-b.ts", *shifted))), out)
        assertEquals("pictures", 180, pictures(out).size)
        assertPlayable(out, seconds = 12.0)
    }

    /** [part] with a byte that means nothing behind every picture whose last packet has room for one. */
    private fun emptyBehindPictures(part: ByteArray): ByteArray = part.copyOf().also { b ->
        val packets = b.indices.step(188).filter { TransportTail.pidOf(b, it) == 0x100 && b[it + 3].toInt() and 0x10 != 0 }
        packets.zipWithNext().filter { (_, next) -> b[next + 1].toInt() and 0x40 != 0 }.map { it.first }.plus(packets.last()).forEach { at ->
            val filling = b[at + 4].toInt() and 0xff
            if (b[at + 3].toInt() and 0x20 == 0 || filling < 3 || b[at + 5].toInt() != 0) return@forEach
            b[at + 4] = (filling - 1).toByte()
            b.copyInto(b, at + 4 + filling, at + 5 + filling, at + 188)
            b[at + 187] = 0
        }
    }

    /** Android's reader gives what is left of a picture's packet to the next one, and its time with it. */
    @Test
    fun picturesWithSomethingEmptyBehindThemKeepTheirTime() {
        val parts = bytesOf(*first)
        val dirty = parts.map(::emptyBehindPictures)
        assertTrue("something is empty", parts.zip(dirty).none { (a, b) -> a.contentEquals(b) })
        val (wanted, out) = File(dir, "empty0.mp4") to File(dir, "empty1.mp4")
        AndroidRemuxer().muxFiles(listOf(joinEnded("empty0.ts", parts)), wanted)
        AndroidRemuxer().muxFiles(listOf(joinEnded("empty1.ts", dirty)), out)
        assertEquals(samples(wanted), samples(out))
    }

    /** Android's reader takes a packet that isn't where it should be for the end: only whole ones are joined. */
    @Test
    fun whatFollowsADamagedPartIsKept() {
        val part = join("damaged-part.ts", "ts/seg1.ts").also { it.appendBytes(ByteArray(77) { 1 }) }
        val (start, rest) = join("damaged-start.ts", "ts/seg0.ts") to join("damaged-rest.ts", "ts/seg2.ts")
        val wanted = PartContent.packets(part).let { part.readBytes().copyOfRange(it.first.toInt(), it.last.toInt() + 1) }
        val whole = File(dir, "damaged.ts").also { it.writeBytes(start.readBytes() + wanted + rest.readBytes()) }
        whole.appendBytes(TransportTail.of(whole.readBytes(), whole.readBytes())!!)
        val out = File(dir, "damaged.mp4")
        AndroidRemuxer().muxFiles(listOf(whole), out)
        assertEquals("pictures", 90, pictures(out).size)
        assertPlayable(out)
    }

    @Test
    fun theLastPictureIsKeptWhenCombinedWhileItGrows() =
        assertGrowingIsTheSame("g-last", listOf(listOf(joinEnded("gl1.ts", *first), joinEnded("gl2.ts", *shifted))))

    private fun soundRate(file: File): Pair<Int, Int> {
        val e = MediaExtractor()
        try {
            e.setDataSource(file.path)
            val format = (0 until e.trackCount).map(e::getTrackFormat).first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            return format.getInteger(MediaFormat.KEY_SAMPLE_RATE) to format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } finally {
            e.release()
        }
    }

    /** The advert first has 48 kHz stereo, the show 44.1 kHz mono: the show must not play at the wrong pitch. */
    @Test
    fun theSoundIsDescribedAsMostOfTheStreamHasIt() {
        val out = File(dir, "sound.mp4")
        AndroidRemuxer().mux(listOf(listOf(joinEnded("ad.ts", "sound/ad.ts"), joinEnded("show.ts", "sound/show.ts"))), out)
        assertEquals(44_100 to 1, soundRate(out))
        assertPlayable(out, seconds = 8.0)
    }

    @Test
    fun soundThatChangesWhileItIsCombinedIsLeftForTheEnd() {
        val inputs = listOf("sound/ad.ts", "sound/show.ts").mapIndexed { i, path -> joinEnded("grow-sound$i.ts", path) }
        val growing = inputs.map { file -> GrowingFile(file).also { it.grew(file.length(), complete = true) } }
        java.io.RandomAccessFile(File(dir, "grow-sound.mp4"), "rw").use { out ->
            val made = runCatching { AndroidRemuxer().muxGrowing(listOf(growing), out.fd) }
            assertTrue("$made", made.getOrDefault(false).not())
        }
    }

    private companion object {
        /** In the test streams the sound starts 2,090 ticks of 90 kHz before the picture. */
        const val SOUND_AHEAD_US = -23_222.0
    }
}
