package com.tailrace.app.domain.model

import java.time.Instant

/** A finished download as shown on the Files screen. */
data class StoredFile(
    val downloadId: Long,
    val name: String,
    val category: FileCategory,
    val sizeBytes: Long,
    val completedAt: Instant,
    /** The whole path of the folder it is in. */
    val location: String,
    /** Content URI or file path, for open / share / delete. */
    val uri: String? = null,
    val mimeType: String? = null,
)

data class CategoryUsage(val category: FileCategory, val fileCount: Int, val bytes: Long)

data class StorageSummary(
    val usedBytes: Long,
    val totalBytes: Long,
    val byCategory: List<CategoryUsage>,
)
