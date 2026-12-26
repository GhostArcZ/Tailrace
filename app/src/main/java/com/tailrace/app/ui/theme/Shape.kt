package com.tailrace.app.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

val TailraceShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Component shapes. Use these instead of building shapes in screens. */
object ShapeTokens {
    val Card: Shape = RoundedCornerShape(28.dp)
    val Tile: Shape = RoundedCornerShape(16.dp)
    val CategoryCard: Shape = RoundedCornerShape(24.dp)
    val Chip: Shape = RoundedCornerShape(10.dp)
    val Fab: Shape = RoundedCornerShape(20.dp)
    val Full: Shape = CircleShape
    val Inset: Shape = RoundedCornerShape(16.dp)
    val Field: Shape = RoundedCornerShape(16.dp)
    val Banner: Shape = RoundedCornerShape(16.dp)
    val Sheet: Shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    val CancelButton: Shape = RoundedCornerShape(20.dp)
    val ActionSquare: Shape = RoundedCornerShape(16.dp)

    val GroupOuter = 20.dp
    val GroupInner = 6.dp
}

/** Position of an item inside an M3 Expressive grouped list. */
enum class GroupPosition { Single, First, Middle, Last }

fun groupPosition(index: Int, count: Int): GroupPosition = when {
    count <= 1 -> GroupPosition.Single
    index == 0 -> GroupPosition.First
    index == count - 1 -> GroupPosition.Last
    else -> GroupPosition.Middle
}

private val GroupSingleShape: Shape = RoundedCornerShape(ShapeTokens.GroupOuter)
private val GroupFirstShape: Shape = RoundedCornerShape(ShapeTokens.GroupOuter, ShapeTokens.GroupOuter, ShapeTokens.GroupInner, ShapeTokens.GroupInner)
private val GroupMiddleShape: Shape = RoundedCornerShape(ShapeTokens.GroupInner)
private val GroupLastShape: Shape = RoundedCornerShape(ShapeTokens.GroupInner, ShapeTokens.GroupInner, ShapeTokens.GroupOuter, ShapeTokens.GroupOuter)

/** 20dp outer corners, 6dp inner corners. */
fun GroupPosition.shape(): Shape = when (this) {
    GroupPosition.Single -> GroupSingleShape
    GroupPosition.First -> GroupFirstShape
    GroupPosition.Middle -> GroupMiddleShape
    GroupPosition.Last -> GroupLastShape
}
