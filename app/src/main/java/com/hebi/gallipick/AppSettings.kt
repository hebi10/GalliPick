package com.hebi.gallipick

import android.content.Context
import com.hebi.gallipick.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("filters", Context.MODE_PRIVATE)
    fun loadThemeMode(): AppThemeMode = AppThemeMode.fromStored(prefs.getString("theme_mode", null))
    fun loadFileGridColumns(): Int? = prefs.getInt("file_grid_columns", 0).takeIf { it in 2..6 }
    fun homePreviewHidden(): Boolean = prefs.getBoolean("home_preview_hidden", false)
    fun saveHomePreviewHidden(hidden: Boolean) {
        prefs.edit().putBoolean("home_preview_hidden", hidden).apply()
    }

    internal fun monthSince() = prefs.getLong("experiment_month_since", 0L)
    internal fun anniversaryEnabled() = prefs.getBoolean("experiment_anniversary", false)
    internal fun saveMonthSince(since: Long) { prefs.edit().putLong("experiment_month_since", since).apply() }
    internal fun saveAnniversary(enabled: Boolean) { prefs.edit().putBoolean("experiment_anniversary", enabled).apply() }

    fun hasReviewedMedia(): Boolean = prefs.getBoolean("review_started", false)
    fun noteMediaReview() { prefs.edit().putBoolean("review_started", true).apply() }

    fun loadFileFolderView() = prefs.getBoolean("file_folder_view", false)
    fun saveFileFolderView(enabled: Boolean) {
        prefs.edit().putBoolean("file_folder_view", enabled).apply()
    }

    fun loadFileListView(): Boolean = prefs.getBoolean("file_list_view", false)
    fun loadSecretCloudVisible(): Boolean = prefs.getBoolean("secret_cloud_visible", false)

    internal fun loadAdvertisingAge(): AdvertisingAge? = runCatching {
        val stored = prefs.getString("advertising_age_v1", null)
        AdvertisingAge.entries.firstOrNull { it.name == stored }
    }.getOrNull()

    internal fun saveAdvertisingAge(age: AdvertisingAge) {
        prefs.edit().putString("advertising_age_v1", age.name).apply()
    }

    fun saveSecretCloudVisible(visible: Boolean) {
        prefs.edit().putBoolean("secret_cloud_visible", visible).apply()
    }

    fun saveFileGridColumns(columns: Int?) {
        require(columns == null || columns in 2..6)
        prefs.edit().putInt("file_grid_columns", columns ?: 0).apply()
    }

    fun saveFileListView(listView: Boolean) {
        prefs.edit().putBoolean("file_list_view", listView).apply()
    }

    fun saveThemeMode(mode: AppThemeMode) {
        prefs.edit().putString("theme_mode", mode.name).apply()
    }

    fun loadFilter(): MediaFilter = runCatching {
        decodeFilter(JSONObject(prefs.getString("default_filter", "{}") ?: "{}"))
    }.getOrDefault(MediaFilter())

    fun saveFilter(filter: MediaFilter) {
        prefs.edit().putString("default_filter", encodeFilter(filter).toString()).apply()
    }

    fun loadPresets(): List<FilterPreset> = runCatching {
        val array = JSONArray(prefs.getString("presets", "[]") ?: "[]")
        (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            FilterPreset(entry.getString("id"), entry.getString("name"), decodeFilter(entry.getJSONObject("filter")))
        }
    }.getOrDefault(emptyList())

    fun savePresets(presets: List<FilterPreset>) {
        val array = JSONArray()
        presets.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name).put("filter", encodeFilter(it.filter))) }
        prefs.edit().putString("presets", array.toString()).apply()
    }

    fun newPreset(name: String, filter: MediaFilter) = FilterPreset(UUID.randomUUID().toString(), name.trim(), filter)

    internal companion object {
        fun encodeFilter(f: MediaFilter) = JSONObject().apply {
            put("kind", f.kind?.name); put("query", f.query); put("folder", f.folder); put("mimeType", f.mimeType)
            put("minSizeBytes", f.minSizeBytes); put("maxSizeBytes", f.maxSizeBytes)
            put("minDurationMs", f.minDurationMs); put("maxDurationMs", f.maxDurationMs)
            put("dateField", f.dateField.name); put("fromDateMs", f.fromDateMs); put("toDateMs", f.toDateMs)
            put("minPixels", f.minPixels); put("orientation", f.orientation?.name)
            put("favoritesOnly", f.favoritesOnly); put("protectedOnly", f.protectedOnly)
            put("sortField", f.sortField.name); put("sortDirection", f.sortDirection.name)
            put("downloadsOnly", f.downloadsOnly); put("groupByDate", f.groupByDate)
            put("groupMode", f.groupMode.name)
            put("category", f.category?.name)
            put("volume", f.volume)
            put("deviceOnly", f.deviceOnly)
        }

        fun decodeFilter(j: JSONObject) = MediaFilter(
            kind = j.optString("kind").takeIf { it.isNotBlank() }?.let { enumValueOf<MediaKind>(it) },
            query = j.optString("query"), folder = j.optString("folder"), mimeType = j.optString("mimeType"),
            minSizeBytes = j.longOrNull("minSizeBytes"), maxSizeBytes = j.longOrNull("maxSizeBytes"),
            minDurationMs = j.longOrNull("minDurationMs"), maxDurationMs = j.longOrNull("maxDurationMs"),
            dateField = enumValueOf(j.optString("dateField", "CAPTURED")),
            fromDateMs = j.longOrNull("fromDateMs"), toDateMs = j.longOrNull("toDateMs"),
            minPixels = j.longOrNull("minPixels"),
            orientation = j.optString("orientation").takeIf { it.isNotBlank() }?.let { enumValueOf<Orientation>(it) },
            favoritesOnly = j.optBoolean("favoritesOnly"), protectedOnly = j.optBoolean("protectedOnly"),
            sortField = enumValueOf(j.optString("sortField", "CAPTURED")),
            sortDirection = enumValueOf(j.optString("sortDirection", "DESCENDING")),
            downloadsOnly = j.optBoolean("downloadsOnly"), groupByDate = j.optBoolean("groupByDate"),
            groupMode = enumValueOf(j.optString("groupMode", "AUTO")),
            category = j.optString("category").takeIf { it.isNotBlank() }?.let { enumValueOf<CleanupCategory>(it) },
            volume = j.optString("volume"),
            deviceOnly = j.optBoolean("deviceOnly"),
        )

        private fun JSONObject.longOrNull(key: String): Long? = if (has(key) && !isNull(key)) getLong(key) else null
    }
}
