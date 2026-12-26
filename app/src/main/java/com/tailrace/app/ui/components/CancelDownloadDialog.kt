package com.tailrace.app.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.tailrace.app.R
import com.tailrace.app.domain.model.Download

/** "Cancel this download?", saying what would be lost. Used by Details and the notification. */
@Composable
fun CancelDownloadDialog(download: Download, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cancel_download_title)) },
        text = {
            Text(
                if (download.downloadedBytes > 0) {
                    stringResource(R.string.cancel_download_body, download.fileName, bytesText(download.downloadedBytes))
                } else {
                    stringResource(R.string.cancel_download_body_empty, download.fileName)
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.cancel_download_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel_download_keep)) } },
    )
}
