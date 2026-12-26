package com.tailrace.app.data.repository

import com.tailrace.app.domain.model.StorageSummary
import com.tailrace.app.domain.model.StoredFile
import kotlinx.coroutines.flow.Flow

interface FilesRepository {
    val recentFiles: Flow<List<StoredFile>>
    val storage: Flow<StorageSummary>
}
