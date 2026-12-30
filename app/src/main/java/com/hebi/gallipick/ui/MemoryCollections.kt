package com.hebi.gallipick.ui

import androidx.compose.runtime.*
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.PickMemories
import com.hebi.gallipick.domain.pickMemories
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal enum class MemoryCollection(val label: String) {
    MONTH("이번 달 고른 사진"), ANNIVERSARY("1년 전 오늘"),
}

@Composable
internal fun rememberMemories(state: AppUiState, active: Boolean): PickMemories? {
    if (!active || state.homePreviewHidden || state.catalogAvailability != MediaCatalogAvailability.READY ||
        state.monthSince <= 0 && !state.anniversaryEnabled) return null
    val result = remember(state.items, state.reviewEntries, state.monthSince, state.anniversaryEnabled) {
        mutableStateOf<PickMemories?>(null)
    }
    LaunchedEffect(result) {
        while (true) {
            val zone = ZoneId.systemDefault()
            val now = ZonedDateTime.now(zone)
            val dayEnd = now.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            result.value = withContext(Dispatchers.Default) {
                pickMemories(state.items, state.reviewEntries, state.monthSince, state.anniversaryEnabled,
                    true, now.toInstant().toEpochMilli(), zone)
            }
            delay((dayEnd - System.currentTimeMillis()).coerceAtLeast(1_000L))
            result.value = null
        }
    }
    return result.value
}
