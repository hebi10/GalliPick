package com.hebi.gallipick

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hebi.gallipick.ui.AdRemovalStatus
import com.hebi.gallipick.ui.AdvertisingAgeDialog
import com.hebi.gallipick.ui.CloudAccountCard
import com.hebi.gallipick.ui.CloudAccountSettings
import com.hebi.gallipick.ui.CloudAdPlanObservation
import com.hebi.gallipick.ui.CloudRoute
import com.hebi.gallipick.ui.SecretCloudSection
import com.hebi.gallipick.ui.CloudAutoBackupSection
import com.hebi.gallipick.ui.CloudBackupSection
import com.hebi.gallipick.ui.CloudBillingSection
import com.hebi.gallipick.ui.CloudFileRestoreViewModel
import com.hebi.gallipick.ui.CloudLibrarySection
import com.hebi.gallipick.ui.CloudSpaceSection
import com.hebi.gallipick.ui.canReviewCloudSpace
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudRestoreStore
import com.hebi.gallipick.data.cloud.CloudSpaceAnalysis
import com.hebi.gallipick.data.cloud.CloudSpaceBackupProof
import com.hebi.gallipick.domain.AdvertisingAge
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.ui.GalliHomeBanner
import com.hebi.gallipick.ui.rememberGalliAdsSession
import com.hebi.gallipick.ui.GalliPickApp
import com.hebi.gallipick.ui.GalliPickTheme
import com.hebi.gallipick.ui.LocalCloudManualUpload
import com.hebi.gallipick.ui.rememberCloudManualUpload
import com.hebi.gallipick.ui.TrashReviewDialog
import com.hebi.gallipick.update.LocalPlayUpdates
import com.hebi.gallipick.update.PlayUpdates

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val fileRestore: CloudFileRestoreViewModel by viewModels()
    private val mediaPermissionPreferences by lazy { getSharedPreferences("media_permission", MODE_PRIVATE) }
    private val appSettings by lazy { AppSettings(applicationContext) }
    private var mediaPermissionSettingsRequired by mutableStateOf(false)
    private var requestingMediaPermissions by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val updates = PlayUpdates(this)
        lifecycle.addObserver(updates)
        enableEdgeToEdge()
        val cloudAccount = (application as GalliPickApplication).cloudAccount
        val adsEnabled = resources.getBoolean(R.bool.gallipick_ads_enabled)
        val adRemovalSalesEnabled = resources.getBoolean(R.bool.gallipick_ad_removal_sales_enabled)
        val isDebuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        setContent {
          val uiState by vm.ui.collectAsState()
          var cloudAdPlan by remember { mutableStateOf<CloudAdPlanObservation?>(null) }
          var billingScreenVisible by remember { mutableStateOf(false) }
          var advertisingAge by remember { mutableStateOf(appSettings.loadAdvertisingAge()) }
          var showAdvertisingAge by remember { mutableStateOf(false) }
          val adsSession = rememberGalliAdsSession(
              this@MainActivity, cloudAccount, cloudAdPlan, billingScreenVisible,
              underAgeOrUnknown = advertisingAge != AdvertisingAge.ADULT,
              ageScreenAnswered = uiState.hasReviewedMedia && advertisingAge != null,
          )
          fun saveAdvertisingAge(age: AdvertisingAge) {
              appSettings.saveAdvertisingAge(age)
              advertisingAge = age
              showAdvertisingAge = false
          }
          val useDarkTheme = uiState.themeMode.isDark(isSystemInDarkTheme())
          val view = LocalView.current
          SideEffect {
              WindowCompat.getInsetsController(window, view).apply {
                  isAppearanceLightStatusBars = !useDarkTheme
                  isAppearanceLightNavigationBars = !useDarkTheme
              }
          }
          GalliPickTheme(themeMode = uiState.themeMode) {
            val trashReview = vm.trashReview
            val pending by trashReview.pending.collectAsState()
            val operationResult by trashReview.result.collectAsState()
            val catalogReady by vm.repository.catalogReady.collectAsState()
            val isResumed = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
            LaunchedEffect(Unit) { trashReview.resumeVerification() }
            LaunchedEffect(Unit) { CloudRestoreStore(applicationContext).recoverIncomplete() }
            LaunchedEffect(catalogReady) {
                if (!catalogReady) trashReview.invalidateReview()
            }
            LaunchedEffect(uiState.selected) { trashReview.onSelectionChanged(uiState.selected) }
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_PAUSE) trashReview.invalidateReview()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                requestingMediaPermissions = false
                if (result.keys.any { it != Manifest.permission.ACCESS_MEDIA_LOCATION }) {
                    mediaPermissionPreferences.edit().putBoolean("requested", true).apply()
                }
                refreshMediaAccess()
            }
            fun requestMediaPermission() {
                requestingMediaPermissions = true
                permissionLauncher.launch(requiredPermissions())
            }
            val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
                trashReview.onApprovalResult(result.resultCode == Activity.RESULT_OK)
            }

            val analysis = remember(vm.repository) { CloudSpaceAnalysis(applicationContext, vm.repository) }
            fun reviewDeviceCopies(
                items: List<MediaItem>, uid: String, namespace: CloudBackupNamespace, requireFullAccess: Boolean,
            ) {
                val backup = cloudAccount?.backup
                if (cloudAccount == null || backup == null) {
                    vm.showMessage("클라우드 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다.")
                    return
                }
                val session = cloudAccount.session
                val generation = session.status.value.generation
                val revision = backup.catalogRevision.value
                trashReview.review(items, restore = false, isResumed = isResumed,
                    cloudCopy = CloudDeviceCopyCheck(
                        verify = { item -> backup.verifyCloudCopyForDeviceRemoval(item, uid, namespace, analysis) },
                        isCurrent = {
                            val access = vm.ui.value.access
                            val status = session.status.value
                            access != MediaAccess.NONE &&
                                (!requireFullAccess || (access == MediaAccess.FULL && cloudAccount.canReviewCloudSpace(uid))) &&
                                status.operation == null && status.generation == generation &&
                                session.account.value?.uid == uid && cloudAccount.backup === backup &&
                                backup.accessFor(uid)?.namespace == namespace && backup.catalogRevision.value == revision
                        },
                    ))
            }
            val keepOnlyCloud: ((MediaItem, String, CloudBackupNamespace) -> Unit)? =
                if (cloudAccount == null) null else { item, uid, namespace ->
                    reviewDeviceCopies(listOf(item), uid, namespace, requireFullAccess = false)
                }

            val manualUpload = rememberCloudManualUpload(this@MainActivity)
            val cloudUid = cloudAccount?.session?.account?.collectAsState()?.value?.uid
            val restore = fileRestore.restore
            LaunchedEffect(cloudUid) {
                manualUpload.clearForOtherAccount(cloudUid)
                restore.clearForOtherAccount(cloudUid)
            }
            val activityState by lifecycle.currentStateFlow.collectAsState()
            LaunchedEffect(restore.state, activityState, cloudUid) {
                if (!isResumed()) return@LaunchedEffect
                val result = restore.consumeResult(cloudAccount?.session?.account?.value?.uid) ?: return@LaunchedEffect
                if (result.saved) vm.refresh()
                result.message?.let(vm::showMessage)
            }
            val deviceCopyReview = manualUpload.pendingDeviceCopyReview
            LaunchedEffect(deviceCopyReview, activityState, cloudUid, catalogReady,
                uiState.catalogReady, uiState.catalogError, uiState.loading, uiState.access) {
                val request = deviceCopyReview ?: return@LaunchedEffect
                if (!isResumed()) return@LaunchedEffect
                val currentUid = cloudAccount?.session?.account?.value?.uid
                if (request.owner.uid != currentUid) {
                    manualUpload.clearForOtherAccount(currentUid)
                    return@LaunchedEffect
                }
                val current = vm.ui.value
                val hasAccess = current.access != MediaAccess.NONE && current.catalogError == null
                val ready = current.catalogReady && vm.repository.catalogReady.value && !current.loading
                if (hasAccess && !ready) return@LaunchedEffect
                if (!manualUpload.consumeDeviceCopyReview(request)) return@LaunchedEffect
                if (hasAccess && keepOnlyCloud != null) {
                    keepOnlyCloud(request.item, request.owner.uid, request.owner.namespace)
                } else {
                    vm.showMessage("휴대폰 원본을 확인하지 못했습니다. 기기 사본을 유지했습니다.")
                }
            }
            CompositionLocalProvider(LocalCloudManualUpload provides manualUpload, LocalPlayUpdates provides updates) {
                GalliPickApp(
                    vm = vm,
                    onRequestPermission = ::requestMediaPermission,
                    onOpenSettings = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
                    mediaPermissionSettingsRequired = mediaPermissionSettingsRequired,
                    onTrash = { trashReview.review(it, restore = false, isResumed = isResumed) },
                    onKeepOnlyCloud = keepOnlyCloud,
                    onOpenMedia = { item ->
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(Uri.parse(item.uri), item.mimeType)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        } catch (_: Exception) { vm.showMessage("이 파일을 열 수 있는 앱이 없거나 파일 접근 권한이 없습니다.") }
                    },
                    onRestore = { trashReview.review(it, restore = true, isResumed = isResumed) },
                    result = operationResult,
                    onDismissResult = trashReview::dismissResult,
                    cloudConnection = cloudAccount,
                    cloudContent = if (cloudAccount != null) {
                        { route, goHome ->
                            when (route) {
                                CloudRoute.OVERVIEW ->
                                    CloudAccountCard { CloudAccountSettings(cloudAccount, this@MainActivity) }
                                CloudRoute.ACCOUNT_MANAGEMENT -> Unit
                                CloudRoute.BILLING_SIGN_IN ->
                                    CloudAccountCard { CloudAccountSettings(cloudAccount, this@MainActivity, forAdRemoval = true) }
                                CloudRoute.LIBRARY ->
                                    CloudLibrarySection(cloudAccount, onRestored = { vm.refresh() }) { uri, mimeType ->
                                        try {
                                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(uri, mimeType)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            })
                                        } catch (_: Exception) { vm.showMessage("복원한 파일을 열 수 있는 앱이 없습니다.") }
                                    }
                                CloudRoute.BACKUP ->
                                    CloudBackupSection(cloudAccount, uiState, cloudOnlyAvailable = keepOnlyCloud != null) {
                                        permissionLauncher.launch(requiredPermissions())
                                    }
                                CloudRoute.SECRET -> SecretCloudSection(cloudAccount, uiState, onRestored = vm::refresh) {
                                    permissionLauncher.launch(requiredPermissions())
                                }
                                CloudRoute.AUTO_BACKUP ->
                                    CloudAutoBackupSection(cloudAccount, uiState) {
                                        permissionLauncher.launch(requiredPermissions())
                                    }
                                CloudRoute.SPACE ->
                                    cloudAccount.backup?.let { backup ->
                                        CloudSpaceSection(cloudAccount, uiState, vm.repository,
                                            onReview = { items, uid, namespace ->
                                                reviewDeviceCopies(items, uid, namespace, requireFullAccess = true)
                                            },
                                        ) { uid ->
                                            backup.listOriginals(uid).map {
                                                CloudSpaceBackupProof(it.sizeBytes, it.sha256)
                                            }.toSet()
                                        }
                                    }
                                CloudRoute.BILLING -> CloudBillingSection(
                                    cloudAccount, this@MainActivity, onGoHome = goHome,
                                    adRemovalSalesEnabled = adRemovalSalesEnabled,
                                ) { uid, plan ->
                                    cloudAdPlan = CloudAdPlanObservation(uid, plan)
                                }
                            }
                        }
                    } else null,
                    homeBanner = {
                        if (uiState.hasReviewedMedia && adsEnabled && advertisingAge == null && adsSession.removal == AdRemovalStatus.NOT_PURCHASED &&
                            !requestingMediaPermissions && pending == null
                        ) {
                            LaunchedEffect(Unit) { showAdvertisingAge = true }
                        }
                        if (uiState.hasReviewedMedia) GalliHomeBanner(this@MainActivity, adsSession)
                    },
                    refreshCloudAccessInAppUi = false,
                    adRemovalSalesEnabled = adRemovalSalesEnabled,
                    adRemoval = adsSession.removal,
                    adPreviewEnabled = uiState.hasReviewedMedia && isDebuggable && adsSession.previewOnly,
                    onConfirmExit = { finish() },
                    onBillingScreenVisible = { billingScreenVisible = it },
                    adsPrivacyOptionsRequired = adsSession.privacyOptionsRequired,
                    onAdsPrivacyOptions = adsSession.openPrivacyOptions,
                    onChangeAdvertisingAge = if (adsEnabled) {
                        { showAdvertisingAge = true }
                    } else null,
                    rewardedAds = adsSession,
                    cleanupApprovalPending = pending != null,
                    canInterruptHome = {
                        !showAdvertisingAge && !requestingMediaPermissions && !trashReview.hasActiveWork &&
                            !manualUpload.hasActiveUpload && restore.state?.saving != true &&
                            manualUpload.pendingDeviceCopyReview == null
                    },
                )
            }

            if (showAdvertisingAge) {
                AdvertisingAgeDialog(
                    onAnswer = ::saveAdvertisingAge,
                    onDismiss = {
                        if (advertisingAge == null) saveAdvertisingAge(AdvertisingAge.UNKNOWN)
                        else showAdvertisingAge = false
                    },
                )
            }

            pending?.let { request ->
                TrashReviewDialog(
                    moving = request.items, kept = request.kept, restore = request.restore, excluded = request.excluded,
                    groupCount = request.safetyGroups.size + request.similarSafetyGroups.size,
                    onDismiss = trashReview::dismissReview,
                    onRemove = if (request.restore || request.cloudCopy != null) null else trashReview::removeCandidate,
                    onProceed = {
                        trashReview.proceed(isResumed) { items, restore ->
                            val sender = MediaStore.createTrashRequest(contentResolver, items.map { Uri.parse(it.uri) }, !restore)
                            trashLauncher.launch(IntentSenderRequest.Builder(sender.intentSender).build())
                        }
                    },
                )
            }
          }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMediaAccess()
    }

    override fun onDestroy() {
        if (isFinishing) (application as GalliPickApplication).cloudAccount?.storageUsage?.endAppSession()
        super.onDestroy()
    }

    private fun refreshMediaAccess() {
        val access = mediaAccess()
        val canReselectPhotos = Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        mediaPermissionSettingsRequired = access != MediaAccess.FULL && !canReselectPhotos &&
            mediaPermissionPreferences.getBoolean("requested", false) &&
            requiredPermissions().filterNot {
                it == Manifest.permission.ACCESS_MEDIA_LOCATION ||
                    it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED || granted(it)
            }
                .none { shouldShowRequestPermissionRationale(it) }
        vm.setAccess(access)
        vm.refresh()
    }

    private fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.ACCESS_MEDIA_LOCATION)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    private fun mediaAccess(): MediaAccess = when {
        Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO) -> MediaAccess.FULL
        Build.VERSION.SDK_INT >= 33 && (granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO)) -> MediaAccess.PARTIAL
        Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
        Build.VERSION.SDK_INT < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> MediaAccess.FULL
        else -> MediaAccess.NONE
    }
}
