package com.hebi.gallipick.domain

import kotlin.math.ceil

internal data class StorageDay(val day: Long, val total: Long, val free: Long, val photos: Long, val videos: Long) {
    fun encode(): String = listOf(day, total, free, photos, videos).joinToString("|")
}

internal fun parseStorageDay(line: String): StorageDay? {
    val values = line.split('|').map { it.toLongOrNull() ?: return null }
    if (values.size != 5) return null
    val (day, total, free, photos, videos) = values
    if (day !in 1..365241780471L || total <= 0 || free !in 0..total || photos < 0 || videos < 0) return null
    return StorageDay(day, total, free, photos, videos)
}

internal fun storageHistory(old: List<StorageDay>, latest: StorageDay): List<StorageDay> =
    old.filter { it.day in (latest.day - 89) until latest.day && it.total == latest.total }
        .distinctBy { it.day }.sortedBy { it.day } + latest

/** Forecast the internal disk only. Gallery deltas include other volumes and must not drive this estimate. */
internal fun lowStorageDays(days: List<StorageDay>): Long? {
    val latest = days.lastOrNull() ?: return null
    val threshold = 5L shl 30
    if (latest.free <= threshold) return 0L
    val recent = days.filter { it.day >= latest.day - 30 && it.total == latest.total }
    if (recent.size < 3 || latest.day - recent.first().day < 7) return null
    // Keep date offsets small and avoid rounding fractional means before taking the ceiling.
    val x = recent.map { (it.day - latest.day).toDouble() }
    val y = recent.map { (it.free - latest.free).toDouble() }
    val slope = (x.size * x.indices.sumOf { x[it] * y[it] } - x.sum() * y.sum()) /
        (x.size * x.sumOf { it * it } - x.sum() * x.sum())
    if (!slope.isFinite() || slope >= 0 || latest.free >= recent.first().free) return null
    return ceil((latest.free - threshold) / -slope).toLong().takeIf { it in 1..365 }
}
