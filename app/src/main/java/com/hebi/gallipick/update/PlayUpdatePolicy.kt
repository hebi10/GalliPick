package com.hebi.gallipick.update

internal enum class UpdatePhase { UNAVAILABLE, FLEXIBLE, STORE_ONLY, DOWNLOADING, DOWNLOADED }
internal enum class UpdatePrompt { DOWNLOAD, STORE, INSTALL }

internal fun updatePrompt(
    phase: UpdatePhase,
    canInterrupt: Boolean,
    offerDeferred: Boolean,
    installDeferred: Boolean,
    failed: Boolean,
): UpdatePrompt? {
    if (!canInterrupt) return null
    return when (phase) {
        UpdatePhase.FLEXIBLE -> UpdatePrompt.DOWNLOAD.takeUnless { offerDeferred && !failed }
        UpdatePhase.STORE_ONLY -> UpdatePrompt.STORE.takeUnless { offerDeferred && !failed }
        UpdatePhase.DOWNLOADED -> UpdatePrompt.INSTALL.takeUnless { installDeferred }
        UpdatePhase.UNAVAILABLE, UpdatePhase.DOWNLOADING -> null
    }
}
