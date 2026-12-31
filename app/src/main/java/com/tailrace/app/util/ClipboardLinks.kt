package com.tailrace.app.util

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import android.view.textclassifier.TextClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Clipboard access that never reads content silently: [holds] only looks at the clip's
 * description (no "pasted" toast, no content read); [readText] is called on an explicit tap.
 */
object ClipboardLinks {
    /** What the clip's description says it may hold. */
    enum class Holds {
        NOTHING,

        /** A web link; or text Android hasn't looked into, which is likely one. */
        LINK,

        /**
         * Text that Android found to be no web link nor anything else it knows. A magnet link is
         * one of these: Android has no name for it.
         */
        TEXT,
    }

    fun holds(context: Context): Holds {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return Holds.NOTHING
        if (!clipboard.hasPrimaryClip()) return Holds.NOTHING
        val description = clipboard.primaryClipDescription ?: return Holds.NOTHING
        val isText = description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            description.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST)
        if (!isText) return Holds.NOTHING
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            description.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE
        ) {
            return byConfidence(description::getConfidenceScore)
        }
        return Holds.LINK
    }

    /**
     * When the clip was copied, if its description says it is a web link that wasn't copied in this
     * app; null otherwise. Stricter than [holds], as it makes an offer nobody asked for: text that
     * Android hasn't looked into (always before Android 12) doesn't count.
     */
    fun copiedLinkAt(context: Context): Long? {
        val description = context.getSystemService(ClipboardManager::class.java)?.primaryClipDescription ?: return null
        if (description.extras?.getBoolean(OWN_COPY) == true) return null
        val isLink = description.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && description.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
                description.getConfidenceScore(TextClassifier.TYPE_URL) >= CONFIDENT)
        return description.timestamp.takeIf { isLink }
    }

    /** Marks [clip] as copied in this app, so it isn't offered back as a copied link. */
    fun markOwn(clip: ClipData): ClipData = clip.apply { description.extras = PersistableBundle().apply { putBoolean(OWN_COPY, true) } }

    /** What [score] says of each kind of text Android looks for, 0..1. */
    internal fun byConfidence(score: (String) -> Float): Holds = when {
        score(TextClassifier.TYPE_URL) >= CONFIDENT -> Holds.LINK
        otherKinds.any { score(it) >= CONFIDENT } -> Holds.NOTHING
        else -> Holds.TEXT
    }

    private val otherKinds = listOf(
        TextClassifier.TYPE_ADDRESS,
        TextClassifier.TYPE_EMAIL,
        TextClassifier.TYPE_PHONE,
        TextClassifier.TYPE_DATE,
        TextClassifier.TYPE_DATE_TIME,
        TextClassifier.TYPE_FLIGHT_NUMBER,
    )

    /** The copied text. A clip can be an address that another app answers, which may take a while: off the main thread. */
    suspend fun readText(context: Context): String? = withContext(Dispatchers.IO) {
        try {
            val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
            clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: RuntimeException) {
            // Another app's clip that it doesn't let this one read, or one too big to be handed over.
            Log.w(TAG, "The clipboard couldn't be read", e)
            null
        }
    }

    private const val TAG = "Tailrace"
    private const val CONFIDENT = 0.5f
    private const val OWN_COPY = "com.tailrace.app.copied"
}
