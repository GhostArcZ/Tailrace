package com.tailrace.app.util

import android.view.textclassifier.TextClassifier
import com.tailrace.app.util.ClipboardLinks.Holds
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardLinksTest {
    private fun holds(vararg scores: Pair<String, Float>) = ClipboardLinks.byConfidence { kind -> scores.toMap()[kind] ?: 0f }

    @Test
    fun aMagnetLinkIsTextAndroidHasNoNameFor() {
        assertEquals(Holds.LINK, holds(TextClassifier.TYPE_URL to 1f))
        assertEquals(Holds.TEXT, holds())
        assertEquals(Holds.TEXT, holds(TextClassifier.TYPE_PHONE to 0.1f))
        // A copied phone number or address isn't offered as a link.
        assertEquals(Holds.NOTHING, holds(TextClassifier.TYPE_PHONE to 0.9f))
        assertEquals(Holds.NOTHING, holds(TextClassifier.TYPE_EMAIL to 0.9f))
    }
}
