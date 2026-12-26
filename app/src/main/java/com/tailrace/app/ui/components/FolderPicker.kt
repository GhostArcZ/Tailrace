package com.tailrace.app.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.tailrace.app.R

/**
 * The system's folder picker. Downloads are written into the picked folder long after it was
 * picked, so access to it is kept across restarts; a folder whose access can't be kept (a
 * provider that doesn't allow it, or Android's limit on kept folders reached) is turned down with
 * a message, as is a device without a picker. Returns what starts the picker.
 */
@Composable
fun rememberFolderPicker(onPicked: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnPicked by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            if (keepAccess(context, uri)) currentOnPicked(uri.toString()) else toast(context, R.string.folder_access_failed)
        }
    }
    return remember(launcher) {
        {
            try {
                launcher.launch(null)
            } catch (e: ActivityNotFoundException) {
                toast(context, R.string.folder_picker_missing)
            }
        }
    }
}

private fun keepAccess(context: Context, uri: Uri): Boolean = try {
    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    true
} catch (e: SecurityException) {
    false
}

private fun toast(context: Context, @StringRes text: Int) {
    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
