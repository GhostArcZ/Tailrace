package com.tailrace.app.ui.browser

import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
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
            picker.launch(intentFor(params))
            true
        } catch (e: Exception) {
            // Whatever keeps the picker from opening. The callback is the WebView's again.
            waiting = null
            false
        }
    }

    fun cancel() = answer(null)

    /** The WebView's own wish says neither that several files may be picked nor all the types the page takes. */
    private fun intentFor(params: WebChromeClient.FileChooserParams): Intent = params.createIntent().apply {
        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val types = typesOf(params.acceptTypes.orEmpty()) { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        type = types.singleOrNull() ?: ANY
        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
    }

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
        private const val ANY = "*/*"

        /**
         * The types a page's `accept` asks for: types as they are, and those of file name endings
         * (".pdf") by [ofExtension]. Empty for any file, also when one of them isn't known here: rather all
         * files than not the one the page wants.
         */
        internal fun typesOf(accept: Array<out String>, ofExtension: (String) -> String?): List<String> {
            val asked = accept.flatMap { it.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val types = asked.map { if (it.startsWith('.')) ofExtension(it.drop(1)) else it.takeIf { type -> '/' in type } }
            return if (null in types || ANY in types) emptyList() else types.filterNotNull().distinct()
        }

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
