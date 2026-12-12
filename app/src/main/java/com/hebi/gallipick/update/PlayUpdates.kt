package com.hebi.gallipick.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.ActivityResult.RESULT_IN_APP_UPDATE_FAILED
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

internal val LocalPlayUpdates = staticCompositionLocalOf<PlayUpdates?> { null }

internal class PlayUpdates(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    private val manager = AppUpdateManagerFactory.create(activity)
    private val restored = activity.savedStateRegistry.consumeRestoredStateForKey(STATE_KEY)
    private val preview = if (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
        when (activity.intent.getStringExtra("play_update_preview")) {
            "available" -> UpdatePhase.FLEXIBLE
            "store" -> UpdatePhase.STORE_ONLY
            "downloaded" -> UpdatePhase.DOWNLOADED
            else -> null
        }
    } else null

    val isPreview: Boolean get() = preview != null

    private var offerDeferred by mutableStateOf(restored?.getBoolean("offerDeferred") == true)
    private var installDeferred by mutableStateOf(restored?.getBoolean("installDeferred") == true)
    private var requestedDownload = restored?.getBoolean("requestedDownload") == true
    private var observedDownload = restored?.getBoolean("observedDownload") == true
    private var failed by mutableStateOf(restored?.getBoolean("failed") == true)
    private var phase by mutableStateOf(preview ?: UpdatePhase.UNAVAILABLE)
    private var resumed by mutableStateOf(false)
    private var checkingAction by mutableStateOf(false)
    private var installing by mutableStateOf(false)
    private var stateRequest = 0
    private var actionRequest = 0
    private var destroyed = false
    val busy: Boolean get() = checkingAction || installing
    val actionFailed: Boolean get() = failed

    private val launcher = activity.activityResultRegistry.register(
        "play-update-consent", activity, ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        requestedDownload = result.resultCode == Activity.RESULT_OK
        if (!requestedDownload) {
            observedDownload = false
            failed = result.resultCode == RESULT_IN_APP_UPDATE_FAILED ||
                result.data?.hasExtra(ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true
        }
        refresh()
    }

    private val listener = InstallStateUpdatedListener { state ->
        if (destroyed) return@InstallStateUpdatedListener
        stateRequest++
        val status = state.installStatus()
        when (status) {
            InstallStatus.FAILED, InstallStatus.CANCELED -> {
                finishAttempt(status == InstallStatus.FAILED)
                refresh()
            }
            InstallStatus.INSTALLED -> {
                finishAttempt(false)
                phase = UpdatePhase.UNAVAILABLE
            }
            else -> installationPhase(status)?.let { applySnapshot(it, status) }
        }
    }

    init {
        activity.savedStateRegistry.registerSavedStateProvider(STATE_KEY) {
            Bundle().apply {
                putBoolean("offerDeferred", offerDeferred)
                putBoolean("installDeferred", installDeferred)
                putBoolean("requestedDownload", requestedDownload)
                putBoolean("observedDownload", observedDownload)
                putBoolean("failed", failed)
            }
        }
    }

    override fun onCreate(owner: LifecycleOwner) {
        if (!isPreview) manager.registerListener(listener)
    }

    override fun onResume(owner: LifecycleOwner) {
        resumed = true
        refresh()
    }

    override fun onPause(owner: LifecycleOwner) {
        resumed = false
        invalidateAction()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        destroyed = true
        stateRequest++
        if (!isPreview) manager.unregisterListener(listener)
    }

    fun prompt(safe: Boolean): UpdatePrompt? =
        updatePrompt(phase, resumed && safe && !installing, offerDeferred, installDeferred, failed)

    fun dismiss(prompt: UpdatePrompt) {
        invalidateAction()
        if (prompt == UpdatePrompt.INSTALL) installDeferred = true else offerDeferred = true
        failed = false
    }

    fun act(prompt: UpdatePrompt, canInterrupt: () -> Boolean) {
        if (busy || this.prompt(canInterrupt()) != prompt) return
        if (isPreview) {
            dismiss(prompt)
            if (prompt == UpdatePrompt.DOWNLOAD) phase = UpdatePhase.DOWNLOADED
            if (prompt == UpdatePrompt.INSTALL) phase = UpdatePhase.UNAVAILABLE
            return
        }

        // The fresh query must succeed and the same screen must still be safe.
        val request = ++actionRequest
        stateRequest++
        checkingAction = true
        manager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (destroyed || request != actionRequest) return@addOnSuccessListener
                checkingAction = false
                applySnapshot(info.phase(), info.installStatus())
                if (this.prompt(canInterrupt()) != prompt) return@addOnSuccessListener
                failed = false
                when (prompt) {
                    UpdatePrompt.DOWNLOAD -> startDownload(info)
                    UpdatePrompt.STORE -> if (openPlayPage()) offerDeferred = true else failed = true
                    UpdatePrompt.INSTALL -> completeUpdate()
                }
            }
            .addOnFailureListener {
                if (destroyed || request != actionRequest) return@addOnFailureListener
                checkingAction = false
                failed = true
            }
    }

    private fun invalidateAction() {
        actionRequest++
        checkingAction = false
    }

    private fun refresh() {
        if (isPreview || destroyed) return
        val request = ++stateRequest
        manager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (request == stateRequest) applySnapshot(info.phase(), info.installStatus())
            }
            .addOnFailureListener {
                if (request == stateRequest && !failed && phase != UpdatePhase.DOWNLOADED) {
                    phase = UpdatePhase.UNAVAILABLE
                }
            }
    }

    private fun startDownload(info: AppUpdateInfo) {
        try {
            val started = manager.startUpdateFlowForResult(
                info, launcher, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(),
            )
            if (started) offerDeferred = true else failed = true
        } catch (_: android.content.IntentSender.SendIntentException) {
            failed = true
        }
    }

    private fun completeUpdate() {
        installing = true
        manager.completeUpdate().addOnFailureListener {
            if (!destroyed) finishAttempt(true)
        }
    }

    private fun applySnapshot(next: UpdatePhase, status: Int) {
        if (next == UpdatePhase.DOWNLOADING) observedDownload = true
        when {
            status == InstallStatus.FAILED -> finishAttempt(true)
            status == InstallStatus.CANCELED || status == InstallStatus.INSTALLED -> finishAttempt(false)
            next == UpdatePhase.DOWNLOADED && !installing -> finishAttempt(false)
            requestedDownload && observedDownload &&
                (next == UpdatePhase.FLEXIBLE || next == UpdatePhase.STORE_ONLY) -> finishAttempt(true)
        }
        phase = next
    }

    private fun finishAttempt(attemptFailed: Boolean) {
        if (requestedDownload || installing) failed = attemptFailed
        requestedDownload = false
        observedDownload = false
        installing = false
    }

    private fun openPlayPage(): Boolean {
        val packageName = activity.packageName
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
                .setPackage("com.android.vending"))
            true
        } catch (_: ActivityNotFoundException) {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$packageName")))
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }

    private fun AppUpdateInfo.phase(): UpdatePhase = installationPhase(installStatus()) ?: when {
        updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE -> UpdatePhase.UNAVAILABLE
        isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> UpdatePhase.FLEXIBLE
        else -> UpdatePhase.STORE_ONLY
    }

    private fun installationPhase(status: Int): UpdatePhase? = when (status) {
        InstallStatus.DOWNLOADED -> UpdatePhase.DOWNLOADED
        InstallStatus.PENDING, InstallStatus.DOWNLOADING, InstallStatus.INSTALLING -> UpdatePhase.DOWNLOADING
        else -> null
    }

    private companion object {
        const val STATE_KEY = "play-update"
    }
}
