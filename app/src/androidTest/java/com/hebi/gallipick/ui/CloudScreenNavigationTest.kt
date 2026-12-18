package com.hebi.gallipick.ui

import android.app.Activity
import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hebi.gallipick.data.cloud.CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupAccessState
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupNetworkFailure
import com.hebi.gallipick.data.cloud.CloudBackupTransport
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingSession
import com.hebi.gallipick.data.cloud.cloudBackupNetworkError
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudScreenNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun storageRefreshStaysInTabHeaderAndKeepsValuesUntilUpdated() {
        val uid = "storage-owner"
        val firstBytes = 1_000_000L
        val updatedBytes = 2_000_000L
        val initialPlan = CloudBillingPlan(enabled = true, usedBytes = firstBytes)
        val freshPlan = CompletableDeferred<CloudBillingPlan>()
        val reads = AtomicInteger()
        val billing = object : CloudBilling {
            override fun open(uid: String): CloudBillingSession = object : CloudBillingSession {
                override suspend fun loadPlan(): CloudBillingPlan = when (reads.incrementAndGet()) {
                    1 -> initialPlan
                    2 -> freshPlan.await()
                    3 -> throw cloudBackupNetworkError(CloudBackupNetworkFailure.CONNECTION)
                    else -> error("Unexpected storage read")
                }

                override suspend fun load() = error("The storage card does not open checkout")
                override suspend fun recover() = error("The storage card does not recover purchases")
                override suspend fun purchase(activity: Activity, offer: CloudBillingOffer) =
                    error("The storage card does not start purchases")
                override fun close() = Unit
            }
        }
        val backend = FakeAccountBackend(uid)
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            billing = billing,
            getGoogleIdToken = { error("The storage overview does not open sign-in") },
        )
        compose.setContent {
            GalliPickTheme {
                Box(Modifier.height(500.dp)) {
                    CloudScreen(connection) { route ->
                        if (route == CloudRoute.OVERVIEW) Spacer(Modifier.height(300.dp))
                    }
                }
            }
        }

        try {
            compose.waitUntil(5_000) { connection.storageUsage.read.value?.refreshing == false }
            val refresh = compose.onNodeWithContentDescription("저장공간 사용량 새로고침")
            val refreshBounds = refresh.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText("보관").fetchSemanticsNode().boundsInRoot
            val usageHeading = compose.onNodeWithText("저장공간 사용량")
            val description = compose.onNodeWithText("사진과 동영상을 기기와 별도로 보관하고 관리합니다.")
            assertTrue(refreshBounds.center.x > title.center.x)
            assertEquals(title.center.y, refreshBounds.center.y, 1f)
            assertTrue(usageHeading.performScrollTo().fetchSemanticsNode().boundsInRoot.top >= refreshBounds.bottom)

            compose.onNodeWithTag("cloud-route-ACCOUNT_MANAGEMENT").performScrollTo().assertIsDisplayed()
            description.assertIsNotDisplayed()
            assertEquals(refreshBounds, refresh.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)

            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val previousValue = compose.onNodeWithText(Formatter.formatShortFileSize(context, firstBytes))
            previousValue.performScrollTo().assertIsDisplayed()
            refresh.performClick()

            compose.waitUntil(5_000) { reads.get() == 2 && connection.storageUsage.read.value?.refreshing == true }
            refresh.assertIsNotEnabled()
            previousValue.assertIsDisplayed()
            val checking = compose.onNodeWithText("저장공간 사용량을 확인하는 중입니다.")
            checking.assertExists()

            freshPlan.complete(initialPlan.copy(usedBytes = updatedBytes))
            compose.waitUntil(5_000) { connection.storageUsage.read.value?.refreshing == false }
            refresh.assertIsEnabled()
            val updatedValue = compose.onNodeWithText(Formatter.formatShortFileSize(context, updatedBytes))
            updatedValue.assertIsDisplayed()
            previousValue.assertDoesNotExist()
            checking.assertDoesNotExist()
            assertEquals(2, reads.get())

            refresh.performClick()
            compose.waitUntil(5_000) { connection.storageUsage.read.value?.failure != null }
            refresh.assertIsEnabled()
            updatedValue.assertExists()
            compose.onNodeWithText("사용량을 다시 확인하지 못했습니다. 마지막으로 확인한 값입니다.")
                .performScrollTo().assertIsDisplayed()
            checking.assertDoesNotExist()
            assertEquals(3, reads.get())

            compose.onNodeWithTag("cloud-route-ACCOUNT_MANAGEMENT").performScrollTo().performClick()
            refresh.assertDoesNotExist()
            compose.onNodeWithContentDescription("뒤로").performClick()
            refresh.assertIsDisplayed()
            compose.runOnIdle { backend.active.value = null }
            refresh.assertDoesNotExist()
        } finally {
            freshPlan.cancel()
        }
    }

    @Test
    fun cloudRouteOpensAndReturnsToAccountOverview() {
        val backend = FakeAccountBackend("test-user-1")
        showCloud(backend)

        compose.onNodeWithTag("cloud-route-BILLING").performClick()
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
    }

    @Test
    fun cloudDescriptionIsBelowTheTitleForBothAccountStatesAndOnlyOnOverview() {
        val backend = FakeAccountBackend("test-user-1")
        backend.active.value = null
        val connection = showCloud(backend)
        val description = compose.onNodeWithText("사진과 동영상을 기기와 별도로 보관하고 관리합니다.")

        description.assertIsDisplayed()
        val titleBounds = compose.onNodeWithText("보관").fetchSemanticsNode().boundsInRoot
        val descriptionBounds = description.fetchSemanticsNode().boundsInRoot
        val contentBounds = compose.onNodeWithText("screen-OVERVIEW").fetchSemanticsNode().boundsInRoot
        assertEquals(titleBounds.left, descriptionBounds.left, 1f)
        assertTrue(descriptionBounds.top >= titleBounds.bottom)
        assertTrue(contentBounds.top >= descriptionBounds.bottom)

        runBlocking { connection.session.chooseAccount { "test-credential" } }
        description.assertIsDisplayed()
        compose.onNodeWithTag("cloud-route-BILLING").performScrollTo().performClick()
        description.assertDoesNotExist()
        compose.onNodeWithContentDescription("뒤로").performClick()
        description.assertIsDisplayed()
    }

    @Test
    fun newAccountSignInStaysOnCloudOverviewUntilBillingIsTapped() {
        val backend = FakeAccountBackend("new-account")
        backend.active.value = null
        val connection = showCloud(backend)
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()

        runBlocking { connection.session.chooseAccount { "test-credential" } }
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
        compose.onNodeWithText("회원 탈퇴").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-ACCOUNT_MANAGEMENT").performScrollTo().performClick()
        compose.onNodeWithText("회원 탈퇴").performScrollTo().performClick()
        compose.onNodeWithText("갤러리픽 회원 탈퇴").assertIsDisplayed()
        compose.onNodeWithText("탈퇴 요청 메일 작성").assertExists()
        compose.onNodeWithText("돌아가기").performClick()
        compose.onNodeWithText("클라우드 데이터 삭제 요청").assertExists()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithTag("cloud-route-BILLING").performClick()
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
    }

    @Test
    fun cloudShowsGoogleSignInProgressAndReturnsToOverviewWhenReady() {
        val backend = FakeAccountBackend("new-account")
        backend.active.value = null
        val connection = showCloud(backend)
        val entered = CompletableDeferred<Unit>()
        val credential = CompletableDeferred<String>()
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val login = scope.launch {
                connection.session.chooseAccount {
                    entered.complete(Unit)
                    credential.await()
                }
            }
            runBlocking { entered.await() }
            compose.onNodeWithTag("cloud-account-loading").assertIsDisplayed()
            compose.onNodeWithText("Google 계정으로 로그인하는 중입니다.").assertIsDisplayed()

            credential.complete("test-credential")
            runBlocking { login.join() }
            compose.onNodeWithTag("cloud-account-loading").assertDoesNotExist()
            compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
            compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unsuccessfulNewAccountSignInCannotOpenBilling() {
        val backend = FakeAccountBackend("new-account")
        backend.active.value = null
        val connection = showCloud(backend)

        runBlocking {
            connection.session.chooseAccount {
                throw com.hebi.gallipick.data.cloud.CloudAccountFailure(
                    com.hebi.gallipick.data.cloud.CloudAccountNotice.CANCELLED,
                )
            }
        }
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
    }

    @Test
    fun newAccountWithoutBillingAccessStaysOnOverview() {
        val backend = FakeAccountBackend("new-account")
        backend.active.value = null
        val connection = showCloud(backend, billingAvailable = false)

        runBlocking { connection.session.chooseAccount { "test-credential" } }
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
    }

    @Test
    fun signedOutCanOpenBillingAndReturnToCloudOverview() {
        val backend = FakeAccountBackend("test-user-1")
        backend.active.value = null
        showCloud(backend)

        compose.onNodeWithTag("cloud-route-BILLING").performScrollTo().performClick()
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()

        compose.onNodeWithTag("cloud-route-ACCOUNT_MANAGEMENT").performScrollTo().performClick()
        compose.onNodeWithText("클라우드 데이터 삭제 요청").assertExists()
        compose.onNodeWithText("회원 탈퇴").assertDoesNotExist()
    }

    @Test
    fun signedInWithoutBillingShowsUnavailableStateRatherThanCheckout() {
        val backend = FakeAccountBackend("test-user-1")
        showCloud(backend, billingAvailable = false)

        compose.onNodeWithText("요금제·결제").assertExists()
        compose.onNodeWithText("이 빌드에서는 결제 기능을 사용할 수 없습니다.").assertExists()
        compose.onNodeWithTag("cloud-route-BILLING").assertDoesNotExist()
    }

    @Test
    fun changingOrRemovingAccountClearsPreviousCloudRoute() {
        val backend = FakeAccountBackend("test-user-1")
        showCloud(backend)

        compose.onNodeWithTag("cloud-route-BILLING").performClick()
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()

        compose.runOnIdle {
            backend.active.value = CloudAccountIdentity("test-user-2", null, null)
        }
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()

        compose.onNodeWithTag("cloud-route-BILLING").performScrollTo().performClick()
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.runOnIdle { backend.active.value = null }
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-BILLING").assertExists()
    }

    @Test
    fun withdrawingCatalogAccessClosesCloudReadRoutesForTheSameAccount() {
        val uid = "catalog-owner"
        val backend = FakeAccountBackend(uid)
        val access = CloudBackupAccessState { backend.active.value?.uid }
        val readOnlyPlan = CloudBillingPlan(
            enabled = true,
            backupAvailable = true,
            maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            backupObjectPrefix = CloudBackupNamespace.LICENSE_TEST.objectPrefix,
        )
        val backup = CloudBackup(
            InstrumentationRegistry.getInstrumentation().targetContext,
            backend.account,
            { backend.active.value?.uid },
            { error("Navigation tests do not request authentication tokens") },
            CloudBackupTransport("https://example.invalid", emptySet()),
            productionAccess = access,
        )
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend), backupTransport = backup,
            productionBackupAccess = access, getGoogleIdToken = { error("No account picker") },
        )
        access.observe(uid, readOnlyPlan)
        compose.setContent {
            GalliPickTheme {
                CloudScreen(connection) { route -> Text("screen-${route.name}") }
            }
        }

        // A legacy response without a confirmed read grant may show the library but cannot start device review.
        compose.onNodeWithTag("cloud-route-SPACE").assertDoesNotExist()
        compose.runOnIdle { access.observe(uid, readOnlyPlan.copy(cloudReadAllowed = true)) }
        compose.onNodeWithTag("cloud-route-LIBRARY").performScrollTo().performClick()
        compose.onNodeWithText("screen-LIBRARY").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithTag("cloud-route-SPACE").performScrollTo().performClick()
        compose.onNodeWithText("screen-SPACE").assertIsDisplayed()
        compose.runOnIdle { access.observe(uid, readOnlyPlan.copy(cloudReadAllowed = false)) }

        compose.onNodeWithText("screen-SPACE").assertDoesNotExist()
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
        compose.onNodeWithTag("cloud-route-LIBRARY").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-SPACE").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-BACKUP").performScrollTo().performClick()
        compose.onNodeWithText("screen-BACKUP").assertIsDisplayed()

        compose.runOnIdle { access.observe(uid, readOnlyPlan.copy(cloudReadAllowed = true)) }
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.onNodeWithTag("cloud-route-LIBRARY").performScrollTo().performClick()
        compose.onNodeWithText("screen-LIBRARY").assertIsDisplayed()
        compose.runOnIdle { access.observe(uid, readOnlyPlan.copy(cloudReadAllowed = false)) }

        compose.onNodeWithText("screen-LIBRARY").assertDoesNotExist()
        compose.onNodeWithText("screen-OVERVIEW").assertIsDisplayed()
    }

    @Test
    fun secretRouteRequiresBothTheSettingAndASignedInAccount() {
        val backend = FakeAccountBackend("test-user-1")
        val enabled = mutableStateOf(false)
        showCloud(backend, billingAvailable = false, showSecretCloud = { enabled.value })
        compose.onNodeWithTag("cloud-route-SECRET").assertDoesNotExist()
        compose.runOnIdle { enabled.value = true }
        compose.onNodeWithTag("cloud-route-SECRET").performClick()
        compose.onNodeWithText("screen-SECRET").assertIsDisplayed()
        compose.runOnIdle { backend.active.value = null }
        compose.onNodeWithText("screen-SECRET").assertDoesNotExist()
        compose.onNodeWithTag("cloud-route-SECRET").assertDoesNotExist()
    }

    @Test
    fun adRemovalShortcutOpensBillingAfterSignInAndBackReturnsToOrigin() {
        val backend = FakeAccountBackend("test-user-1")
        backend.active.value = null
        val billingVisibility = mutableListOf<Boolean>()
        var returnsToOrigin = 0
        showCloud(
            backend,
            onBackFromAdRemoval = { returnsToOrigin++ },
            onBillingScreenVisible = { billingVisibility.add(it) },
        )

        compose.onNodeWithText("screen-BILLING_SIGN_IN").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(emptyList<Boolean>(), billingVisibility)
            backend.active.value = CloudAccountIdentity("test-user-1", null, null)
        }
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(true), billingVisibility)
            backend.active.value = null
        }
        compose.onNodeWithText("screen-BILLING_SIGN_IN").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING").assertDoesNotExist()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.runOnIdle {
            assertEquals(listOf(true, false), billingVisibility)
            assertEquals(1, returnsToOrigin)
        }
    }

    @Test fun filesCheckoutShowsCloudPlansBeforeSignInAndReturnsToFiles() {
        val backend = FakeAccountBackend("owner").apply { active.value = null }
        var returnsToFiles = 0
        showCloud(backend, onBackFromAdRemoval = { returnsToFiles++ }, showCloudPlans = true)

        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.onNodeWithText("screen-BILLING_SIGN_IN").assertDoesNotExist()
        compose.runOnIdle { backend.active.value = CloudAccountIdentity("owner", null, null) }
        compose.onNodeWithText("screen-BILLING").assertIsDisplayed()
        compose.onNodeWithContentDescription("뒤로").performClick()
        compose.runOnIdle { assertEquals(1, returnsToFiles) }
    }

    private fun showCloud(
        backend: FakeAccountBackend,
        billingAvailable: Boolean = true,
        onBackFromAdRemoval: (() -> Unit)? = null,
        onBillingScreenVisible: (Boolean) -> Unit = {},
        showSecretCloud: () -> Boolean = { false },
        showCloudPlans: Boolean = false,
    ): CloudAccountConnection {
        val billing = if (billingAvailable) object : CloudBilling {
            override fun open(uid: String): CloudBillingSession = error("The route test cannot start purchases")
        } else null
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            billing = billing,
            getGoogleIdToken = { "" },
        )
        compose.setContent {
            GalliPickTheme {
                CloudScreen(connection, onBackFromAdRemoval, onBillingScreenVisible, showSecretCloud(),
                    showCloudPlans = showCloudPlans) { route ->
                    Text("screen-${route.name}")
                }
            }
        }
        return connection
    }

    private class FakeAccountBackend(private val uid: String) : CloudAccountBackend {
        val active = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity(uid, null, null))
        override val account: StateFlow<CloudAccountIdentity?> = active
        override suspend fun signIn(googleIdToken: String) {
            active.value = CloudAccountIdentity(uid, null, null)
        }
        override fun signOut() { active.value = null }
        override suspend fun clearGoogleState() = Unit
    }
}
