package com.tailrace.app.ui.components

import android.content.ClipData
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.tailrace.app.util.ClipboardLinks
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import kotlinx.coroutines.launch

/** What a paste button does: hands the copied text, if there is any, to [onText]. */
@Composable
fun rememberPaste(onText: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(onText)
    return remember(context, scope) { { scope.launch { ClipboardLinks.readText(context)?.let { current(it) } } } }
}

/**
 * Puts [text] on the clipboard and says so with [confirmation], below Android 13 only: Android 13+
 * confirms copies itself, and a snackbar on top would say it twice.
 */
suspend fun Clipboard.copyText(text: String, snackbarHostState: SnackbarHostState?, confirmation: String?, label: String? = null) {
    setClipEntry(ClipEntry(ClipboardLinks.markOwn(ClipData.newPlainText(label, text))))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && snackbarHostState != null && confirmation != null) {
        snackbarHostState.showSnackbar(confirmation)
    }
}
