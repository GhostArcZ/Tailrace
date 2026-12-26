package com.tailrace.app.ui.components

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Point
import android.media.ExifInterface
import android.media.ThumbnailUtils
import androidx.core.net.toUri
import android.os.Build
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.tailrace.app.domain.model.Download
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.theme.Dimens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/** A finished file to show a picture of. [bytes] tells a file from another saved later under the same name. */
data class ThumbnailOf(val location: String, val category: FileCategory, val bytes: Long)

/** Makes the small pictures of finished photos and videos. */
interface Thumbnails {
    /** The picture if it is already at hand. */
    fun ready(file: ThumbnailOf): ImageBitmap?

    /** The picture, [px] pixels each way; null when there is none to be had (a damaged file, a format the phone doesn't know). */
    suspend fun load(context: Context, file: ThumbnailOf, px: Int): ImageBitmap?
}

val LocalThumbnails = staticCompositionLocalOf<Thumbnails> { SystemThumbnails }

/**
 * Asks Android for them. For what is in the phone's own storage, that makes the picture outside
 * this app, where a file made to harm whatever opens it can't reach the app, and keeps it for next
 * time. A few stay in memory for scrolling back and forth, two are made at once.
 */
private object SystemThumbnails : Thumbnails {
    private const val KEEP_BYTES = 8 * 1024 * 1024
    private const val REMEMBER_FAILED = 200
    private val made = object : LruCache<ThumbnailOf, ImageBitmap>(KEEP_BYTES) {
        override fun sizeOf(key: ThumbnailOf, value: ImageBitmap) = value.width * value.height * 4
    }

    /** Asked for once and not to be had: not tried again each time its row scrolls by. */
    private val failed = LruCache<ThumbnailOf, Boolean>(REMEMBER_FAILED)
    private val dispatcher = Dispatchers.IO.limitedParallelism(2)

    override fun ready(file: ThumbnailOf): ImageBitmap? = made.get(file)

    override suspend fun load(context: Context, file: ThumbnailOf, px: Int): ImageBitmap? {
        made.get(file)?.let { return it }
        if (failed.get(file) != null) return null
        return withContext(dispatcher) {
            val picture = try {
                suspendCancellableCoroutine<ImageBitmap?> { waiting ->
                    // Its row scrolled away: the work for it stops too.
                    val signal = CancellationSignal()
                    waiting.invokeOnCancellation { signal.cancel() }
                    waiting.resume(make(context.contentResolver, file, px, signal)?.let { ThumbnailUtils.extractThumbnail(it, px, px) }?.asImageBitmap())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // No picture, or it was stopped, which Android tells in its own way.
                ensureActive()
                null
            }
            if (picture != null) made.put(file, picture) else failed.put(file, true)
            picture
        }
    }

    private fun make(resolver: ContentResolver, file: ThumbnailOf, px: Int, signal: CancellationSignal): Bitmap? {
        val location = file.location
        val video = file.category == FileCategory.VIDEO
        if (location.startsWith("content:")) {
            val uri = location.toUri()
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.loadThumbnail(uri, Size(px, px), signal)
            } else {
                DocumentsContract.getDocumentThumbnail(resolver, uri, Point(px, px), signal)
            }
        }
        val path = File(if (location.startsWith("file:")) location.toUri().path.orEmpty() else location)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return fromFile(path, video, px, signal)
        @Suppress("DEPRECATION")
        return if (video) ThumbnailUtils.createVideoThumbnail(path.path, MediaStore.Video.Thumbnails.MINI_KIND) else smallImage(path, px)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun fromFile(file: File, video: Boolean, px: Int, signal: CancellationSignal): Bitmap =
        if (video) ThumbnailUtils.createVideoThumbnail(file, Size(px, px), signal) else ThumbnailUtils.createImageThumbnail(file, Size(px, px), signal)

    /** Android 8 and 9: the photo read at a fraction of its size, turned the way it was taken. */
    private fun smallImage(file: File, px: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val short = minOf(options.outWidth, options.outHeight)
        if (short <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = (short / px).coerceAtLeast(1)
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        val turn = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(turn) }, true)
    }
}

/** The file [this] left behind, when it is a photo or a video that is all there. */
fun Download.thumbnail(): ThumbnailOf? = if (status.isFinished || isFinishedTorrent) thumbnailOf(fileLocation, category, totalBytes ?: downloadedBytes) else null

fun thumbnailOf(location: String?, category: FileCategory, bytes: Long): ThumbnailOf? =
    location?.takeIf { category == FileCategory.VIDEO || category == FileCategory.IMAGE }?.let { ThumbnailOf(it, category, bytes) }

/** The file's own picture for a photo or a video, its category's tile for anything else and until there is one. */
@Composable
fun FileTile(
    category: FileCategory,
    thumbnail: ThumbnailOf?,
    modifier: Modifier = Modifier,
    size: Dp = Dimens.CategoryTile,
    iconSize: Dp = Dimens.Icon,
    @DrawableRes badge: Int? = null,
) {
    val source = LocalThumbnails.current
    val context = LocalContext.current
    // One size for every screen, so a picture made for one serves the others.
    val px = with(LocalDensity.current) { Dimens.CategoryTileLarge.roundToPx() }
    // Started over for another file: Details beside the list goes from one download to the next.
    val picture = if (thumbnail == null) {
        null
    } else {
        key(source, thumbnail, px) {
            produceState(source.ready(thumbnail)) { if (value == null) value = source.load(context, thumbnail, px) }.value
        }
    }
    CategoryTile(category, modifier, size, iconSize, badge = badge, picture = picture)
}
