package com.tailrace.app.domain.model

enum class LinkCheckKind { SAME_SIZE, VALIDATORS, RESUME_SUPPORT }

enum class CheckResult { PENDING, PASS, WARN, FAIL }

/** One row of the change-link checklist. [newSize] is what the new link reports, for SAME_SIZE. */
data class LinkCheck(val kind: LinkCheckKind, val result: CheckResult, val newSize: Long? = null)
