package com.hebi.gallipick.ui

import android.app.Activity
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.data.cloud.CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupAccessState
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupTransport
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingProduct
import com.hebi.gallipick.data.cloud.CloudBillingSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchiveDesignTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun archiveLight() = captureArchive(dark = false)
    @Test fun archiveDark() = captureArchive(dark = true)

    @Test fun incompleteUploadDoesNotBlockEarlierVerifiedBackupsOrOfferCleanup() {
        val readable = mutableStateOf(true)
        val allowed = mutableStateOf(true)
        var opened: CloudRoute? = null
        compose.setContent {
            GalliPickTheme {
                ArchiveSteps(canRead = readable.value, canReview = allowed.value, mayUpload = true,
                    awaitingVerification = true, onNavigate = { opened = it })
            }
        }
        compose.onNodeWithText("기기 사본 검토").assertDoesNotExist()
        compose.onNodeWithText("백업할 파일 선택").assertExists()
        compose.onNodeWithText("기존 백업 확인").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(CloudRoute.SPACE, opened)
            readable.value = false
        }
        compose.onNodeWithTag("cloud-route-SPACE").assertDoesNotExist()
        compose.runOnIdle {
            readable.value = true
            allowed.value = false
        }
        compose.onNodeWithTag("cloud-route-SPACE").assertDoesNotExist()
    }

    private fun captureArchive(dark: Boolean) {
        showArchive(dark)
        compose.onNodeWithText("archive@example.invalid").assertIsDisplayed()
        compose.onNodeWithText("계정 보기").assertIsDisplayed()
        compose.onNodeWithText("Google 계정 변경").assertDoesNotExist()
        compose.onNodeWithText("로그아웃").assertDoesNotExist()
        compose.onNodeWithText("백업 확인 312개").assertExists()
        compose.onNodeWithText("백업할 파일 선택").assertExists()
        compose.onNodeWithText("저장공간 사용량").assertIsDisplayed()
        compose.onNodeWithContentDescription("저장공간 사용량 새로고침").assertIsEnabled()
        compose.onNodeWithText("사용 합계").assertIsDisplayed()
        compose.onNodeWithText("남은 용량").assertIsDisplayed()
        compose.onNodeWithText("저장 완료").assertDoesNotExist()
        compose.onNodeWithText("업로드 예약").assertDoesNotExist()
        compose.captureDesignEvidence("07-archive", dark)

        val copy = compose.onNodeWithText("백업할 파일 선택")
        val review = compose.onNodeWithText("기기 사본 검토")
        assertTrue(copy.getUnclippedBoundsInRoot().top < review.getUnclippedBoundsInRoot().top)
        val details = compose.onNodeWithContentDescription("저장공간 상세 내역")
        details.assertIsDisplayed().performClick()
        compose.onNodeWithText("저장 완료").assertIsDisplayed()
        compose.onNodeWithText("업로드 예약").assertIsDisplayed()
        compose.onNodeWithText(Formatter.formatShortFileSize(compose.activity, 2_100_000_000L)).assertExists()
        compose.onNodeWithText("일반 보관함의 검증 항목 312개").assertExists()
        compose.onNodeWithText("최근 확인 ", substring = true).assertExists()
        compose.onNodeWithText("최근 확인 시각을 알 수 없습니다.").assertDoesNotExist()
        compose.captureDesignEvidence("07-archive-details", dark)
        details.performClick()
        compose.onNodeWithText("최근 확인 ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("남은 용량").assertIsDisplayed()
        compose.onNodeWithText("원본 복사만으로는 기기 공간이 늘어나지 않습니다.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("cloud-route-BACKUP").performScrollTo().performClick()
        compose.onNodeWithText("원본 백업").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithTag("cloud-route-SPACE").performScrollTo().performClick()
        compose.onNodeWithText("공간 확보 검토").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").assertIsDisplayed()
        compose.onNodeWithText("외부 원본 백업 시작").assertDoesNotExist()
    }

    @Test fun switchingAccountsHidesPriorUsageAndReviewUntilTheNewPlanIsVerified() {
        val nextPlan = CompletableDeferred<CloudBillingPlan>()
        try {
            showArchive(nextPlan = nextPlan)
            compose.onNodeWithTag("cloud-route-SPACE").assertExists()
            compose.onNodeWithContentDescription("저장공간 상세 내역").performScrollTo().performClick()
            compose.onNodeWithText("업로드 예약").assertExists()
            compose.onNodeWithText("계정 보기").performScrollTo().performClick()
            compose.onNodeWithText("보관 테스트 계정").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Google 계정 변경").performScrollTo().performClick()
            compose.onNodeWithText("다음 테스트 계정").assertIsDisplayed()
            assertPreviousAccountHidden()

            nextPlan.complete(plan.copy(
                usedBytes = 120_000_000L, verifiedBytes = 100_000_000L, reservedBytes = 20_000_000L, verifiedMediaCount = 9,
            ))
            val newUsage = Formatter.formatShortFileSize(compose.activity, 120_000_000L)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(newUsage).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(newUsage).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("업로드 예약").assertDoesNotExist()
            compose.onNodeWithText(previousUsage()).assertDoesNotExist()
            compose.onNodeWithTag("cloud-route-SPACE").performScrollTo().assertIsEnabled()
        } finally {
            nextPlan.cancel()
        }
    }

    @Test fun anUnconfirmedCatalogNeverOffersDeviceCopyReview() {
        val unconfirmed = CloudBillingPlan(
            enabled = true, backupAvailable = true, cloudReadAllowed = null,
            maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            backupObjectPrefix = CloudBackupNamespace.LICENSE_TEST.objectPrefix,
        )
        showArchive(nextPlan = CompletableDeferred(unconfirmed))
        compose.onNodeWithText("계정 보기").performScrollTo().performClick()
        compose.onNodeWithText("보관 테스트 계정").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Google 계정 변경").performScrollTo().performClick()
        compose.onNodeWithText("다음 테스트 계정").assertIsDisplayed()
        compose.onNodeWithText(previousUsage()).assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-BACKUP").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("cloud-route-SPACE").assertDoesNotExist()
    }

    @Test fun externalBackupRemainsAvailableAfterSignOutWithoutExposingCloudData() {
        var starts = 0
        showArchive(onExternalBackup = { starts++ })
        val external = compose.onNodeWithText("외부 원본 백업 시작")
        external.performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, starts) }

        compose.onNodeWithText("계정 보기").performScrollTo().performClick()
        compose.onNodeWithText("보관 테스트 계정").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("로그아웃").performScrollTo().performClick()
        compose.onNodeWithText("Google로 로그인").performScrollTo().assertIsDisplayed()
        assertPreviousAccountHidden()
        compose.onNodeWithContentDescription("저장공간 사용량 새로고침").assertDoesNotExist()
        external.performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, starts) }
        compose.onNodeWithText("Google로 로그인").assertExists()
    }

    private fun assertPreviousAccountHidden() {
        compose.onNodeWithText("보관 테스트 계정").assertDoesNotExist()
        compose.onNodeWithText("archive@example.invalid").assertDoesNotExist()
        compose.onNodeWithText("백업 확인 312개").assertDoesNotExist()
        compose.onNodeWithText(previousUsage()).assertDoesNotExist()
        compose.onNodeWithText(Formatter.formatShortFileSize(compose.activity, 2_100_000_000L)).assertDoesNotExist()
        compose.onNodeWithText("최근 확인 ", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-LIBRARY").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-BACKUP").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-AUTO_BACKUP").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-SPACE").assertDoesNotExist()
    }

    private val product = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
    private val plan = CloudBillingPlan(
        enabled = true, products = listOf(product), activeProductId = product.productId,
        activeBasePlanId = product.basePlanId, expiresAtMs = Long.MAX_VALUE, quotaBytes = product.quotaBytes,
        usedBytes = 2_400_000_000L, verifiedBytes = 2_100_000_000L, reservedBytes = 300_000_000L, verifiedMediaCount = 312,
        backupAvailable = true, cloudReadAllowed = true, uploadAllowed = true, cloudCheckoutAllowed = true,
        maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
        backupObjectPrefix = CloudBackupNamespace.LICENSE_TEST.objectPrefix,
    )

    private fun previousUsage() = Formatter.formatShortFileSize(compose.activity, 2_400_000_000L)

    private fun showArchive(
        dark: Boolean = false,
        nextPlan: CompletableDeferred<CloudBillingPlan>? = null,
        onExternalBackup: () -> Unit = {},
    ) {
        val activity = compose.activity
        val owner = CloudAccountIdentity("archive-owner", "보관 테스트 계정", "archive@example.invalid")
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(owner)
            override suspend fun signIn(googleIdToken: String) {
                account.value = CloudAccountIdentity("archive-next", "다음 테스트 계정", null)
            }
            override fun signOut() { account.value = null }
            override suspend fun clearGoogleState() = Unit
        }
        val access = CloudBackupAccessState { backend.account.value?.uid }
        val backup = CloudBackup(
            activity, backend.account, { backend.account.value?.uid }, { error("Unexpected authentication") },
            CloudBackupTransport("https://example.invalid", emptySet(), openConnection = { _, _ ->
                error("Archive tests cannot transfer files")
            }),
            productionAccess = access,
        )
        val billing = object : CloudBilling {
            override fun open(uid: String): CloudBillingSession = object : CloudBillingSession {
                override suspend fun loadPlan() = if (uid == owner.uid) plan else checkNotNull(nextPlan).await()
                override suspend fun load() = error("Unexpected checkout")
                override suspend fun recover() = error("Unexpected purchase recovery")
                override suspend fun purchase(activity: Activity, offer: CloudBillingOffer) = error("Unexpected purchase")
                override fun close() = Unit
            }
        }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend), backupTransport = backup,
            productionBackupAccess = access, billing = billing, getGoogleIdToken = { "fixture" },
        )
        compose.setContent {
            GalliPickTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
                Surface(Modifier.fillMaxSize(), color = AppBackground) {
                    AppViewport {
                        val destinations = visibleDestinations(cloudEnabled = true)
                        val compact = maxWidth < 380.dp * LocalDensity.current.fontScale
                        val wide = maxWidth >= 650.dp
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.weight(1f)) {
                                if (wide) AppDestinationRail(Destination.CLOUD, {}, destinations = destinations)
                                CloudScreen(connection, onExternalBackup = onExternalBackup) { route ->
                                    if (route == CloudRoute.OVERVIEW) {
                                        CloudAccountCard { CloudAccountSettings(connection, activity) }
                                    }
                                }
                            }
                            if (!wide) AppBottomNavigation(Destination.CLOUD, {}, destinations, compact)
                        }
                    }
                }
            }
        }
        compose.waitUntil(5_000) { connection.storageUsage.read.value?.refreshing == false }
        compose.onNodeWithText("archive@example.invalid").assertExists()
        compose.onNodeWithText(previousUsage()).assertExists()
        compose.onNodeWithText(Formatter.formatShortFileSize(activity, 2_100_000_000L)).assertDoesNotExist()
    }
}
