package com.hebi.gallipick.domain

import java.time.Instant
import java.time.ZoneId

internal data class PickMemories(
    val month: List<MediaItem> = emptyList(),
    val anniversary: List<MediaItem> = emptyList(),
)

/** References only. Never keep a separate media index, URI history or album. */
internal fun pickMemories(
    items: List<MediaItem>,
    entries: List<PhotoReviewEntry>,
    monthSince: Long,
    anniversaryEnabled: Boolean,
    visible: Boolean,
    now: Long,
    zone: ZoneId,
): PickMemories {
    if (!visible || (monthSince <= 0 && !anniversaryEnabled)) return PickMemories()
    fun localDate(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val today = localDate(now)
    val photos = items.filter { it.kind == MediaKind.PHOTO && !it.isTrashed }.associateBy { it.uri }
    val start = today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val month = if (monthSince <= 0) emptyList() else entries.asSequence()
        .filter { it.decision == PhotoReviewDecision.KEEP && it.updatedAtMs in maxOf(start, monthSince)..now }
        .sortedByDescending { it.updatedAtMs }
        .mapNotNull { entry -> photos[entry.uri]?.takeIf { entry.isCurrent(it) } }
        .distinctBy { it.uri }.toList()
    val anniversary = if (!anniversaryEnabled) emptyList() else photos.values.filter { photo ->
        if (photo.dateTakenMs <= 0) return@filter false
        val date = localDate(photo.dateTakenMs)
        date.year == today.year - 1 && date.month == today.month && date.dayOfMonth == today.dayOfMonth
    }.sortedByDescending { it.dateTakenMs }
    return PickMemories(month, anniversary)
}
