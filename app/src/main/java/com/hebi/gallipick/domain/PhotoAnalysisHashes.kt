package com.hebi.gallipick.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Progress updates should neither reload every hash nor expose partially verified review groups. */
internal suspend fun <T> Flow<PhotoAnalysisState>.collectCompletedHashes(
    hashes: Flow<List<T>>,
    onHashes: (List<T>) -> Unit,
) {
    map { it.phase == PhotoAnalysisPhase.COMPLETE }.distinctUntilChanged().collectLatest { complete ->
        if (complete) hashes.collect { onHashes(it) }
        else onHashes(emptyList())
    }
}
