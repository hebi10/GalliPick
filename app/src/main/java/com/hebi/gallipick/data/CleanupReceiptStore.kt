package com.hebi.gallipick.data

import android.content.SharedPreferences
import com.hebi.gallipick.domain.CleanupHistoryEntry
import com.hebi.gallipick.domain.CleanupRecovery

/** Disposable, private recovery index. The Room history remains authoritative and needs no migration. */
internal class CleanupReceiptStore(private val prefs: SharedPreferences) {
    private fun key(entry: CleanupHistoryEntry) = "${entry.occurredAtMs}:${entry.id}"

    fun save(entry: CleanupHistoryEntry) {
        if (!CleanupRecovery.valid(entry, entry.occurredAtMs)) return
        prefs.edit().putStringSet(key(entry), entry.restoreKeys.toSet()).apply()
        prune(entry.occurredAtMs)
    }

    fun attach(entries: List<CleanupHistoryEntry>, now: Long): List<CleanupHistoryEntry> {
        prune(now)
        return entries.map { entry ->
            val stored = prefs.getStringSet(key(entry), null) ?: return@map entry
            entry.copy(restoreKeys = stored.toSet()).takeIf { CleanupRecovery.valid(it, now) } ?: entry
        }
    }

    fun remove(id: String) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.substringAfter(':') == id }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun clear() = prefs.edit().clear().apply()

    private fun prune(now: Long) {
        val keys = prefs.all.keys
        val retained = keys.mapNotNull { key ->
            val time = key.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            if (time > 0 && now - time in 0L until CleanupRecovery.LIFETIME_MS) key to time else null
        }.sortedByDescending { it.second }.take(CleanupRecovery.MAX_OPERATIONS).map { it.first }.toSet()
        if (retained.size == keys.size) return
        val editor = prefs.edit()
        (keys - retained).forEach { editor.remove(it) }
        editor.apply()
    }
}
