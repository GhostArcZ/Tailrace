package com.tailrace.app.ui.components

import android.content.ClipData
import android.os.Build
import com.tailrace.app.util.ClipboardLinks
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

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
