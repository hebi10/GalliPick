package com.hebi.gallipick.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountFailure
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountNotice
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingNotice
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingProduct
import com.hebi.gallipick.data.cloud.CloudBillingReplacementOffer
import com.hebi.gallipick.data.cloud.CloudBillingReplacementTiming
import com.hebi.gallipick.data.cloud.CloudBillingSession
import com.hebi.gallipick.data.cloud.CloudBillingSnapshot
import com.hebi.gallipick.data.cloud.CloudBillingUpdate
import com.hebi.gallipick.data.cloud.CloudRetention
import com.hebi.gallipick.data.cloud.CloudRetentionStage
import com.hebi.gallipick.data.cloud.awaitCloudCheckout
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudCheckoutUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val useSdkBanner: Boolean
        get() = InstrumentationRegistry.getArguments().getString("liveAdBanner") == "true"

    @Test
    fun cloudOverviewAccountChangeWaitsForSelectionAndKeepsAccountOnCancellation() {
        val original = CloudAccountIdentity("current-test-user", "기존 테스트 계정", null)
        val replacement = CloudAccountIdentity("next-test-user", "새 테스트 계정", null)
        val selections = Channel<Result<String>>(Channel.UNLIMITED)
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(original)
            override suspend fun signIn(googleIdToken: String) {
                assertEquals("replacement-test-token", googleIdToken)
                account.value = replacement
            }
            override fun signOut() { account.value = null }
            override suspend fun clearGoogleState() = Unit
        }
        val activity = compose.activity
        val connection = CloudAccountConnection(CloudAccountSession(backend)) {
            selections.receive().getOrThrow()
        }
        compose.setContent {
            GalliPickTheme {
                CloudScreen(connection) {
                    CloudAccountCard { CloudAccountSettings(connection, activity) }
                }
            }
        }

        compose.onNodeWithText("계정 보기").performScrollTo().performClick()
        compose.onNodeWithText("Google 계정 변경").performScrollTo().performClick()
        compose.onNodeWithTag("cloud-account-loading").assertIsDisplayed()
        check(selections.trySend(Result.failure(CloudAccountFailure(CloudAccountNotice.CANCELLED))).isSuccess)
        compose.onNodeWithText("기존 테스트 계정").assertIsDisplayed()
        compose.onNodeWithText("Google 계정 선택을 취소했습니다.").assertIsDisplayed()

        compose.onNodeWithText("계정 보기").performScrollTo().performClick()
        compose.onNodeWithText("Google 계정 변경").performScrollTo().performClick()
        compose.onNodeWithTag("cloud-account-loading").assertIsDisplayed()
        check(selections.trySend(Result.success("replacement-test-token")).isSuccess)
        compose.onNodeWithText("새 테스트 계정").assertIsDisplayed()
        compose.onNodeWithTag("cloud-account-loading").assertDoesNotExist()
    }

    @Test
    fun homeToGoogleSignInToCheckoutRemovesBannerWithoutManualRecovery() {
        val billing = showJourney(reviewedHome = true)

        if (useSdkBanner) {
            compose.waitUntil(20_000L) {
                compose.onAllNodesWithTag("home-admob-banner").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("home-admob-banner").assertIsDisplayed()
        } else {
            compose.onNodeWithText("광고").assertIsDisplayed()
        }
        compose.onNodeWithText("광고 제거").performScrollTo().assertIsDisplayed()
        capture(if (useSdkBanner) "06-home-with-sdk-test-ad" else "01-home-with-preview-ad")
        compose.onNodeWithText("광고 제거").performClick()

        compose.onNodeWithText("광고 없이 이용하기").assertIsDisplayed()
        compose.onNodeWithText("Google로 로그인").assertIsDisplayed()
        capture("02-ad-removal-sign-in")
        compose.onNodeWithText("Google로 로그인").performClick()

        compose.onNodeWithText("클라우드 월간").assertIsDisplayed()
        compose.onNodeWithText("갤러리픽 Cloud 1 GiB 테스트").assertDoesNotExist()
        compose.onNodeWithText("Google Play에서 구독 관리").assertDoesNotExist()
        compose.onNodeWithText("구매 복구").assertExists()
        capture("03-available-plan")
        val recoveryCallsBeforePayment = compose.runOnIdle { billing.recoverCalls }
        selectMonthlyTenGbAndOpenQuote()
        compose.onNodeWithText("Google Play 결제창 열기").performClick()
        compose.onNodeWithText("구독 정보를 확인하는 중입니다.").assertIsDisplayed()

        compose.runOnIdle {
            assertEquals(1, billing.checkoutCount)
            assertEquals(0, billing.purchaseQueries)
            billing.returnedToApp.complete(Unit)
        }

        compose.onNodeWithText("광고가 제거됐어요").assertIsDisplayed()
        compose.onNodeWithText("구독 혜택으로 광고가 제거됩니다.").assertExists()
        compose.onNodeWithText("Google Play에서 구독 관리").assertExists()
        billingCta().assertDoesNotExist()
        capture("04-verified-purchase")
        compose.onNodeWithText("홈으로").performClick()
        checkHomeStorageDetails()
        compose.onNodeWithText("광고 제거").assertDoesNotExist()
        compose.onNodeWithText("광고").assertDoesNotExist()
        compose.onNodeWithTag("home-admob-banner").assertDoesNotExist()
        capture("05-home-after-verification")
        compose.runOnIdle {
            assertEquals(1, billing.purchaseQueries)
            assertEquals(recoveryCallsBeforePayment, billing.recoverCalls)
        }
    }

    @Test
    fun firstHomeVisitReconcilesAPlayPurchaseMissingFromTheServer() {
        val billing = FakeBillingSession().apply { purchaseWaitingForRecovery = true }
        showJourney(billing, signedIn = true, reviewedHome = true)
        compose.waitUntil(5_000L) { compose.runOnIdle { billing.recoverCalls > 0 } }
        checkHomeStorageDetails()
        compose.onNodeWithText("광고 제거").assertDoesNotExist()
        compose.onNodeWithText("광고").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, billing.recoverCalls)
            assertEquals(0, billing.checkoutCount)
        }
    }

    @Test
    fun pendingPaymentBlocksNewCheckoutUntilPlayReportsNoPurchase() {
        val billing = FakeBillingSession().apply { returnPendingFromCheckout = true }
        showJourney(billing, reviewedHome = true)
        compose.onNodeWithText("광고 제거").performScrollTo().performClick()
        compose.onNodeWithText("Google로 로그인").performClick()
        selectMonthlyTenGbAndOpenQuote()
        compose.onNodeWithText("Google Play 결제창 열기").performClick()

        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertIsDisplayed()
        billingCta().assertDoesNotExist()
        compose.onNodeWithText("광고가 제거됐어요").assertDoesNotExist()
        compose.onNodeWithText("결제 상태 확인").performClick()
        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertIsDisplayed()
        capture("07-payment-pending")

        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("광고").assertDoesNotExist()
        compose.onNode(tab and hasText("설정")).performClick()
        compose.onNodeWithText("광고 제거").performScrollTo().performClick()
        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertIsDisplayed()

        compose.runOnIdle { billing.pendingPurchase = false }
        compose.onNodeWithText("결제 상태 확인").performClick()
        planChoice("10 GB").performScrollTo().assertIsDisplayed()
        billingCta().assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, billing.checkoutCount) }
    }

    @Test
    fun activePlanUpgradeUsesTheReplacementAction() {
        val loading = CompletableDeferred<Unit>()
        val billing = FakeBillingSession(hasCurrentCloudPlan = true, loadGate = loading)
        showJourney(billing, signedIn = true, adRemovalSalesEnabled = false)
        openCloudBilling()
        val spinner = compose.onNodeWithContentDescription("구독 정보 확인 중")
        try {
            spinner.assertIsDisplayed()
            compose.onNodeWithText("로딩 중", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("조회 중", substring = true).assertDoesNotExist()
            planChoice("10 GB").assertDoesNotExist()
            planChoice("50 GB").assertDoesNotExist()
            billingCta().assertDoesNotExist()
            compose.onNodeWithText("구매 복구").assertDoesNotExist()
            compose.captureDesignEvidence("billing-loading", dark = false)
        } finally {
            loading.complete(Unit)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("cloud-billing-cta").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("로딩 중", useUnmergedTree = true).assertDoesNotExist()
        spinner.assertDoesNotExist()
        compose.onNodeWithText("내 구독").assertIsDisplayed()
        compose.captureDesignEvidence("billing-upgrade", dark = false)
        compose.onNodeWithText("월간 결제").performScrollTo().assertIsDisplayed()
        planChoice("연간").assertDoesNotExist()
        val option = planChoice("50 GB")
        billingCta().assertIsNotEnabled()
        option.performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText("요금제 변경 확인").assertDoesNotExist()
        capture("08-cloud-plan-change")
        billingCta().assertIsEnabled().assert(hasText("요금제 변경")).performClick()
        compose.onNodeWithText("요금제 변경 확인").assertIsDisplayed()
        compose.onNodeWithText("Google Play 결제창 열기").performClick()
        compose.runOnIdle {
            assertEquals(1, billing.replacementCount)
            assertEquals(0, billing.checkoutCount)
        }
        option.performScrollTo().assertIsDisplayed()
    }

    @Test
    fun activeSubscriberWithoutAChangeOfferGetsGuidanceAndNoNewCheckout() {
        val billing = FakeBillingSession(hasCurrentCloudPlan = true, hasOffers = false)
        showJourney(billing, signedIn = true, adRemovalSalesEnabled = false)
        openCloudBilling()
        compose.onNodeWithText("내 구독").assertIsDisplayed()
        compose.onNodeWithText("지금은 변경 가능한 요금제가 없어요.", substring = true)
            .performScrollTo().assertIsDisplayed()
        billingCta().assertDoesNotExist()
        planChoice("50 GB").assertDoesNotExist()
        compose.onNodeWithText("구독 정보 새로고침").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, billing.checkoutCount)
            assertEquals(0, billing.replacementCount)
        }
    }

    @Test
    fun downgradeShowsExpectedExcessBeforeOpeningPlay() {
        val source = CloudBillingProduct("gallipick_cloud_50gb", "monthly", 50_000_000_000L)
        val target = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
        val offer = CloudBillingOffer(target, "GalliPick Cloud 10 GB", "₩1,900", 1_900_000_000L, "KRW")
        val replacement = CloudBillingReplacementOffer(source, offer, CloudBillingReplacementTiming.NEXT_RENEWAL)
        val plan = CloudBillingPlan(enabled = true, activeProductId = source.productId,
            expiresAtMs = System.currentTimeMillis() + 86_400_000L,
            quotaBytes = source.quotaBytes, usedBytes = 32_000_000_000L)
        var confirmed = false
        compose.setContent {
            GalliPickTheme {
                BillingConfirmationDialog(offer, plan, replacement, "테스트 사용자", true,
                    onDismiss = {}, onConfirm = { confirmed = true })
            }
        }
        compose.onNodeWithText("예상 초과량 22 GB", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("새 백업이 제한됩니다.", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(false, confirmed) }
        compose.onNodeWithText("Google Play 결제창 열기").performClick()
        compose.runOnIdle { assertEquals(true, confirmed) }
    }

    @Test
    fun recoveryShowsBothDatesAndRemovesRestoreActionWhenServerLocksAccess() {
        val now = System.currentTimeMillis()
        val retention = CloudRetention(CloudRetentionStage.READ_ONLY_RECOVERY, now + 60_000, now + 120_000)
        var state by mutableStateOf(CloudOverviewStorageState(CloudOverviewUsage(200L, null),
            checking = false, error = null, accessDenied = false, checkoutPreparing = false, retention = retention))
        var opened = 0
        compose.setContent {
            GalliPickTheme {
                CloudOverviewStorageCard(state, showLibraryStatus = false, onRestore = { opened++ })
            }
        }
        compose.onNodeWithText("복원 기한 ", substring = true).assertExists()
        compose.onNodeWithText("삭제 검토 기준일 ", substring = true).assertExists()
        compose.onNodeWithText("보관함에서 복원하기").performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            state = state.copy(retention = retention.copy(stage = CloudRetentionStage.LOCKED_AWAITING_PURGE))
        }
        compose.onNodeWithText("보관함에서 복원하기").assertDoesNotExist()
        compose.onNodeWithText("원본 열람과 복원이 중지되었습니다.", substring = true).assertExists()
        compose.runOnIdle { state = state.copy(retention = retention.copy(stage = CloudRetentionStage.PURGE_DUE)) }
        compose.onNodeWithText("실제 삭제 여부는 확인되지 않았습니다.", substring = true).assertExists()
        compose.onNodeWithText("보관함에서 복원하기").assertDoesNotExist()
        compose.runOnIdle { state = state.copy(checking = true, retention = retention) }
        compose.onNodeWithText("보관함에서 복원하기").assertDoesNotExist()
    }

    @Test
    fun pendingPlanChangeWaitsForTheExactTargetBasePlan() {
        val billing = FakeBillingSession(hasCurrentCloudPlan = true).apply { returnPendingFromReplacement = true }
        showJourney(billing, signedIn = true)
        openCloudBilling()
        planChoice("50 GB").performScrollTo().performClick()
        billingCta().performClick()
        compose.onNodeWithText("Google Play 결제창 열기").performClick()

        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertIsDisplayed()
        compose.onNodeWithText("결제 상태 확인").performClick()
        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertIsDisplayed()
        compose.onNodeWithText("클라우드 구독이 활성화됐어요").assertDoesNotExist()
        billingCta().assertDoesNotExist()

        compose.runOnIdle { billing.reportReplacementPlan(basePlanId = "annual") }
        compose.onNodeWithText("결제 상태 확인").performClick()
        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertIsDisplayed()
        billingCta().assertDoesNotExist()

        compose.runOnIdle { billing.reportReplacementPlan(basePlanId = "monthly") }
        compose.onNodeWithText("결제 상태 확인").performClick()
        compose.onNodeWithText("결제 확인을 기다리고 있어요").assertDoesNotExist()
        compose.onNodeWithText("클라우드 구독이 활성화됐어요").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, billing.replacementCount)
            assertEquals(0, billing.checkoutCount)
        }
    }

    @Test
    fun cloudCheckoutKeepsItsPlanPickerWhenSigningInFromTheCheckoutPage() {
        val billing = showJourney()
        openCloudBilling()
        planChoice("10 GB").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        billingCta().assertIsEnabled().assert(hasText("Google로 로그인")).performClick()

        planChoice("10 GB").performScrollTo().assertIsEnabled().assert(hasText("₩1,900/월"))
        billingCta().assertIsNotEnabled()
        selectMonthlyTenGbAndOpenQuote()
        compose.onNodeWithText("Google Play 결제창 열기").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, billing.checkoutCount) }
    }

    @Test
    fun restrictedAccountKeepsCheckoutVisibleWithAnAccountSpecificMessageAndDisabledPlans() {
        val billing = FakeBillingSession(
            loadFailure = CloudBackupException(CloudBackupResult.TEST_ACCESS_REQUIRED, permissionDenied = true),
        )
        showJourney(billing, signedIn = true)
        openCloudBilling()

        planChoice("50 GB").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        planChoice("100 GB").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("현재 계정에는 결제 이용 권한이 없습니다.", substring = true)
            .performScrollTo().assertIsDisplayed()
        billingCta().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("구독 정보 새로고침").assertIsDisplayed()
        compose.onNodeWithText("Google Play 결제창 열기").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, billing.checkoutCount) }
    }

    @Test
    fun newSignedInCloudAccountOpensCheckoutOnlyAfterChoosingTheBillingRoute() {
        val billing = FakeBillingSession(includeAnnualPlan = true, includeExtraPlans = true)
        showJourney(billing, signedIn = true, reviewedHome = true)
        compose.waitUntil(5_000L) {
            compose.onAllNodesWithText("광고 제거").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("광고 제거").performScrollTo().assertIsDisplayed()
        checkHomeStorageDetails()
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(tab and hasText("보관")).performClick()
        compose.onNodeWithText("요금제·결제").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, billing.checkoutCount)
            assertEquals(0, billing.replacementCount)
        }

        compose.onNodeWithText("요금제·결제").performClick()
        planChoice("10 GB").performScrollTo().assertIsDisplayed()
        planChoice("50 GB").performScrollTo().assertIsDisplayed()
        planChoice("100 GB").performScrollTo().assertIsDisplayed()
        billingCta().assertIsDisplayed().assertIsNotEnabled()

        planChoice("10 GB").performScrollTo().performClick()
        billingCta().assertIsEnabled().assert(hasText("10 GB 구독하기 · 월 ₩1,900")).performClick()
        compose.onNodeWithText("갤러리픽 Cloud 10 GB · 매월 ₩1,900").assertIsDisplayed()
        compose.onNodeWithText("Google Play 결제창 열기").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, billing.checkoutCount) }
    }

    @Test
    fun monthlyCloudAndTwoAdRemovalTermsShareOneCheckoutSelection() {
        val billing = FakeBillingSession(includeAnnualPlan = true, includeExtraPlans = true)
        showJourney(billing, signedIn = true)
        openCloudBilling()
        compose.onNodeWithText("클라우드 월간").performScrollTo().assertIsDisplayed()
        val ctaBounds = billingCta().assertIsDisplayed().assertIsNotEnabled().fetchSemanticsNode().boundsInRoot
        listOf("10 GB", "50 GB", "100 GB", "월간", "연간").forEach { label ->
            planChoice(label).performScrollTo().assertIsDisplayed().assertIsNotSelected()
        }
        val scrolledCta = billingCta().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals("The checkout button should stay anchored when the list scrolls", ctaBounds.top, scrolledCta.top, 1f)

        val tenGb = planChoice("10 GB")
        tenGb.performScrollTo().assert(hasText("₩1,900/월")).performClick().assertIsSelected()
        billingCta().assertIsEnabled().assert(hasText("10 GB 구독하기 · 월 ₩1,900"))
        compose.onNodeWithText("Google Play 결제창 열기").assertDoesNotExist()

        compose.onNodeWithText("₩19,900/년").assertDoesNotExist()
        planChoice("연간").performScrollTo().assertIsDisplayed().assert(hasText("₩9,900/년"))
            .performClick().assertIsSelected()
        billingCta().assertIsEnabled().assert(hasText("광고 제거만 구독하기 · 연 ₩9,900"))
        tenGb.performScrollTo().assertIsNotSelected().assertIsEnabled()
        compose.runOnIdle { assertEquals(0, billing.checkoutCount) }
    }

    @Test
    fun closedAdRemovalSalesHideBothTermsAndKeepCloudCheckoutAndRestoreAvailable() {
        showJourney(
            FakeBillingSession(includeAnnualPlan = true, includeExtraPlans = true),
            signedIn = true,
            adRemovalSalesEnabled = false,
            reviewedHome = true,
        )
        compose.onNodeWithText("광고 제거").assertDoesNotExist()
        openCloudBilling()

        compose.onNodeWithText("광고 제거").assertDoesNotExist()
        planChoice("월간").assertDoesNotExist()
        planChoice("연간").assertDoesNotExist()
        compose.onNodeWithText("구매 복구").assertExists()
        planChoice("10 GB").performScrollTo().performClick()
        billingCta().assertIsEnabled().assert(hasText("10 GB 구독하기 · 월 ₩1,900")).performClick()
        compose.onNodeWithText("갤러리픽 계정 · 테스트 계정").assertIsDisplayed()
        compose.onNodeWithText("테스트 결제입니다.", substring = true).assertIsDisplayed()
    }

    @Test
    fun closingAdRemovalSalesKeepsExistingAdRemovalPurchaseRestorableAndManageable() {
        val billing = FakeBillingSession(includeAnnualPlan = true, includeExtraPlans = true)
        showJourney(billing, signedIn = true, adRemovalSalesEnabled = false)
        openCloudBilling()

        compose.runOnIdle { billing.purchaseWaitingForAdRemovalRecovery = true }
        compose.onNodeWithText("구매 복구").performClick()

        compose.onNodeWithText("광고 제거 · 연간").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Google Play에서 구독 관리").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("결제·환불 문의").performScrollTo().performClick()
        compose.onNodeWithText("환불 요청").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("닫기").performClick()
        billingCta().assertDoesNotExist()
    }

    @Test
    fun unavailableAdRemovalAnnualQuoteDoesNotChangeAMonthlyCloudSelection() {
        showJourney(FakeBillingSession(includeExtraPlans = true), signedIn = true)
        openCloudBilling()
        planChoice("50 GB").performScrollTo().performClick().assertIsSelected()
        planChoice("연간").performScrollTo().assertIsNotEnabled()
        planChoice("50 GB").performScrollTo().assertIsSelected()
        billingCta().assertIsEnabled().assert(hasText("50 GB 구독하기 · 월 ₩8,900"))
    }

    @Test
    fun recoveringACloudPurchaseReloadsReplacementOptions() {
        val billing = FakeBillingSession()
        showJourney(billing, signedIn = true)
        openCloudBilling()
        val previousRecoverCalls = compose.runOnIdle {
            billing.purchaseWaitingForRecovery = true
            billing.recoverCalls
        }
        compose.onNodeWithText("구매 복구").performClick()

        compose.onNodeWithText("내 구독").performScrollTo().assertIsDisplayed()
        planChoice("50 GB").performScrollTo().assertIsEnabled().performClick()
        billingCta().assertIsEnabled().assert(hasText("요금제 변경"))
        compose.runOnIdle { assertEquals(previousRecoverCalls + 1, billing.recoverCalls) }
    }

    @Test
    fun recoveringALegacyAnnualCloudPurchaseKeepsPlayManagementAvailable() {
        val billing = FakeBillingSession()
        showJourney(billing, signedIn = true)
        openCloudBilling()

        compose.runOnIdle {
            billing.purchaseWaitingForRecovery = true
            billing.restoreAnnualPlan = true
        }
        compose.onNodeWithText("구매 복구").performClick()

        compose.onNodeWithText("내 구독").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("클라우드 10 GB · 연간").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Google Play에서 구독 관리").performScrollTo().assertIsDisplayed()
        planChoice("50 GB").assertDoesNotExist()
        billingCta().assertDoesNotExist()
    }

    @Test
    fun purchaseAccountMismatchKeepsCheckoutOpenWhileChoosingTheCorrectAccount() {
        val accountChoices = Channel<Result<String>>(Channel.UNLIMITED)
        val originalBilling = FakeBillingSession().apply { loadNotice = CloudBillingNotice.PURCHASE_LINKED_TO_ANOTHER_ACCOUNT }
        showJourney(originalBilling, signedIn = true, replacementBilling = FakeBillingSession(), accountChoices = accountChoices)
        openCloudBilling()

        compose.onNodeWithText("Google 계정 변경").performScrollTo().performClick()
        check(accountChoices.trySend(Result.failure(CloudAccountFailure(CloudAccountNotice.CANCELLED))).isSuccess)
        compose.onNodeWithText("Google 계정 선택을 취소했습니다.").performScrollTo().assertIsDisplayed()
        billingCta().assertDoesNotExist()

        compose.onNodeWithText("Google 계정 변경").performScrollTo().performClick()
        check(accountChoices.trySend(Result.success("replacement-test-token")).isSuccess)
        planChoice("10 GB").performScrollTo().assertIsEnabled()
        compose.runOnIdle { assertEquals(0, originalBilling.checkoutCount) }
    }

    @Test
    fun missingPlayOffersKeepPlansVisibleWithoutShowingPricesOrAllowingCheckout() {
        val billing = FakeBillingSession(hasOffers = false)
        showJourney(billing, signedIn = true)
        openCloudBilling()
        val plans = listOf("10 GB", "50 GB", "100 GB")
        plans.forEach { label ->
            planChoice(label).performScrollTo().assertIsDisplayed().assertIsNotEnabled().assertIsNotSelected()
                .assert(hasText("판매 없음"))
        }
        listOf("₩1,900/월", "₩8,900/월", "₩15,900/월", "₩5,900/월", "₩10,900/월").forEach { price ->
            compose.onNodeWithText(price).assertDoesNotExist()
        }
        billingCta().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Google Play에서 현재 제공하는 클라우드 요금제가 없습니다.")
            .performScrollTo().assertIsDisplayed()
        capture("09-billing-unavailable-monthly")

        planChoice("연간").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("₩19,900/년").assertDoesNotExist()
        compose.onNodeWithText("₩1,900/월").assertDoesNotExist()
        billingCta().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Google Play 결제창 열기").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, billing.checkoutCount) }
        capture("10-billing-unavailable-annual")
    }

    @Test
    fun cloudCheckoutRestrictionKeepsMonthlyAndAnnualAdRemovalOffersAvailable() {
        val billing = FakeBillingSession(
            includeAnnualPlan = true,
            includeExtraPlans = true,
            cloudCheckoutAllowed = false,
        )
        showJourney(billing, signedIn = true)
        openCloudBilling()

        compose.onNodeWithText("이 계정은 클라우드 신규 구독을 신청할 수 없습니다.")
            .assertIsDisplayed()
        compose.onNodeWithText("Google 계정 변경").assertIsDisplayed()
        listOf("10 GB", "50 GB", "100 GB").forEach { label ->
            planChoice(label).performScrollTo().assertIsNotEnabled().assert(hasText("신청 제한"))
        }
        planChoice("월간").performScrollTo().assertIsEnabled().assert(hasText("₩1,000/월"))
        planChoice("연간").performScrollTo().assertIsEnabled().assert(hasText("₩9,900/년")).performClick()
        billingCta().assertIsEnabled()
        compose.runOnIdle { assertEquals(0, billing.checkoutCount) }
    }

    @Test
    fun changedPlayPriceRequiresASecondConfirmationUsingTheNewQuote() {
        val billing = FakeBillingSession().apply { changePriceOnCheckout = true }
        showJourney(billing, signedIn = true)
        openCloudBilling()
        selectMonthlyTenGbAndOpenQuote()
        compose.onNodeWithText("Google Play 결제창 열기").performClick()

        planChoice("10 GB").performScrollTo().assertIsDisplayed().assert(hasText("₩2,100/월"))
        compose.onNodeWithText("₩1,900/월").assertDoesNotExist()
        compose.onNodeWithText("Google Play 결제창 열기").assertDoesNotExist()
        planChoice("10 GB").performClick()
        billingCta().assert(hasText("10 GB 구독하기 · 월 ₩2,100")).performClick()
        compose.onNodeWithText("갤러리픽 Cloud 10 GB · 매월 ₩2,100").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, billing.checkoutCount) }
    }

    private fun planChoice(label: String) = compose.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and hasText(label),
    )

    private fun billingCta() = compose.onNodeWithTag("cloud-billing-cta")

    private fun selectMonthlyTenGbAndOpenQuote() {
        planChoice("10 GB").performScrollTo().performClick()
        billingCta().assertIsEnabled().performClick()
    }

    private fun openCloudBilling() {
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(tab and hasText("보관")).performClick()
        compose.onNodeWithText("요금제·결제").performScrollTo().performClick()
    }

    private fun checkHomeStorageDetails() {
        val storage = compose.onNodeWithContentDescription("저장공간 상세 보기")
        storage.assert(hasStateDescription("접힘")).performScrollTo().performClick()
        storage.assert(hasStateDescription("펼침"))
        compose.onNodeWithText("내부 저장공간", substring = true).performScrollTo().assertIsDisplayed()
    }

    private fun showJourney(
        billing: FakeBillingSession = FakeBillingSession(),
        signedIn: Boolean = false,
        replacementBilling: FakeBillingSession? = null,
        accountChoices: Channel<Result<String>>? = null,
        adRemovalSalesEnabled: Boolean = true,
        reviewedHome: Boolean = false,
    ): FakeBillingSession {
        val identity = CloudAccountIdentity("checkout-test", "테스트 계정", null)
        val replacement = CloudAccountIdentity("replacement-checkout-test", "새 테스트 계정", null)
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow(if (signedIn) identity else null)
            override suspend fun signIn(googleIdToken: String) {
                account.value = when (googleIdToken) {
                    "local-test-token" -> identity
                    "replacement-test-token" -> replacement
                    else -> error("Unexpected test credential")
                }
            }
            override fun signOut() { account.value = null }
            override suspend fun clearGoogleState() = Unit
        }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            billing = object : CloudBilling {
                override fun open(uid: String): CloudBillingSession =
                    if (uid == replacement.uid) checkNotNull(replacementBilling) else billing
            },
            productionBackupAccess = com.hebi.gallipick.data.cloud.CloudBackupAccessState { backend.account.value?.uid },
            getGoogleIdToken = { accountChoices?.receive()?.getOrThrow() ?: "local-test-token" },
        )
        val activity = compose.activity
        val vm = AppViewModel(activity.application)
        if (reviewedHome && !vm.ui.value.hasReviewedMedia) {
            // Seed the real review-completion transition only for this test's view model.
            val prefs = activity.getSharedPreferences("filters", Context.MODE_PRIVATE)
            val existed = prefs.contains("review_started")
            try {
                vm.noteMediaReview()
            } finally {
                val editor = prefs.edit()
                if (existed) editor.putBoolean("review_started", false) else editor.remove("review_started")
                editor.apply()
            }
        }
        compose.runOnUiThread { activity.enableEdgeToEdge() }
        compose.setContent {
            GalliPickTheme(AppThemeMode.LIGHT) {
                var observation by remember { mutableStateOf<CloudAdPlanObservation?>(null) }
                var billingVisible by remember { mutableStateOf(false) }
                val ads = if (useSdkBanner) {
                    rememberGalliAdsSession(activity, connection, observation, billingVisible)
                } else {
                    GalliAdsSession(
                        previewOnly = true,
                        removal = rememberCloudAdRemovalStatus(connection, observation, billingVisible),
                    )
                }
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudConnection = connection,
                    cloudContent = { route, goHome ->
                        when (route) {
                            CloudRoute.BILLING -> CloudBillingSection(
                                connection, activity, onGoHome = goHome, adRemovalSalesEnabled = adRemovalSalesEnabled,
                            ) { uid, plan ->
                                observation = CloudAdPlanObservation(uid, plan)
                            }
                            CloudRoute.BILLING_SIGN_IN, CloudRoute.OVERVIEW -> CloudAccountCard {
                                CloudAccountSettings(connection, activity, forAdRemoval = route == CloudRoute.BILLING_SIGN_IN)
                            }
                            else -> error("Ad journey unexpectedly entered another cloud route")
                        }
                    },
                    homeBanner = { GalliHomeBanner(activity, ads) },
                    refreshCloudAccessInAppUi = false,
                    adRemovalSalesEnabled = adRemovalSalesEnabled,
                    adRemoval = ads.removal,
                    onBillingScreenVisible = { billingVisible = it },
                )
            }
        }
        if (reviewedHome) {
            compose.onNodeWithText("광고 제거").assertDoesNotExist()
            compose.onNodeWithText("나중에").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription("저장공간 상세 보기").assert(hasStateDescription("접힘"))
        }
        return billing
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureAdJourney") != "true") return
        compose.waitForIdle()
        val screenshot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            val folder = File(compose.activity.cacheDir, "ad-journey-captures").apply { mkdirs() }
            File(folder, "$name.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            screenshot.recycle()
        }
    }

    private class FakeBillingSession(
        private val hasCurrentCloudPlan: Boolean = false,
        private val includeAnnualPlan: Boolean = false,
        private val hasOffers: Boolean = true,
        private val includeExtraPlans: Boolean = false,
        cloudCheckoutAllowed: Boolean = true,
        private val loadFailure: CloudBackupException? = null,
        private val loadGate: CompletableDeferred<Unit>? = null,
    ) : CloudBillingSession {
        private val product = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
        private val annual = product.copy(basePlanId = "annual")
        private var offer = CloudBillingOffer(product, "GalliPick Cloud 10 GB", "₩1,900", 1_900_000_000L, "KRW")
        private val annualOffer = CloudBillingOffer(annual, "GalliPick Cloud 10 GB", "₩19,900", 19_900_000_000L, "KRW")
        private val annualAdFreeOffer = CloudBillingOffer(
            CloudBillingProduct("gallipick_ad_free", "annual", 0),
            "광고 제거", "₩9,900", 9_900_000_000L, "KRW",
        )
        private val fifty = CloudBillingOffer(
            CloudBillingProduct("gallipick_cloud_50gb", "monthly", 50_000_000_000L),
            "GalliPick Cloud 50 GB", "₩8,900", 8_900_000_000L, "KRW",
        )
        private val extraOffers = if (includeExtraPlans) listOf(
            fifty,
            CloudBillingOffer(CloudBillingProduct("gallipick_cloud_100gb", "monthly", 100_000_000_000L),
                "GalliPick Cloud 100 GB", "₩15,900", 15_900_000_000L, "KRW"),
            CloudBillingOffer(CloudBillingProduct("gallipick_ad_free", "monthly", 0),
                "광고 제거", "₩1,000", 1_000_000_000L, "KRW"),
        ) else emptyList()
        private var serverPlan = CloudBillingPlan(enabled = true,
            products = listOf(product, annual) + extraOffers.map { it.product } +
                listOfNotNull(annualAdFreeOffer.product.takeIf { includeAnnualPlan && includeExtraPlans }),
            cloudCheckoutAllowed = cloudCheckoutAllowed)
        private val retiredOffer = CloudBillingOffer(
            CloudBillingProduct("gallipick_cloud_pilot", "monthly", 1_073_741_824L),
            "GalliPick Cloud 1 GiB 테스트", "₩1,000", 1_000_000_000L, "KRW",
        )
        private val replacementOffer = CloudBillingReplacementOffer(product, fifty, CloudBillingReplacementTiming.IMMEDIATE_PRORATED)
        init {
            if (hasCurrentCloudPlan) {
                verifyPurchase()
                serverPlan = serverPlan.copy(backupAvailable = true,
                    products = listOf(product, fifty.product, fifty.product.copy(basePlanId = "annual")))
            }
        }
        val returnedToApp = CompletableDeferred<Unit>()
        var checkoutCount = 0
            private set
        var purchaseQueries = 0
            private set
        var recoverCalls = 0
            private set
        var replacementCount = 0
            private set
        var purchaseWaitingForRecovery = false
        var purchaseWaitingForAdRemovalRecovery = false
        var returnPendingFromCheckout = false
        var pendingPurchase = false
        var changePriceOnCheckout = false
        var returnPendingFromReplacement = false
        var restoreAnnualPlan = false
        var loadNotice: CloudBillingNotice? = null
        private var restoredCloudPurchase = false

        override suspend fun loadPlan(): CloudBillingPlan = serverPlan

        override suspend fun load(): CloudBillingSnapshot {
            loadGate?.await()
            loadFailure?.let { throw it }
            return CloudBillingSnapshot(
                serverPlan,
                if (!hasOffers) emptyList() else listOfNotNull(
                    offer, retiredOffer, annualOffer.takeIf { includeAnnualPlan },
                    annualAdFreeOffer.takeIf { includeAnnualPlan && includeExtraPlans },
                ) + extraOffers,
                notice = loadNotice ?: CloudBillingNotice.PENDING.takeIf { pendingPurchase },
                replacementOffers = listOf(replacementOffer).filter {
                    hasOffers && (hasCurrentCloudPlan || restoredCloudPurchase) &&
                        serverPlan.activeProductId == product.productId && serverPlan.activeBasePlanId == "monthly"
                },
            )
        }

        override suspend fun recover(): CloudBillingUpdate {
            recoverCalls++
            if (purchaseWaitingForAdRemovalRecovery) {
                purchaseWaitingForAdRemovalRecovery = false
                serverPlan = serverPlan.copy(
                    adFreeProductId = annualAdFreeOffer.product.productId,
                    adFreeBasePlanId = annualAdFreeOffer.product.basePlanId,
                    adFreeExpiresAtMs = System.currentTimeMillis() + 3_600_000,
                )
                return CloudBillingUpdate(serverPlan, CloudBillingNotice.VERIFIED)
            }
            if (purchaseWaitingForRecovery) {
                purchaseWaitingForRecovery = false
                restoredCloudPurchase = true
                val purchase = verifyPurchase()
                if (!restoreAnnualPlan) return purchase
                serverPlan = serverPlan.copy(activeBasePlanId = "annual", products = listOf(product),
                    legacyRecoveryProducts = listOf(annual))
                return purchase.copy(plan = serverPlan)
            }
            val notice = if (pendingPurchase) CloudBillingNotice.PENDING else CloudBillingNotice.NO_PURCHASE
            return CloudBillingUpdate(serverPlan, notice)
        }

        override suspend fun purchase(activity: Activity, offer: CloudBillingOffer): CloudBillingUpdate {
            assertEquals(this.offer, offer)
            checkoutCount++
            if (changePriceOnCheckout) {
                changePriceOnCheckout = false
                this.offer = offer.copy(formattedPrice = "₩2,100", priceAmountMicros = 2_100_000_000L)
                return CloudBillingUpdate(serverPlan, CloudBillingNotice.PRICE_CHANGED)
            }
            if (returnPendingFromCheckout) {
                pendingPurchase = true
                return CloudBillingUpdate(serverPlan, CloudBillingNotice.PENDING)
            }
            val callbacks = Channel<Unit>()
            try {
                return awaitCloudCheckout(
                    plan = serverPlan,
                    callbackUpdates = callbacks,
                    returnedToApp = returnedToApp,
                    isInForeground = { returnedToApp.isCompleted },
                    resolveUpdate = { error("Play did not deliver a purchase callback") },
                    queryPurchases = {
                        purchaseQueries++
                        verifyPurchase()
                    },
                )
            } finally {
                callbacks.cancel()
            }
        }

        override suspend fun replace(activity: Activity, offer: CloudBillingReplacementOffer): CloudBillingUpdate {
            assertEquals(replacementOffer, offer)
            replacementCount++
            val notice = if (returnPendingFromReplacement) CloudBillingNotice.PENDING else CloudBillingNotice.CANCELLED
            return CloudBillingUpdate(serverPlan, notice)
        }

        fun reportReplacementPlan(basePlanId: String) {
            serverPlan = serverPlan.copy(activeProductId = fifty.product.productId, activeBasePlanId = basePlanId,
                quotaBytes = fifty.product.quotaBytes)
        }

        private fun verifyPurchase(): CloudBillingUpdate {
            serverPlan = serverPlan.copy(
                activeProductId = product.productId,
                activeBasePlanId = product.basePlanId,
                expiresAtMs = System.currentTimeMillis() + 60_000L,
                uploadAllowed = true,
                quotaBytes = product.quotaBytes,
            )
            return CloudBillingUpdate(serverPlan, CloudBillingNotice.VERIFIED, autoRenewing = true)
        }

        override fun close() = Unit
    }
}
