package com.tailrace.app.data.repository

import android.content.IntentSender

/** A delete of several downloads: what is still to delete, and the tally so far. */
data class BatchDeleteState(
    val ids: List<Long>,
    val total: Int = ids.size,
    val deletedSoFar: Int = 0,
    val leftSoFar: Int = 0,
    /** False: only the downloads go; finished files stay where they were saved. */
    val deleteFiles: Boolean = true,
)

sealed interface BatchDeleteEffect {
    /**
     * Finished: [deleted] of [total], of which [filesLeftOnDevice] left their file behind
     * (Android refused). With [filesKept] the user chose to keep every file: nothing was refused.
     */
    data class Deleted(
        val deleted: Int,
        val total: Int,
        val filesLeftOnDevice: Int,
        val filesKept: Boolean = false,
    ) : BatchDeleteEffect

    /** Ask the user with [request]; on approval continue with [remaining] (and `askUser = false`). */
    data class RequestConsent(val request: IntentSender, val remaining: BatchDeleteState) : BatchDeleteEffect
}

/** Deletes [batch] and says what to tell, or ask, the user next. */
suspend fun DownloadRepository.deleteBatch(batch: BatchDeleteState, askUser: Boolean): BatchDeleteEffect {
    val result = deleteAll(batch.ids, askUser, batch.deleteFiles)
    val deleted = batch.deletedSoFar + result.deleted
    val left = batch.leftSoFar + result.filesLeftOnDevice
    val request = result.consentRequest
    return if (result.needConsent.isNotEmpty() && request != null) {
        BatchDeleteEffect.RequestConsent(request, BatchDeleteState(result.needConsent, batch.total, deleted, left, batch.deleteFiles))
    } else {
        BatchDeleteEffect.Deleted(deleted, batch.total, left, filesKept = !batch.deleteFiles)
    }
}
