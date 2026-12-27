package com.tailrace.app.ui.components

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import android.app.Activity
import android.content.Context
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.tailrace.app.R
import com.tailrace.app.util.FileActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Open / share / show folder, reporting problems in a snackbar. */
class FileActionsUi(
    private val context: Context,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val apkState: MutableState<PendingApk?> = mutableStateOf(null),
) {
    /** An app the user tapped to open, being told about (see [rememberFileActions]). */
    val apkShown: PendingApk? get() = apkState.value

    /**
     * Opens the file. An app isn't opened: that would be to install it, which Tailrace doesn't ask
     * Android's leave for. It is said where it came from ([sourceUrl]), with a way to the phone's own Files app.
     */
    fun open(location: String?, fileName: String, mimeType: String?, sourceUrl: String? = null) {
        if (location != null && FileActions.isApk(fileName, mimeType)) {
            if (!FileActions.exists(context, location)) {
                report(FileActions.Result.MISSING)
                return
            }
            apkState.value = PendingApk(location, fileName, mimeType, sourceUrl?.toHttpUrlOrNull()?.host)
            return
        }
        report(FileActions.open(context, location, fileName, mimeType))
    }

    fun showApkInFiles() {
        val pending = apkState.value ?: return
        apkState.value = null
        openFolder(FileActions.pickedFolderOf(pending.location).orEmpty())
    }

    fun dismissApk() {
        apkState.value = null
    }

    fun share(location: String?, fileName: String, mimeType: String?) =
        report(FileActions.share(context, location, fileName, mimeType))

    fun openFolder(folder: String) = report(FileActions.openFolder(context, folder))

    fun shareMany(files: List<Triple<String, String, String?>>) {
        scope.launch { report(FileActions.shareMany(context, files)) }
    }

    /** A delete that left the file on the device: say so, with a way to find it. */
    fun reportLeftOnDevice(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                message = message,
                actionLabel = context.getString(R.string.action_show_files),
                duration = SnackbarDuration.Long,
            )
            // The system's Downloads view, where the user may delete it themselves.
            if (result == SnackbarResult.ActionPerformed) openFolder("")
        }
    }

    private fun report(result: FileActions.Result) {
        val message = when (result) {
            FileActions.Result.DONE -> return
            FileActions.Result.MISSING -> context.getString(R.string.file_missing)
            FileActions.Result.NO_APP -> context.getString(R.string.file_no_app)
            FileActions.Result.TOO_MANY -> context.getString(R.string.share_too_many, FileActions.MAX_SHARED)
        }
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }
}

/** An app file, and the site it came from when known. */
data class PendingApk(val location: String, val fileName: String, val mimeType: String?, val host: String?)

private val PendingApkSaver = listSaver<PendingApk?, Any?>(
    save = { apk ->
        if (apk == null) emptyList() else listOf(apk.location, apk.fileName, apk.mimeType, apk.host)
    },
    restore = { list ->
        if (list.size < 4) null else PendingApk(list[0] as String, list[1] as String, list[2] as String?, list[3] as String?)
    },
)

/** File actions for a screen, with what is said of an app instead of opening it. */
@Composable
fun rememberFileActions(snackbar: SnackbarHostState): FileActionsUi {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apkState = rememberSaveable(stateSaver = PendingApkSaver) { mutableStateOf(null) }
    val actions = remember(context, scope, snackbar, apkState) { FileActionsUi(context, scope, snackbar, apkState) }
    actions.apkShown?.let { pending ->
        AlertDialog(
            onDismissRequest = actions::dismissApk,
            icon = { Icon(painterResource(R.drawable.ic_warning), contentDescription = null) },
            title = { Text(stringResource(R.string.apk_warning_title)) },
            text = {
                Text(
                    if (pending.host != null) {
                        stringResource(R.string.apk_warning_body_host, pending.fileName, pending.host)
                    } else {
                        stringResource(R.string.apk_warning_body, pending.fileName)
                    },
                )
            },
            confirmButton = { TextButton(onClick = actions::showApkInFiles) { Text(stringResource(R.string.apk_show_in_files)) } },
            dismissButton = { TextButton(onClick = actions::dismissApk) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    return actions
}

/** Launches the system's "Allow Tailrace to delete this file?" dialog. */
@Composable
fun rememberConsentLauncher(onApproved: () -> Unit): (IntentSender) -> Unit {
    val approved by rememberUpdatedState(onApproved)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) approved()
    }
    return remember(launcher) { { sender -> launcher.launch(IntentSenderRequest.Builder(sender).build()) } }
}


