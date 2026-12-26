package com.tailrace.app.engine.changelink

import com.tailrace.app.data.repository.ProbeResult
import com.tailrace.app.domain.model.CheckResult
import com.tailrace.app.domain.model.LinkCheck
import com.tailrace.app.domain.model.LinkCheckKind

/** What we know about the file being downloaded, for comparing with a new link. */
data class CurrentFile(
    val totalBytes: Long?,
    val etag: String?,
    val lastModified: String?,
)

data class ChangeLinkVerdict(val checks: List<LinkCheck>) {
    /** Resuming keeps downloaded bytes, so it needs the same size and range support. */
    val canResume: Boolean get() = checks.none { it.result == CheckResult.FAIL || it.result == CheckResult.PENDING }
}

/**
 * Rules for swapping the source link mid-download:
 * - a different (or unknown) size blocks resuming: the bytes on disk can't belong to it;
 * - no range support blocks resuming: the new server can't continue from an offset;
 * - a different ETag / Last-Modified is only a warning: mirrors often differ in these even for
 *   identical files. The hash check, if set, is what actually proves the file is the same.
 */
object ChangeLinkRules {
    fun evaluate(current: CurrentFile, probe: ProbeResult): ChangeLinkVerdict {
        val size = when {
            current.totalBytes == null || probe.totalBytes == null -> CheckResult.FAIL
            current.totalBytes == probe.totalBytes -> CheckResult.PASS
            else -> CheckResult.FAIL
        }
        val validators = when {
            current.etag != null && probe.etag != null ->
                if (strong(current.etag) == strong(probe.etag)) CheckResult.PASS else CheckResult.WARN
            current.lastModified != null && probe.lastModified != null ->
                if (current.lastModified == probe.lastModified) CheckResult.PASS else CheckResult.WARN
            // Nothing to compare on either side: no evidence the file changed.
            else -> CheckResult.PASS
        }
        val resume = if (probe.resumable) CheckResult.PASS else CheckResult.FAIL
        return ChangeLinkVerdict(
            listOf(
                LinkCheck(LinkCheckKind.SAME_SIZE, size, newSize = probe.totalBytes),
                LinkCheck(LinkCheckKind.VALIDATORS, validators),
                LinkCheck(LinkCheckKind.RESUME_SUPPORT, resume),
            ),
        )
    }

    /** Weak and strong forms of the same tag describe the same version for this purpose. */
    private fun strong(etag: String) = etag.removePrefix("W/")
}
