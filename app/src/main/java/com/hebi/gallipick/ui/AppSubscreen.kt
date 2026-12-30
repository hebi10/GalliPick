package com.hebi.gallipick.ui

internal enum class PhotoReviewMode { SIMILAR, BURST, SOFT_FOCUS }

internal enum class PhotoCompareSource { RESULTS, INBOX }

internal sealed interface AppSubscreen {
    data object Main : AppSubscreen
    data class Trash(val fromHistory: Boolean = false) : AppSubscreen
    data object Duplicates : AppSubscreen
    data object FolderStorage : AppSubscreen
    data object StorageGoal : AppSubscreen
    data object LargeVideoReview : AppSubscreen
    data class Tool(val tool: GalleryTool) : AppSubscreen
    data object CleanupHistory : AppSubscreen
    data object PhotoAnalysis : AppSubscreen
    data object ReviewInbox : AppSubscreen
    data object Picks : AppSubscreen
    data class PhotoResults(val mode: PhotoReviewMode) : AppSubscreen
    data class PhotoCompare(
        val mode: PhotoReviewMode,
        val groupId: String,
        val source: PhotoCompareSource,
    ) : AppSubscreen
}

internal fun AppSubscreen.isSoftFocusReview(): Boolean = when (this) {
    is AppSubscreen.PhotoResults -> mode == PhotoReviewMode.SOFT_FOCUS
    is AppSubscreen.PhotoCompare -> mode == PhotoReviewMode.SOFT_FOCUS
    else -> false
}

internal fun AppSubscreen.parent(): AppSubscreen = when (this) {
    is AppSubscreen.Trash -> if (fromHistory) AppSubscreen.CleanupHistory else AppSubscreen.Main
    is AppSubscreen.PhotoResults -> AppSubscreen.PhotoAnalysis
    is AppSubscreen.PhotoCompare -> when (source) {
        PhotoCompareSource.RESULTS -> AppSubscreen.PhotoResults(mode)
        PhotoCompareSource.INBOX -> AppSubscreen.ReviewInbox
    }
    else -> AppSubscreen.Main
}

internal fun AppSubscreen.save(): List<String> = when (this) {
    AppSubscreen.Main -> listOf("main")
    is AppSubscreen.Trash -> listOf(if (fromHistory) "history-trash" else "trash")
    AppSubscreen.Duplicates -> listOf("duplicates")
    AppSubscreen.FolderStorage -> listOf("folder-storage")
    AppSubscreen.StorageGoal -> listOf("storage-goal")
    AppSubscreen.LargeVideoReview -> listOf("large-video-review")
    is AppSubscreen.Tool -> listOf("gallery-tool", tool.name)
    AppSubscreen.CleanupHistory -> listOf("cleanup-history")
    AppSubscreen.PhotoAnalysis -> listOf("photo-analysis")
    AppSubscreen.ReviewInbox -> listOf("review-inbox")
    AppSubscreen.Picks -> listOf("picks")
    is AppSubscreen.PhotoResults -> listOf("photo-results", mode.name)
    is AppSubscreen.PhotoCompare -> listOf("photo-compare", mode.name, groupId, source.name)
}

internal fun restoreAppSubscreen(saved: List<String>): AppSubscreen {
    val mode = PhotoReviewMode.entries.firstOrNull { it.name == saved.getOrNull(1) }
    return when (saved.firstOrNull()) {
        "trash" -> AppSubscreen.Trash()
        "history-trash" -> AppSubscreen.Trash(fromHistory = true)
        "duplicates" -> AppSubscreen.Duplicates
        "folder-storage" -> AppSubscreen.FolderStorage
        "storage-goal" -> AppSubscreen.StorageGoal
        "large-video-review" -> AppSubscreen.LargeVideoReview
        "gallery-tool" -> GalleryTool.entries.firstOrNull { it.name == saved.getOrNull(1) }
            ?.let { AppSubscreen.Tool(it) } ?: AppSubscreen.Main
        "cleanup-history" -> AppSubscreen.CleanupHistory
        "photo-analysis" -> AppSubscreen.PhotoAnalysis
        "review-inbox" -> AppSubscreen.ReviewInbox
        "picks" -> AppSubscreen.Picks
        "photo-results" -> if (mode == null) AppSubscreen.Main else AppSubscreen.PhotoResults(mode)
        "photo-compare" -> {
            val groupId = saved.getOrNull(2)
            val source = PhotoCompareSource.entries.firstOrNull { it.name == saved.getOrNull(3) }
            if (mode == null || groupId == null || source == null) AppSubscreen.Main
            else AppSubscreen.PhotoCompare(mode, groupId, source)
        }
        else -> AppSubscreen.Main
    }
}
