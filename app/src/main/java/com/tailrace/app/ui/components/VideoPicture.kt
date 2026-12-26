package com.tailrace.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tailrace.app.R
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors

/**
 * A page's video: the picture the page shows of it, wide as videos are, with its length in the
 * corner; the video tile's colours until there is a picture, or when there is none.
 */
@Composable
fun VideoPicture(picture: ImageBitmap?, seconds: Double?, modifier: Modifier = Modifier, width: Dp = Dimens.VideoPicture) {
    val colors = MaterialTheme.extendedColors.category(FileCategory.VIDEO)
    Box(
        modifier = modifier
            .width(width)
            .aspectRatio(VIDEO_RATIO)
            .clip(PictureShape)
            .background(colors.container),
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) {
            Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(painterResource(R.drawable.ic_videocam), contentDescription = null, tint = colors.onContainer, modifier = Modifier.size(Dimens.IconLarge))
        }
        if (seconds != null && seconds >= 1) {
            // Its own colours, as it lies on a picture, not on the app's.
            Text(
                clockText(seconds.toLong()),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Spacing.xs)
                    .background(Color.Black.copy(alpha = 0.7f), LengthShape)
                    .padding(horizontal = Spacing.xs, vertical = 1.dp),
            )
        }
    }
}

private const val VIDEO_RATIO = 16f / 9f
private val PictureShape = RoundedCornerShape(12.dp)
private val LengthShape = RoundedCornerShape(6.dp)
