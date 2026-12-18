package com.hebi.gallipick.domain

/** A folder or file name is only a hint. The user still reviews the file. */
enum class CleanupCategory(val kind: MediaKind, private val marker: Regex) {
    SCREENSHOT(
        MediaKind.PHOTO,
        Regex("""screen[ _.-]*shots?|스크린[ _.-]*샷|화면[ _.-]*캡[처쳐]""", RegexOption.IGNORE_CASE),
    ),
    SCREEN_RECORDING(
        MediaKind.VIDEO,
        Regex("""screen[ _.-]*record|화면[ _.-]*녹화|스크린[ _.-]*녹화""", RegexOption.IGNORE_CASE),
    );

    fun matches(item: MediaItem): Boolean = item.kind == kind &&
        (marker.containsMatchIn(item.relativePath) || marker.containsMatchIn(item.displayName))
}
