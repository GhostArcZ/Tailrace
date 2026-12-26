package com.tailrace.app.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tailrace.app.ui.theme.Dimens
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing

/** Modal sheet state that opens fully expanded (no half-open stop), as both sheets in the design do. */
@OptIn(ExperimentalMaterial3Api::class) // The sheet APIs are still experimental in material3 1.5.0.
@Composable
fun rememberFullSheetState(): SheetState = rememberBottomSheetState(
    initialValue = SheetValue.Hidden,
    enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
)

/**
 * A bottom sheet on phones and narrow windows; a centered dialog on expanded widths, where a
 * full-width sheet would stretch the form across the whole screen. [content] scrolls itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveSheet(
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (currentWindowLayout().expanded) {
        Dialog(
            onDismissRequest = onDismissRequest,
            // Edge to edge, like the app: the keyboard then reaches Compose as an inset, so the
            // dialog can shrink above it and a focused field can scroll into view.
            // The screen behind is blurred where the device allows it (Android 12+ with blurs on),
            // dimmed as before where it doesn't.
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, blurBehindRadius = Dimens.DialogBlur),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // The whole window is the dialog now, so outside taps land here.
                    .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } }
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(Spacing.xxl),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .widthIn(max = Dimens.SheetDialogMaxWidth)
                        .fillMaxWidth()
                        // Taps inside the dialog must not count as outside taps.
                        .pointerInput(Unit) { detectTapGestures {} },
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(modifier = Modifier.padding(top = Spacing.xxl), content = content)
                }
            }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = rememberFullSheetState(),
            shape = ShapeTokens.Sheet,
            containerColor = MaterialTheme.colorScheme.surface,
            content = content,
        )
    }
}
