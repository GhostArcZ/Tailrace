package com.tailrace.app.ui.theme

import androidx.compose.ui.unit.dp

/** Spacing scale: 4 / 8 / 12 / 16 / 20 / 24. */
object Spacing {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
}

/** Component sizes. Screens use these instead of literal dp values. */
object Dimens {
    val GroupGap = 2.dp
    val ScreenGutter = 16.dp
    val MaxContentWidth = 640.dp

    val CategoryTile = 48.dp
    val CategoryTileLarge = 56.dp
    val CategoryTileSmall = 44.dp
    val HeroShape = 112.dp
    val HeroIcon = 40.dp
    val IconSmall = 18.dp
    val IconMedium = 20.dp
    val Icon = 24.dp
    val IconLarge = 28.dp

    val ActionButton = 48.dp
    val MainButton = 56.dp
    val BigButton = 64.dp
    val TonalButton = 48.dp
    val Chip = 36.dp
    val ChipSmall = 32.dp
    val ChoiceButton = 40.dp

    val GraphLine = 2.dp
    val SpeedGraph = 64.dp
    /** The graph along the bottom of the speed card. */
    val HeroGraph = 44.dp
    /** The width of a video's picture beside its name. */
    val VideoPicture = 112.dp

    /** One quality of a video to pick, at least. */
    val QualityTile = 64.dp
    val PlayMark = 20.dp
    val PlayMarkIcon = 14.dp

    val ThinProgress = 4.dp
    val HeroProgress = 8.dp
    val ProgressGap = 4.dp
    val SegmentBar = 14.dp
    val SegmentGap = 3.dp
    val StorageBar = 12.dp
    val StorageGap = 3.dp
    val LegendDot = 8.dp
    val Badge = 28.dp
    val BadgeIcon = 16.dp
    val FieldHeight = 56.dp
    val ReadOnlyFieldHeight = 44.dp
    val FocusBorder = 2.dp

    val NavBarHeight = 64.dp
    val NavItemHeight = 48.dp
    val NavItemWidth = 52.dp
    val NavBottomMargin = 28.dp
    val NavFabGap = 10.dp
    val Fab = 64.dp

    /** The ring around the round button's icon, and the number on its corner. */
    val FabRing = 48.dp
    val FabBadge = 24.dp
    val NavScrimHeight = 140.dp

    /** A message lies over any page: its shadow keeps it apart from one of its own colour. */
    val MessageShadow = 3.dp

    /** Space reserved below scrolling content so the floating nav never covers the last item. */
    val NavContentPadding = 120.dp

    /** Width cap for a bottom sheet shown as a centered dialog on wide windows. */
    val SheetDialogMaxWidth = 560.dp

    /** How much the screen behind a dialog-sized sheet is blurred. */
    val DialogBlur = 24.dp

    /** Smallest touch target (Material and Android accessibility guidance). */
    val MinTouchTarget = 48.dp

    /** The bar that replaces the title while several downloads are selected. */
    val SelectionBar = 64.dp

    /** M3 collapsed navigation rail width; the rail centers its items in it. */
    val RailWidth = 96.dp

    /** Back gesture: the gap the shrinking screen keeps to the window edge (as Android does). */
    val BackCardMargin = 8.dp

    /** Back gesture: how far to the side the screen underneath waits (as Android does). */
    val BackUnderOffset = 96.dp

    /** Back gesture: corner radius of the shrinking screen where the display's isn't known. */
    val BackCardCorner = 16.dp
}
