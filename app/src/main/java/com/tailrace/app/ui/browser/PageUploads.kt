package com.tailrace.app.ui.browser

import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Files a page asks for, to send them: the system's picker, then back to the page. */
internal class PageUploads(private val ownPackage: String) {
    lateinit var picker: ManagedActivityResultLauncher<Intent, ActivityResult>
    private var waiting: ValueCallback<Array<Uri>>? = null

    /** False when there is nothing to pick with: the WebView then answers the page itself. */
    fun choose(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        cancel()
        waiting = callback
        return try {
            picker.launch(params.createIntent())
            true
        } catch (e: Exception) {
            // Whatever keeps the picker from opening. The callback is the WebView's again.
            waiting = null
            false
        }
    }

    fun cancel() = answer(null)

    fun picked(result: ActivityResult) {
        val clip = result.data?.clipData
        val uris = when {
            result.resultCode != android.app.Activity.RESULT_OK -> null
            clip != null && clip.itemCount > 0 -> List(clip.itemCount) { clip.getItemAt(it).uri }
            else -> WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)?.toList()
        }
        answer(uris?.let { toSend(it, ownPackage) }?.takeIf { it.isNotEmpty() })
    }

    private fun answer(uris: List<Uri>?) {
        waiting?.onReceiveValue(uris?.toTypedArray())
        waiting = null
    }

    companion object {
        /**
         * Which of [picked] a page may get. The app that answered the picker can be any: what it names is
         * read with this app's rights, so only what an app shares ("content:") counts, and nothing of this
         * app's own.
         */
        fun toSend(picked: List<Uri?>, ownPackage: String): List<Uri> = picked.filterNotNull().filter { uri ->
            val owner = uri.authority?.substringAfterLast('@').orEmpty()
            uri.scheme == "content" && owner.isNotEmpty() && owner != ownPackage && !owner.startsWith("$ownPackage.")
        }
    }
}

@Composable
internal fun rememberPageUploads(): PageUploads {
    val context = LocalContext.current
    val uploads = remember { PageUploads(context.packageName) }
    uploads.picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult(), uploads::picked)
    DisposableEffect(uploads) { onDispose { uploads.cancel() } }
    return uploads
}
