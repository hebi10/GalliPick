package com.hebi.gallipick.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.hebi.gallipick.R
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountStatus
import com.hebi.gallipick.data.cloud.SupportSender
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudBillingException
import com.hebi.gallipick.data.cloud.CloudBillingNotice
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingProduct
import com.hebi.gallipick.data.cloud.CloudBillingReplacementOffer
import com.hebi.gallipick.data.cloud.CloudBillingSession
import com.hebi.gallipick.data.cloud.CloudBillingSnapshot
import com.hebi.gallipick.data.cloud.CloudBillingUpdate
import com.hebi.gallipick.data.cloud.activeCloudProductId
import com.hebi.gallipick.data.cloud.activeStandaloneAdFreeProductId
import com.hebi.gallipick.data.cloud.confirmedReplacement
import com.hebi.gallipick.data.cloud.hasServerSubscription
import com.hebi.gallipick.data.cloud.isAvailableForNewCheckout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun CloudBillingSection(
    connection: CloudAccountConnection,
    activity: Activity,
    onGoHome: (() -> Unit)? = null,
    adRemovalSalesEnabled: Boolean = false,
    onPlanUpdated: (String, CloudBillingPlan) -> Unit,
) {
    val billing = connection.billing ?: return
    val account by connection.session.account.collectAsStateWithLifecycle()
    val accountStatus by connection.session.status.collectAsStateWithLifecycle()
    val accountScope = LocalLifecycleOwner.current.lifecycleScope
    val changeAccount = LocalCheckoutAccountChange.current ?: connection::chooseAccount
    val chooseAccount: () -> Unit = { accountScope.launch { changeAccount(activity) } }
    val currentAccount = account
    if (currentAccount == null) {
        CloudBillingSignIn(accountStatus, adRemovalSalesEnabled, chooseAccount, connection.support)
        return
    }
    val uid = currentAccount.uid
    key(uid) {
        val selectedProduct = rememberSaveable { mutableStateOf<String?>(null) }
        val pendingReplacementTarget = rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
        val billingSession = remember(billing, uid) { billing.open(uid) }
        DisposableEffect(billingSession) { onDispose(billingSession::close) }
        val goHomeForAccount: (() -> Unit)? = onGoHome?.let { goHome ->
            { if (connection.session.account.value?.uid == uid) goHome() }
        }
        key(billingSession) {
            CloudBillingControls(
                billingSession, activity, goHomeForAccount, selectedProduct, pendingReplacementTarget,
                accountStatus, currentAccount.transferAccountLabel, chooseAccount, connection.usesProductionBackupPlan,
                adRemovalSalesEnabled, connection.support,
            ) { plan ->
                if (connection.session.account.value?.uid == uid) onPlanUpdated(uid, plan)
            }
        }
    }
}

@Composable
private fun CloudBillingSignIn(
    status: CloudAccountStatus,
    adRemovalSalesEnabled: Boolean,
    onChooseAccount: () -> Unit,
    support: SupportSender?,
) {
    val signingIn = status.operation != null
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(top = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CloudStatusMessage("구독하려면 Google 계정으로 로그인해 주세요.")
            status.displayText(signedIn = false)?.let { CloudStatusMessage(it) }
            BillingPlanPicker(
                emptyList(), selectedProductId = null, unavailableLabel = "로그인 필요",
                showAdRemovalPlans = adRemovalSalesEnabled, onSelect = {},
            )
            BillingSupportAction(support)
        }
        BillingCheckoutFooter(
            label = if (signingIn) "Google 계정 확인 중" else "Google로 로그인",
            enabled = !signingIn,
            onAction = onChooseAccount,
        )
    }
}

@Composable
private fun CloudBillingControls(
    session: CloudBillingSession,
    activity: Activity,
    onGoHome: (() -> Unit)?,
    selectedProduct: MutableState<String?>,
    pendingReplacementTarget: MutableState<Pair<String, String>?>,
    accountStatus: CloudAccountStatus,
    accountLabel: String,
    onChooseAccount: () -> Unit,
    requiresCloudCheckoutPermission: Boolean,
    adRemovalSalesEnabled: Boolean,
    support: SupportSender?,
    onPlanUpdated: (CloudBillingPlan) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<CloudBillingSnapshot?>(null) }
    var busy by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<CloudBillingNotice?>(null) }
    var confirmation by remember { mutableStateOf<CloudBillingOffer?>(null) }
    var replacementConfirmation by remember { mutableStateOf<CloudBillingReplacementOffer?>(null) }
    var refreshAfterManagement by remember { mutableStateOf(false) }
    var checkingPayment by remember { mutableStateOf(false) }
    var selectedProductId by selectedProduct
    var pendingReplacement by pendingReplacementTarget
    var replacementChoice by remember { mutableStateOf<CloudBillingReplacementOffer?>(null) }
    val accountChanging = accountStatus.operation != null
    val screenBusy = busy || accountChanging

    fun replacementStatus(plan: CloudBillingPlan?): CloudBillingNotice? {
        val (productId, basePlanId) = pendingReplacement ?: return null
        val confirmed = plan?.confirmedReplacement(productId, basePlanId, System.currentTimeMillis())
        if (confirmed != null) pendingReplacement = null
        return confirmed ?: CloudBillingNotice.PENDING
    }

    suspend fun refresh(checkoutNotice: CloudBillingNotice? = null) {
        val waitingForPurchase = pendingReplacement != null || notice.awaitingPurchaseConfirmation()
        busy = true
        checkingPayment = waitingForPurchase
        notice = null
        snapshot = snapshot?.copy(offers = emptyList(), replacementOffers = emptyList())
        try {
            val refreshed = session.load()
            snapshot = refreshed
            notice = refreshed.notice.takeIf { it.canChangeAccount() }
                ?: replacementStatus(refreshed.plan) ?: refreshed.notice ?: checkoutNotice
            if (notice == null && waitingForPurchase && refreshed.plan.enabled) {
                notice = if (refreshed.plan.verifiedAdFree()) CloudBillingNotice.VERIFIED else CloudBillingNotice.NO_PURCHASE
            }
            onPlanUpdated(refreshed.plan)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val failure = error.billingNotice()
            notice = failure.takeIf { it.canChangeAccount() }
                ?: replacementStatus(null) ?: failure.preservePending(wasWaiting = waitingForPurchase)
        } finally {
            busy = false
            checkingPayment = false
        }
    }

    fun requestRefresh() {
        if (busy || accountChanging) return
        busy = true
        scope.launch { refresh() }
    }

    fun runBilling(
        fromCheckout: Boolean = false,
        replacementTarget: CloudBillingProduct? = null,
        operation: suspend () -> CloudBillingUpdate,
    ) {
        if (busy || accountChanging) return
        val waitingForPurchase = pendingReplacement != null || notice.awaitingPurchaseConfirmation()
        busy = true
        checkingPayment = fromCheckout || waitingForPurchase
        notice = null
        scope.launch {
            try {
                val update = operation()
                if (fromCheckout && (update.notice == CloudBillingNotice.CANCELLED ||
                        update.notice == CloudBillingNotice.PRICE_CHANGED)) {
                    refresh(checkoutNotice = update.notice)
                    return@launch
                }
                update.plan?.let { plan ->
                    snapshot = CloudBillingSnapshot(plan, emptyList(), autoRenewing = update.autoRenewing)
                    onPlanUpdated(plan)
                }
                if (replacementTarget != null && update.notice.awaitingPurchaseConfirmation()) {
                    pendingReplacement = replacementTarget.productId to replacementTarget.basePlanId
                }
                notice = update.notice.takeIf { it.canChangeAccount() }
                    ?: replacementStatus(update.plan) ?: update.notice
                if (update.notice == CloudBillingNotice.VERIFIED || update.notice == CloudBillingNotice.NO_PURCHASE) {
                    refresh(checkoutNotice = notice)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failure = error.billingNotice()
                notice = failure.takeIf { it.canChangeAccount() }
                    ?: replacementStatus(null) ?: failure.preservePending(wasWaiting = waitingForPurchase)
            } finally {
                busy = false
                checkingPayment = false
            }
        }
    }

    LaunchedEffect(session) {
        refresh()
        session.purchaseUpdates.collect {
            snapshotFlow { busy }.first { !it }
            refresh()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (refreshAfterManagement) {
            refreshAfterManagement = false
            requestRefresh()
        } else if (!notice.canChangeAccount() && (pendingReplacement != null || notice.awaitingPurchaseConfirmation())) {
            runBilling {
                val update = session.recover()
                if (update.notice == CloudBillingNotice.NO_PURCHASE) update.copy(notice = CloudBillingNotice.PENDING)
                else update
            }
        }
    }
    if (busy && snapshot == null && !checkingPayment && pendingReplacement == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = "구독 정보 확인 중"
                    liveRegion = LiveRegionMode.Polite
                },
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = Primary)
                Text("로딩 중", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        return
    }
    val plan = snapshot?.plan
    val nowMillis = System.currentTimeMillis()
    val verifiedCloudProductId = plan?.activeCloudProductId(nowMillis)
    val verifiedStandaloneProductId = plan?.activeStandaloneAdFreeProductId(nowMillis)
    val verifiedProductId = verifiedCloudProductId ?: verifiedStandaloneProductId
    val purchaseConfirmed = verifiedProductId != null && notice == CloudBillingNotice.VERIFIED
    val waitingForPurchase = pendingReplacement != null || notice.awaitingPurchaseConfirmation()
    val accountMismatch = notice.hasAccountMismatch()
    val accountBlocked = notice.canChangeAccount()
    val showPlanPicker = !checkingPayment && !waitingForPurchase && !accountMismatch &&
        plan?.hasServerSubscription != true && verifiedProductId == null
    val cloudCheckoutAllowed = !requiresCloudCheckoutPermission || plan?.cloudCheckoutAllowed == true
    val priceCheckFailed = notice == CloudBillingNotice.FAILED || notice == CloudBillingNotice.UNAVAILABLE
    val cloudRestricted = plan?.enabled == true && !cloudCheckoutAllowed
    val visibleOffers = if (showPlanPicker && !screenBusy && !accountBlocked && !priceCheckFailed && plan?.enabled == true) {
        snapshot?.offers.orEmpty().filter {
            it.product in plan.products && it.product.isAvailableForNewCheckout(adRemovalSalesEnabled) &&
                (it.product.isStandaloneAdFree || cloudCheckoutAllowed)
        }
    } else emptyList()
    val selectedOffer = visibleOffers.firstOrNull { it.product.selectionId == selectedProductId }
    val replacementOffers = if (!screenBusy && !waitingForPurchase && !accountBlocked && !priceCheckFailed &&
        verifiedProductId != null && plan?.scheduledReplacement == null
    ) snapshot?.replacementOffers.orEmpty().filter {
        it.target.product.isAvailableForNewCheckout(adRemovalSalesEnabled)
    } else emptyList()
    val selectedReplacement = replacementOffers.firstOrNull {
        it.current == replacementChoice?.current && it.target.product == replacementChoice?.target?.product
    }
    LaunchedEffect(screenBusy, selectedOffer) {
        if (!screenBusy && selectedOffer == null) selectedProductId = null
    }
    LaunchedEffect(screenBusy, selectedReplacement) {
        if (!screenBusy && selectedReplacement == null) replacementChoice = null
    }
    var managementFailed by remember(verifiedProductId) { mutableStateOf(false) }
    val recover = { runBilling { session.recover() } }
    val refreshPlans: () -> Unit = {
        if (!busy && !accountChanging) {
            managementFailed = false
            requestRefresh()
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(top = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (purchaseConfirmed && !screenBusy) {
                CloudAccountCard {
                    Row(
                        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CloudFeatureIcon(Icons.Outlined.CheckCircle)
                        BillingHeading(if (verifiedCloudProductId != null && plan?.backupAvailable == true)
                            "클라우드 구독이 활성화됐어요" else "광고가 제거됐어요")
                    }
                    onGoHome?.let { CloudPrimaryAction("홈으로", it) }
                }
            }

            if (!accountBlocked && plan?.manualGrantKind != null &&
                plan.manualGrantExpiresAtMs?.let { it > nowMillis } == true) {
                CloudAccountCard {
                    BillingHeading("관리자 지급 이용권")
                    val manualLabel = when (plan.manualGrantKind) {
                        "CLOUD_10GB" -> "Cloud 10 GB"
                        "CLOUD_50GB" -> "Cloud 50 GB"
                        "CLOUD_100GB" -> "Cloud 100 GB"
                        "AD_FREE" -> "광고 제거"
                        else -> "이용권"
                    }
                    CloudStatusMessage(manualLabel + " · " +
                        billingDateLabel(checkNotNull(plan.manualGrantExpiresAtMs)) + "까지 적용")
                    CloudStatusMessage("관리자가 별도로 지급한 무상 이용권입니다. Google Play 정기 결제나 자동 갱신과는 관계없습니다.")
                }
            }

            if (showPlanPicker) {
                val message = when {
                    accountChanging -> "Google 계정을 확인하는 중입니다."
                    screenBusy -> "Google Play 요금제와 가격을 확인하는 중입니다."
                    accountBlocked || priceCheckFailed -> notice?.displayText()
                    plan?.enabled != true -> "현재 구독을 확인할 수 없습니다. 구독 정보를 새로고침해 주세요."
                    cloudRestricted -> "이 계정은 클라우드 신규 구독을 신청할 수 없습니다."
                    visibleOffers.none { !it.product.isStandaloneAdFree } ->
                        "Google Play에서 현재 제공하는 클라우드 요금제가 없습니다."
                    else -> notice?.displayText()
                }
                message?.let { CloudStatusMessage(it) }
                if (!screenBusy && (accountBlocked || cloudRestricted && !priceCheckFailed)) {
                    BillingAccountAction(accountStatus, onChooseAccount)
                } else if (!screenBusy && priceCheckFailed) {
                    ActionButton("요금제 다시 확인", refreshPlans, Modifier.fillMaxWidth(), icon = Icons.Outlined.Refresh)
                }
                val unavailableLabel = when {
                    screenBusy -> "조회 중"
                    accountBlocked -> "계정 확인"
                    priceCheckFailed || plan?.enabled != true -> "확인 필요"
                    else -> "판매 없음"
                }
                BillingPlanPicker(
                    visibleOffers,
                    selectedOffer?.product?.selectionId,
                    unavailableLabel = unavailableLabel,
                    showAdRemovalPlans = adRemovalSalesEnabled,
                    cloudUnavailableLabel = "신청 제한".takeIf { cloudRestricted && !screenBusy && !priceCheckFailed && !accountBlocked }
                        ?: unavailableLabel,
                    onSelect = { selectedProductId = it },
                )
            } else {
                CloudAccountCard {
                    when {
                        accountBlocked -> {
                            BillingHeading("결제 계정을 확인해 주세요")
                            CloudStatusMessage(checkNotNull(notice).displayText())
                            Text("현재 연결된 계정 · $accountLabel", style = MaterialTheme.typography.bodyMedium)
                            BillingAccountAction(accountStatus, onChooseAccount)
                        }
                        busy -> {
                            BillingHeading(if (checkingPayment) "결제 확인 중" else "구독 정보")
                            CloudStatusMessage("구독 정보를 확인하는 중입니다.")
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary, trackColor = Panel)
                        }
                        waitingForPurchase -> {
                            BillingHeading("결제 확인을 기다리고 있어요")
                            CloudStatusMessage("Google Play에서 결제 내역을 확인 중입니다. 확인이 끝나면 구독 상태가 갱신됩니다.")
                            CloudPrimaryAction("결제 상태 확인", ::requestRefresh)
                        }
                        verifiedCloudProductId != null -> {
                            BillingPlanDetails(checkNotNull(plan), snapshot?.autoRenewing)
                            if (!purchaseConfirmed) notice?.let { CloudStatusMessage(it.displayText()) }
                        }
                        verifiedStandaloneProductId != null -> {
                            BillingHeading("내 구독")
                            Text(
                                billingTermLabel("광고 제거", plan?.adFreeBasePlanId),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            plan?.adFreeExpiresAtMs?.let { expiry ->
                                CloudStatusMessage("현재 구독 기간 종료일 ${billingDateLabel(expiry)}")
                            }
                            if (!purchaseConfirmed) notice?.let { CloudStatusMessage(it.displayText()) }
                        }
                        else -> {
                            BillingHeading("구독 정보")
                            when {
                                plan == null -> CloudStatusMessage(notice?.displayText() ?: "구독 정보를 확인하지 못했습니다.")
                                !plan.enabled -> CloudStatusMessage("현재 구독을 이용할 수 없습니다.")
                                notice != null -> CloudStatusMessage(checkNotNull(notice).displayText())
                                else -> CloudStatusMessage("현재 구독의 유효기간을 확인해 주세요.")
                            }
                        }
                    }
                }
            }

            if (!screenBusy && !waitingForPurchase && !accountBlocked) {
                plan?.scheduledReplacement?.let { scheduled ->
                    val target = plan.products.firstOrNull { it.productId == scheduled.productId && it.basePlanId == scheduled.basePlanId }
                    val label = when {
                        target?.isStandaloneAdFree == true -> "광고 제거"
                        target != null -> "클라우드 ${billingQuotaLabel(target.quotaBytes)}"
                        else -> "변경한 요금제"
                    }
                    CloudAccountCard {
                        BillingHeading("요금제 변경 예약")
                        CloudStatusMessage("${billingDateLabel(scheduled.effectiveAtMs)}부터 $label 요금제가 적용됩니다.")
                        if (target != null) BillingDowngradeWarning(plan, target, scheduled.effectiveAtMs)
                    }
                }
                if (replacementOffers.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BillingHeading("변경 가능한 요금제")
                        CloudStatusMessage("${replacementOffers.first().current.period.label} 결제")
                        Column(Modifier.fillMaxWidth().galliCardSurface().selectableGroup()) {
                            replacementOffers.forEachIndexed { index, replacement ->
                                if (index > 0) BillingPlanDivider()
                                BillingPlanRow(
                                    replacement.target.product.pickerLabel,
                                    replacement.target,
                                    selected = replacement == selectedReplacement,
                                    onSelect = { replacementChoice = replacement },
                                )
                            }
                        }
                    }
                } else if (verifiedCloudProductId != null && plan?.scheduledReplacement == null && !priceCheckFailed) {
                    CloudStatusMessage(
                        "지금은 변경 가능한 요금제가 없어요. 결제한 Google Play 계정과 자동 갱신 상태를 확인한 뒤 구독 정보를 새로고침해 주세요.",
                    )
                }
            }

            if (!screenBusy && (!waitingForPurchase || accountBlocked) && !showPlanPicker) {
                Column(Modifier.fillMaxWidth().galliCardSurface(AppSurface).padding(horizontal = 12.dp)) {
                    if (verifiedProductId != null && !accountBlocked) {
                        BillingActionRow("Google Play에서 구독 관리", Icons.Outlined.PlayArrow) {
                            refreshAfterManagement = openPlaySubscription(activity, verifiedProductId)
                            managementFailed = !refreshAfterManagement
                        }
                        HorizontalDivider(color = Line)
                    }
                    if (plan?.enabled == true && !accountBlocked) {
                        BillingActionRow("구매 복구", Icons.Outlined.Restore, recover)
                        HorizontalDivider(color = Line)
                    }
                    BillingActionRow("구독 정보 새로고침", Icons.Outlined.Refresh, refreshPlans)
                }
                if (managementFailed) CloudStatusMessage("Google Play 구독 관리 화면을 열지 못했습니다.")
            }
            BillingSupportAction(support)
        }
        when {
            showPlanPicker -> BillingCheckoutFooter(
                label = when {
                    selectedOffer != null -> "${selectedOffer.product.pickerLabel} 구독하기 · ${selectedOffer.product.period.unit} ${selectedOffer.formattedPrice}"
                    screenBusy -> "요금제 확인 중"
                    visibleOffers.isEmpty() -> "현재 선택할 수 있는 요금제가 없습니다"
                    else -> "요금제를 선택해 주세요"
                },
                enabled = selectedOffer != null,
                onAction = { confirmation = selectedOffer },
                onRestore = recover.takeIf { !screenBusy && !notice.canChangeAccount() && plan?.enabled == true },
                onRefresh = refreshPlans.takeUnless { screenBusy },
            )
            replacementOffers.isNotEmpty() -> BillingCheckoutFooter(
                label = "요금제 변경",
                enabled = selectedReplacement != null,
                onAction = { replacementConfirmation = selectedReplacement },
                note = selectedReplacement?.timing?.displayText(),
            )
        }
    }

    val replacement = replacementConfirmation?.takeIf { it == selectedReplacement }
    val currentConfirmation = confirmation?.takeIf { it == selectedOffer }
    LaunchedEffect(screenBusy, replacement, currentConfirmation) {
        if (replacement == null) replacementConfirmation = null
        if (currentConfirmation == null) confirmation = null
    }
    (replacement?.target ?: currentConfirmation)?.let { offer ->
        fun clearSelection() {
            confirmation = null
            replacementConfirmation = null
        }
        BillingConfirmationDialog(
            offer = offer,
            plan = plan,
            replacement = replacement,
            accountLabel = accountLabel,
            testPurchase = plan?.testPurchasesOnly == true,
            onDismiss = ::clearSelection,
            onConfirm = {
                clearSelection()
                runBilling(fromCheckout = true, replacementTarget = replacement?.target?.product) {
                    if (replacement == null) session.purchase(activity, offer)
                    else session.replace(activity, replacement)
                }
            },
        )
    }
}

@Composable
private fun BillingSupportAction(support: SupportSender?) {
    var showSupport by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().galliCardSurface(AppSurface).padding(horizontal = 12.dp)) {
        BillingActionRow("결제·환불 문의", Icons.Outlined.Email) { showSupport = true }
    }
    if (showSupport) SupportInquiryDialog(support, billingOnly = true, onDismiss = { showSupport = false })
}

@Composable
private fun BillingAccountAction(status: CloudAccountStatus, onChooseAccount: () -> Unit) {
    status.displayText(signedIn = true)?.let { CloudStatusMessage(it) }
    ActionButton("Google 계정 변경", onChooseAccount, Modifier.fillMaxWidth(), enabled = status.operation == null)
}

private fun CloudBillingNotice?.hasAccountMismatch(): Boolean =
    this == CloudBillingNotice.PURCHASE_LINKED_TO_ANOTHER_ACCOUNT || this == CloudBillingNotice.ACCOUNT_CHANGED

private fun CloudBillingNotice?.canChangeAccount(): Boolean =
    hasAccountMismatch() || this == CloudBillingNotice.ACCOUNT_ACCESS_REQUIRED

private fun CloudBillingPlan.verifiedAdFree(): Boolean =
    cloudAdRemovalStatus(this, System.currentTimeMillis()) == AdRemovalStatus.VERIFIED_AD_FREE

private fun CloudBillingNotice?.awaitingPurchaseConfirmation(): Boolean =
    this == CloudBillingNotice.PENDING || this == CloudBillingNotice.ALREADY_OWNED

private fun CloudBillingNotice.preservePending(wasWaiting: Boolean): CloudBillingNotice {
    if (!wasWaiting) return this
    return when (this) {
        CloudBillingNotice.FAILED, CloudBillingNotice.UNAVAILABLE, CloudBillingNotice.ACCOUNT_ACCESS_REQUIRED ->
            CloudBillingNotice.PENDING
        else -> this
    }
}

private fun openPlaySubscription(activity: Activity, productId: String): Boolean {
    val uri = Uri.parse(PLAY_SUBSCRIPTIONS_URL).buildUpon()
        .appendQueryParameter("sku", productId)
        .appendQueryParameter("package", activity.packageName)
        .build()
    val intent = Intent(Intent.ACTION_VIEW, uri)
    return try {
        activity.startActivity(Intent(intent).setPackage("com.android.vending"))
        true
    } catch (_: ActivityNotFoundException) {
        try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

private fun Exception.billingNotice(): CloudBillingNotice = when (this) {
    is CloudBillingException -> notice
    is CloudBackupException -> when (result) {
        CloudBackupResult.ACCOUNT_CHANGED -> CloudBillingNotice.ACCOUNT_CHANGED
        CloudBackupResult.TEST_ACCESS_REQUIRED -> if (permissionDenied) CloudBillingNotice.ACCOUNT_ACCESS_REQUIRED
            else CloudBillingNotice.UNAVAILABLE
        else -> CloudBillingNotice.FAILED
    }
    else -> CloudBillingNotice.FAILED
}

@Composable
private fun CloudBillingNotice.displayText(): String = when (this) {
    CloudBillingNotice.VERIFIED -> "구매 내역을 확인했습니다. 현재 사용할 수 있는 구독이 없습니다."
    CloudBillingNotice.CHANGE_SCHEDULED -> "Google Play에서 요금제 변경 예약을 확인했습니다."
    CloudBillingNotice.PENDING, CloudBillingNotice.ALREADY_OWNED -> "결제 결과를 확인하고 있습니다."
    CloudBillingNotice.CANCELLED -> "Google Play 결제가 취소됐습니다. 원하면 요금제를 다시 선택할 수 있습니다."
    CloudBillingNotice.NO_PURCHASE -> "이 계정에 연결된 구매 내역이 없습니다. 이미 결제했다면 구매할 때 연결한 계정을 확인해 주세요."
    CloudBillingNotice.PRICE_CHANGED -> "상품 정보가 변경됐습니다. 구독 정보를 새로고침하고 다시 확인해 주세요."
    CloudBillingNotice.ACCOUNT_CHANGED -> "계정이 변경됐습니다. 같은 계정에서 다시 확인해 주세요."
    CloudBillingNotice.PURCHASE_LINKED_TO_ANOTHER_ACCOUNT -> {
        val appName = stringResource(R.string.app_name)
        "다른 $appName 계정에 연결된 Google Play 구독이 있습니다. 구매할 때 연결한 계정을 확인해 주세요."
    }
    CloudBillingNotice.ACCOUNT_ACCESS_REQUIRED -> "현재 계정에는 결제 이용 권한이 없습니다. Google 계정을 확인해 주세요."
    CloudBillingNotice.UNAVAILABLE -> "Google Play 결제 정보를 불러올 수 없습니다. Play 스토어 상태를 확인해 주세요."
    CloudBillingNotice.FAILED -> "구독 정보를 확인하지 못했습니다. 인터넷 연결을 확인한 뒤 다시 시도해 주세요."
}
