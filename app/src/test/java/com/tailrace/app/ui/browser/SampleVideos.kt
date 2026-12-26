package com.tailrace.app.ui.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.engine.stream.StreamContainer
import com.tailrace.app.engine.stream.StreamInfo
import com.tailrace.app.engine.stream.StreamQuality

/** A page with a few videos, for the screen tests. */
internal object SampleVideos {
    private fun source(name: String, stream: Boolean = false) = VideoSource("https://cdn.example.com/$name", "https://example.com/watch", stream)

    val videos = listOf(
        PageVideo(listOf(source("ridge.m3u8", stream = true)), "Walking the ridge at sunrise", "a", 754.0),
        PageVideo(listOf(source("valley.mp4")), "Evening light over the valley", "b", 500.0),
        PageVideo(listOf(source("lake.mp4")), null, null, 1263.0),
    )

    private val ridge = StreamInfo(
        manifestUrl = "https://cdn.example.com/ridge.m3u8",
        qualities = listOf(2160, 1080, 720).map { StreamQuality("${it}p", "https://cdn.example.com/$it.m3u8", null, it * it * 3L, it * 16 / 9, it) },
        durationSec = 754.0, container = StreamContainer.FRAGMENTED_MP4, audioOnly = false, fileName = "ridge.mp4",
    )

    val details = mapOf(
        videos[0].id to VideoDetails(quality = "2160p", durationSec = 754.0, sizeBytes = 1_300_000_000, approximate = true, stream = ridge),
        videos[1].id to VideoDetails(quality = "1080p", sizeBytes = 300_000_000, file = ProbeResult("", "valley.mp4", FileCategory.VIDEO, "video/mp4", 300_000_000, true, null, null)),
        videos[2].id to VideoDetails(sizeBytes = 758_000_000),
    )

    /** Hills under a sky, another colour for each [name]. */
    fun picture(name: String): ImageBitmap {
        val image = ImageBitmap(320, 180)
        val canvas = Canvas(image)
        val sky = if (name == "a") Color(0xFF8CC4E8) else Color(0xFFF2B27A)
        canvas.drawRect(0f, 0f, 320f, 180f, Paint().apply { color = sky })
        canvas.drawCircle(Offset(240f, 50f), 22f, Paint().apply { color = Color(0xFFFFF3D6) })
        val hills = Path().apply { moveTo(0f, 180f); lineTo(0f, 120f); lineTo(90f, 50f); lineTo(170f, 130f); lineTo(230f, 80f); lineTo(320f, 150f); lineTo(320f, 180f); close() }
        canvas.drawPath(hills, Paint().apply { color = Color(0xFF3F5B7A) })
        return image
    }
}
