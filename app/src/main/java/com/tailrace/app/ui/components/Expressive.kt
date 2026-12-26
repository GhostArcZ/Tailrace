package com.tailrace.app.ui.components

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LoadingIndicatorDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape

/*
 * The parts of Material 3 Expressive that are still experimental in material3 1.5.0 (the rest of
 * what the app uses is stable). Kept here, so the opt-in is in one place and a later release that
 * changes them changes this file only.
 */

/** The Expressive loading indicator: shapes morphing into one another while something loads. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppLoadingIndicator(modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    LoadingIndicator(modifier = modifier, color = color.takeOrElse { LoadingIndicatorDefaults.indicatorColor })
}

/** The loading indicator filling in as [progress] (0..1) grows: a pull to reload. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppLoadingIndicator(progress: () -> Float, modifier: Modifier = Modifier) {
    LoadingIndicator(progress = progress, modifier = modifier)
}

/** The nine-sided cookie of Material's shape library, behind the illustrations' icons. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
val CookieShape: Shape
    @Composable get() = MaterialShapes.Cookie9Sided.toShape()

/** More of the shape library, for badges and the icons of tiles (each tile its own shape). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object ExpressiveShapes {
    val Sunny: Shape @Composable get() = MaterialShapes.Sunny.toShape()
    val Pill: Shape @Composable get() = MaterialShapes.Pill.toShape()
    val Cookie4: Shape @Composable get() = MaterialShapes.Cookie4Sided.toShape()
    val Cookie6: Shape @Composable get() = MaterialShapes.Cookie6Sided.toShape()
    val Clover4: Shape @Composable get() = MaterialShapes.Clover4Leaf.toShape()
    val Cookie9: Shape @Composable get() = MaterialShapes.Cookie9Sided.toShape()
}

@Composable
private inline fun Color.takeOrElse(block: @Composable () -> Color): Color = if (this != Color.Unspecified) this else block()
