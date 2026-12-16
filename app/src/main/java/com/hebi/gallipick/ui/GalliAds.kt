package com.hebi.gallipick.ui

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.AgeRestrictedTreatment
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.ump.ConsentInformation
import com.google.android.ump.FormError
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.hebi.gallipick.R
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

private const val CLOUD_AD_ENTITLEMENT_REFRESH_MS = 5 * 60 * 1000L
private const val CLOUD_AD_ENTITLEMENT_RETRY_MS = 2_000L
private const val CLOUD_AD_ENTITLEMENT_FAST_RETRIES = 2
private val consentOperations = Mutex()
private val adsInitialization = Mutex()
private var familyAdsReady = false

// Only observe connectivity after a failure. Removing the placement or revoking
// permission cancels both the delay and any pending wait for a validated network.
@Composable
private fun AdRequestEffect(key: Any, enabled: Boolean, request: suspend () -> AdAttempt) {
    if (!enabled) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    var waiting by remember(key, lifecycle) { mutableStateOf(false) }
    val online by rememberUpdatedState(rememberCloudNetworkStatus(waiting).online)
    val currentRequest by rememberUpdatedState(request)
    LaunchedEffect(key, lifecycle) {
        runAdAttempts(awaitReady = { retry ->
            waiting = retry
            snapshotFlow { state == Lifecycle.State.RESUMED && (!retry || online) }.first { it }
            waiting = false
        }) { currentRequest() }
    }
}

internal data class GalliAdsSession(
    val configured: Boolean = false,
    val consentGranted: Boolean = false,
    val sdkReady: Boolean = false,
    val previewOnly: Boolean = false,
    val removal: AdRemovalStatus = AdRemovalStatus.NOT_PURCHASED,
    val privacyOptionsRequired: Boolean = false,
    val openPrivacyOptions: () -> Unit = {},
    val rewardedTestEnabled: Boolean = false,
    val entitlementUid: String? = null,
    val entitlementGeneration: Long = 0,
    val canRequestAdsNow: () -> Boolean = { false },
    val refreshVerification: () -> Unit = {},
)

/**
 * UMP is consulted each app launch. Ads and the GMA SDK remain disabled until
 * consent permits requests. This never reads or stores a substitute consent flag.
 */
@Composable
internal fun rememberGalliAdsSession(
    activity: Activity,
    cloudConnection: CloudAccountConnection?,
    planObservation: CloudAdPlanObservation?,
    billingScreenVisible: Boolean = false,
    underAgeOrUnknown: Boolean = true,
    ageScreenAnswered: Boolean = true,
): GalliAdsSession {
    val configured = remember(activity) {
        activity.resources.getBoolean(R.bool.gallipick_ads_enabled)
    }
    val previewOnly = remember(activity) {
        activity.resources.getBoolean(R.bool.gallipick_ads_preview)
    }
    val rewardedTestEnabled = remember(activity) {
        activity.resources.getBoolean(R.bool.gallipick_rewarded_ads_test)
    }
    val uid = cloudConnection?.session?.account?.collectAsStateWithLifecycle()?.value?.uid
    val accountStatus = cloudConnection?.session?.status?.collectAsStateWithLifecycle()?.value
    val accountGeneration = accountStatus?.generation ?: 0L
    var refreshRequest by remember(activity) { mutableIntStateOf(0) }
    val removal = if (accountStatus?.operation != null) AdRemovalStatus.VERIFYING else {
        rememberCloudAdRemovalStatus(
            cloudConnection,
            planObservation.takeUnless { rewardedTestEnabled },
            billingScreenVisible,
            refreshRequest,
            uid,
            accountGeneration,
        )
    }
    val consentRequest = remember(activity, underAgeOrUnknown, ageScreenAnswered, refreshRequest) { Any() }
    val currentConsentRequest by rememberUpdatedState(consentRequest)
    if (!configured || previewOnly || !ageScreenAnswered) {
        return GalliAdsSession(previewOnly = previewOnly, removal = removal)
    }
    val consentInformation = remember(activity) {
        UserMessagingPlatform.getConsentInformation(activity)
    }
    var canRequestAds by remember(consentRequest) { mutableStateOf(false) }
    var privacyRequired by remember(consentRequest) { mutableStateOf(false) }
    var initialized by remember(activity) { mutableStateOf(false) }
    var consentInfoUpdated by remember(consentRequest) { mutableStateOf(false) }
    var consentFormStarted by remember(consentRequest) { mutableStateOf(false) }
    var privacyFormShowing by remember(consentRequest) { mutableStateOf(false) }
    val consentScope = rememberCoroutineScope()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()

    fun isCurrentConsentRequest() = currentConsentRequest === consentRequest &&
        !activity.isDestroyed && !activity.isFinishing

    fun updateConsentStatus(allowAdRequests: Boolean = true) {
        canRequestAds = allowAdRequests && consentInformation.canRequestAds()
        privacyRequired = !underAgeOrUnknown && consentInformation.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    fun showConsentForm(privacyOptions: Boolean) {
        consentScope.launch {
            try {
                consentOperations.withLock {
                    if (!isCurrentConsentRequest() || !consentInfoUpdated) return@withLock
                    canRequestAds = false
                    suspendCoroutine<Unit> { completion ->
                        if (privacyOptions) {
                            UserMessagingPlatform.showPrivacyOptionsForm(activity) { completion.resume(Unit) }
                        } else {
                            UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { completion.resume(Unit) }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (isCurrentConsentRequest()) updateConsentStatus()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                canRequestAds = false
            } finally {
                if (privacyOptions) privacyFormShowing = false
            }
        }
    }

    // UMP also determines whether the privacy-options entry point is required.
    AdRequestEffect(consentRequest, !consentInfoUpdated) {
        try {
            // UMP shares one consent state. Finish an outstanding SDK operation before changing its age tag.
            consentOperations.withLock {
                if (!isCurrentConsentRequest()) return@withLock AdAttempt.STOP
                val result = suspendCoroutine<AdAttempt> { completion ->
                    consentInformation.requestConsentInfoUpdate(
                        activity,
                        ConsentRequestParameters.Builder().setTagForUnderAgeOfConsent(underAgeOrUnknown).build(),
                        { completion.resume(AdAttempt.DONE) },
                        { error ->
                            Log.w("GalliAds", "Consent update failed, code=${error.errorCode}")
                            val invalid = error.errorCode == FormError.ErrorCode.INVALID_OPERATION
                            completion.resume(if (invalid) AdAttempt.STOP else AdAttempt.RETRY)
                        },
                    )
                }
                currentCoroutineContext().ensureActive()
                if (result == AdAttempt.DONE && isCurrentConsentRequest()) {
                    updateConsentStatus(allowAdRequests = underAgeOrUnknown)
                    consentInfoUpdated = true
                }
                result
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            canRequestAds = false
            privacyRequired = false
            Log.w("GalliAds", "Consent update unavailable")
            AdAttempt.RETRY
        }
    }

    LaunchedEffect(consentRequest, consentInfoUpdated, removal, billingScreenVisible, lifecycleState) {
        if (!underAgeOrUnknown && consentInfoUpdated && !consentFormStarted && !billingScreenVisible &&
            lifecycleState == Lifecycle.State.RESUMED && removal == AdRemovalStatus.NOT_PURCHASED
        ) {
            consentFormStarted = true
            showConsentForm(privacyOptions = false)
        }
    }

    AdRequestEffect(consentRequest, canRequestAds && removal == AdRemovalStatus.NOT_PURCHASED && !initialized) {
        if (!isCurrentConsentRequest() || !canRequestAds) return@AdRequestEffect AdAttempt.STOP
        initialized = try {
            initializeFamilyAds(activity.applicationContext)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!initialized) Log.w("GalliAds", "SDK initialization unavailable")
        if (initialized) AdAttempt.DONE else AdAttempt.RETRY
    }

    return GalliAdsSession(
        configured = true,
        consentGranted = canRequestAds,
        sdkReady = initialized,
        removal = removal,
        privacyOptionsRequired = privacyRequired,
        rewardedTestEnabled = rewardedTestEnabled,
        entitlementUid = uid,
        entitlementGeneration = accountGeneration,
        canRequestAdsNow = { isCurrentConsentRequest() && consentInfoUpdated && canRequestAds &&
            removal == AdRemovalStatus.NOT_PURCHASED && !billingScreenVisible },
        refreshVerification = { refreshRequest++ },
        openPrivacyOptions = {
            if (isCurrentConsentRequest() && privacyRequired && !privacyFormShowing) {
                privacyFormShowing = true
                canRequestAds = false
                showConsentForm(privacyOptions = true)
            }
        },
    )
}

private suspend fun initializeFamilyAds(context: Context): Boolean = adsInitialization.withLock {
    if (familyAdsReady) return@withLock true
    familyAdsReady = withTimeoutOrNull(30_000) {
        withContext(Dispatchers.IO) {
            MobileAds.setRequestConfiguration(
                RequestConfiguration.Builder()
                    .setAgeRestrictedTreatment(AgeRestrictedTreatment.CHILD)
                    .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_G)
                    .setPublisherPrivacyPersonalizationState(
                        RequestConfiguration.PublisherPrivacyPersonalizationState.DISABLED,
                    )
                    .build(),
            )
            MobileAds.disableMediationAdapterInitialization(context)
            suspendCancellableCoroutine<Unit> { completion ->
                MobileAds.initialize(context) { completion.resume(Unit) }
            }
            // The SDK requires initialization before this opt-out. Load ads only after it succeeds.
            MobileAds.putPublisherFirstPartyIdEnabled(false)
        }
    } == true
    familyAdsReady
}

@Composable
internal fun rememberCloudAdRemovalStatus(
    connection: CloudAccountConnection?,
    planObservation: CloudAdPlanObservation?,
    billingScreenVisible: Boolean = false,
    refreshRequest: Int = 0,
    currentUid: String? = connection?.session?.account?.collectAsStateWithLifecycle()?.value?.uid,
    accountGeneration: Long = 0,
): AdRemovalStatus {
    if (connection == null) return AdRemovalStatus.NOT_PURCHASED
    val billing = connection.billing ?: return AdRemovalStatus.NOT_PURCHASED
    val uid = currentUid ?: return AdRemovalStatus.NOT_PURCHASED
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var lastObservation by remember(billing, uid, accountGeneration) { mutableStateOf<CloudAdPlanObservation?>(null) }
    var currentPlan by remember(billing, uid, accountGeneration) { mutableStateOf<CloudAdPlanObservation?>(null) }
    val currentAccountObservation = planObservation?.takeIf { it.uid == uid }
    val newObservation = currentAccountObservation?.takeIf { it != lastObservation }

    LaunchedEffect(lifecycle, billing, uid, accountGeneration, currentAccountObservation, billingScreenVisible, refreshRequest) {
        if (newObservation != null) {
            lastObservation = newObservation
            currentPlan = newObservation
        }
        if (billingScreenVisible) {
            // An earlier no-purchase result is stale once checkout can start.
            if (currentPlan?.removalFor(uid, System.currentTimeMillis()) == AdRemovalStatus.NOT_PURCHASED) {
                currentPlan = null
            }
            return@LaunchedEffect
        }

        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // A purchase on another device may have changed the account while we were away.
            if (currentPlan?.removalFor(uid, System.currentTimeMillis()) == AdRemovalStatus.NOT_PURCHASED) {
                currentPlan = null
            }
            var recoverPurchase = true
            var retries = 0
            while (true) {
                val beforeRequest = System.currentTimeMillis()
                val needsRecheck = currentPlan?.removalFor(uid, beforeRequest) == AdRemovalStatus.VERIFYING
                if (needsRecheck) currentPlan = null
                val plan = try {
                    billing.open(uid).use { session ->
                        loadCloudAdPlan(session, recoverPurchase || needsRecheck, beforeRequest)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                val observation = plan?.let { CloudAdPlanObservation(uid, it) }
                currentPlan = observation
                val now = System.currentTimeMillis()
                val status = observation?.removalFor(uid, now) ?: AdRemovalStatus.VERIFYING
                recoverPurchase = status == AdRemovalStatus.VERIFYING
                if (recoverPurchase && retries < CLOUD_AD_ENTITLEMENT_FAST_RETRIES) {
                    retries++
                    delay(CLOUD_AD_ENTITLEMENT_RETRY_MS * retries)
                } else {
                    val expiresAt = plan?.verifiedAdRemovalExpiry(now)
                    delay(expiresAt?.let { minOf(it - now, CLOUD_AD_ENTITLEMENT_REFRESH_MS) }
                        ?: CLOUD_AD_ENTITLEMENT_REFRESH_MS)
                    retries = 0
                }
            }
        }
    }
    return (newObservation ?: currentPlan)?.removalFor(uid, System.currentTimeMillis()) ?: AdRemovalStatus.VERIFYING
}

@Composable
internal fun GalliBottomAdPreview() {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        GalliAdPreviewSlot("ad-preview-bottom", 40.dp, Modifier.widthIn(max = 600.dp))
    }
}

@Composable
internal fun GalliOpeningAdPreview(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("광고 미리보기") },
        text = { GalliAdPreviewSlot("ad-preview-startup", 112.dp) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("계속") } },
        containerColor = AppSurface,
    )
}

@Composable
internal fun GalliExitConfirmation(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("종료하시겠습니까?") },
        text = { GalliAdPreviewSlot("ad-preview-exit", 64.dp) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소", color = Muted) } },
        confirmButton = { TextButton(onClick = onConfirm) { Text("종료") } },
        containerColor = AppSurface,
    )
}

@Composable
private fun GalliAdPreviewSlot(tag: String, minHeight: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().heightIn(min = minHeight).galliCardSurface(Panel, 8.dp)
            .testTag(tag).padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("광고 영역", color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun GalliHomeBanner(
    activity: Activity,
    session: GalliAdsSession,
) {
    val isPreview = LocalInspectionMode.current
    val policy = GalliAdEligibility(
        configured = session.configured,
        consentGranted = session.consentGranted,
        sdkReady = session.sdkReady,
        removal = session.removal,
        previewOnly = session.previewOnly,
    )
    if (isPreview || !canDisplayGalliAd(GalliAdPlacement.HOME_BANNER, policy)) return

    if (session.previewOnly) {
        HomeBannerFrame {
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).galliCardSurface(Panel).padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("광고", style = MaterialTheme.typography.labelMedium, color = Muted)
            }
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val bannerWidth = maxWidth.value.toInt().coerceAtMost(600)
        if (bannerWidth < 320) return@BoxWithConstraints

        val unitId = activity.getString(R.string.gallipick_admob_banner_unit_id)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val adView = remember(activity, unitId, bannerWidth, lifecycle) {
            AdView(activity).apply {
                adUnitId = unitId
                setAdSize(AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, bannerWidth))
            }
        }
        var loaded by remember(adView) { mutableStateOf(false) }
        val canRequestAdsNow by rememberUpdatedState(session.canRequestAdsNow)
        AdRequestEffect(adView, !loaded) {
            if (!canRequestAdsNow()) return@AdRequestEffect AdAttempt.STOP
            suspendCancellableCoroutine { result ->
                adView.adListener = object : AdListener() {
                    override fun onAdLoaded() {
                        if (!result.isActive) return
                        if (canRequestAdsNow()) loaded = true
                        result.resume(AdAttempt.DONE)
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        if (!result.isActive) return
                        Log.w("GalliAds", "Initial banner failed, code=${error.code}")
                        val retry = error.code != AdRequest.ERROR_CODE_INVALID_REQUEST && canRequestAdsNow()
                        result.resume(if (retry) AdAttempt.RETRY else AdAttempt.STOP)
                    }
                }
                try {
                    adView.loadAd(AdRequest.Builder().build())
                } catch (_: IllegalStateException) {
                    Log.w("GalliAds", "Banner unavailable")
                    if (result.isActive) result.resume(AdAttempt.STOP)
                }
            }
        }
        DisposableEffect(adView, lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> if (canRequestAdsNow()) adView.resume()
                    Lifecycle.Event.ON_PAUSE -> adView.pause()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                adView.adListener = object : AdListener() {}
                adView.destroy()
            }
        }
        // Keep a loaded banner attached so the SDK can recover on its next refresh.
        if (loaded) {
            HomeBannerFrame(Modifier.testTag("home-admob-banner")) {
                AndroidView(
                    factory = { adView },
                    modifier = Modifier.wrapContentSize(),
                )
            }
        }
    }
}

@Composable
private fun HomeBannerFrame(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().background(AppSurface).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalDivider(color = Line)
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            content()
        }
        HorizontalDivider(color = Line)
    }
}
