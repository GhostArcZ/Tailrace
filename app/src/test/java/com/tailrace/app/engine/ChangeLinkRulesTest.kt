package com.tailrace.app.engine

import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.CheckResult
import com.tailrace.app.domain.model.FileCategory
import com.tailrace.app.domain.model.LinkCheckKind
import com.tailrace.app.engine.changelink.ChangeLinkRules
import com.tailrace.app.engine.changelink.CurrentFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeLinkRulesTest {
    private val current = CurrentFile(totalBytes = 1_218_000_000, etag = "\"a1\"", lastModified = "Mon, 02 Nov 2026 10:00:00 GMT")

    private fun probe(size: Long? = 1_218_000_000, resumable: Boolean = true, etag: String? = "\"a1\"", lastModified: String? = null) =
        ProbeResult("https://mirror/f", "f", FileCategory.VIDEO, null, size, resumable, etag, lastModified)

    private fun result(probe: ProbeResult, kind: LinkCheckKind) =
        ChangeLinkRules.evaluate(current, probe).checks.first { it.kind == kind }.result

    @Test
    fun identicalMirrorPassesEverything() {
        val verdict = ChangeLinkRules.evaluate(current, probe())
        assertTrue(verdict.checks.all { it.result == CheckResult.PASS })
        assertTrue(verdict.canResume)
    }

    @Test
    fun differentSizeBlocksResuming() {
        val verdict = ChangeLinkRules.evaluate(current, probe(size = 1_000))
        assertEquals(CheckResult.FAIL, verdict.checks.first { it.kind == LinkCheckKind.SAME_SIZE }.result)
        assertEquals(1_000L, verdict.checks.first { it.kind == LinkCheckKind.SAME_SIZE }.newSize)
        assertFalse(verdict.canResume)
    }

    @Test
    fun unknownSizeBlocksResuming() {
        assertEquals(CheckResult.FAIL, result(probe(size = null), LinkCheckKind.SAME_SIZE))
    }

    @Test
    fun noRangeSupportBlocksResuming() {
        val verdict = ChangeLinkRules.evaluate(current, probe(resumable = false))
        assertEquals(CheckResult.FAIL, verdict.checks.first { it.kind == LinkCheckKind.RESUME_SUPPORT }.result)
        assertFalse(verdict.canResume)
    }

    @Test
    fun differentEtagIsOnlyAWarning() {
        val verdict = ChangeLinkRules.evaluate(current, probe(etag = "\"mirror-77\""))
        assertEquals(CheckResult.WARN, verdict.checks.first { it.kind == LinkCheckKind.VALIDATORS }.result)
        assertTrue("mirrors often differ in ETag", verdict.canResume)
    }

    @Test
    fun validatorFallbacks() {
        assertEquals(CheckResult.PASS, result(probe(etag = "W/\"a1\""), LinkCheckKind.VALIDATORS))
        val noEtag = CurrentFile(1_218_000_000, null, "Mon, 02 Nov 2026 10:00:00 GMT")
        val sameDate = probe(etag = null, lastModified = "Mon, 02 Nov 2026 10:00:00 GMT")
        val otherDate = probe(etag = null, lastModified = "Tue, 03 Nov 2026 10:00:00 GMT")
        assertEquals(CheckResult.PASS, ChangeLinkRules.evaluate(noEtag, sameDate).checks[1].result)
        assertEquals(CheckResult.WARN, ChangeLinkRules.evaluate(noEtag, otherDate).checks[1].result)
        val nothing = CurrentFile(1_218_000_000, null, null)
        assertEquals(CheckResult.PASS, ChangeLinkRules.evaluate(nothing, probe(etag = null)).checks[1].result)
    }
}
