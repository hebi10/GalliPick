package com.hebi.gallipick.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupAccessState
import com.hebi.gallipick.data.cloud.CloudBackupTransport
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.security.cert.Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingOffer
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudBillingSession
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReferenceNavigationFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val tabMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(label: String) = compose.onNode(tabMatcher and hasText(label))
    private fun screenTitle(label: String) = compose.onNode(hasText(label) and !tabMatcher)

    @Test fun cloudManagementAppearsOnlyInItsOwnTab() {
        val vm = AppViewModel(compose.activity.application)
        val managementLabel = "클라우드 계정 관리 테스트"
        val accountBackend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(null)
            override suspend fun signIn(googleIdToken: String) = Unit
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val cloudConnection = CloudAccountConnection(
            session = CloudAccountSession(accountBackend),
            getGoogleIdToken = { error("The navigation test does not sign in") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { _, _ -> Text(managementLabel) },
                    cloudConnection = cloudConnection,
                )
            }
        }

        val brand = compose.onNodeWithText("GalliPick")
        val globalRefresh = compose.onNodeWithContentDescription("새로고침")
        compose.onAllNodes(tabMatcher).assertCountEquals(5)
        brand.assertIsDisplayed()
        globalRefresh.assertDoesNotExist()

        tab("설정").performClick()
        screenTitle("설정").assertIsDisplayed()
        brand.assertDoesNotExist()
        globalRefresh.assertDoesNotExist()
        compose.onNodeWithText(managementLabel).assertDoesNotExist()
        tab("클라우드").performClick()
        tab("클라우드").assertIsSelected()
        screenTitle("클라우드").assertIsDisplayed()
        brand.assertDoesNotExist()
        globalRefresh.assertDoesNotExist()
        compose.onNodeWithText(managementLabel).assertIsDisplayed()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        tab("홈").assertIsSelected()
        brand.assertIsDisplayed()
        compose.onNodeWithText(managementLabel).assertDoesNotExist()

        tab("정리").performClick()
        screenTitle("정리").assertIsDisplayed()
        brand.assertDoesNotExist()
        globalRefresh.assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        tab("홈").assertIsSelected()

        tab("파일").performClick()
        screenTitle("파일").assertIsDisplayed()
        brand.assertDoesNotExist()
    }

    @Test fun signedInCloudOverviewShowsAccountFirstAndCheckoutReadiness() {
        val vm = AppViewModel(compose.activity.application)
        val accountName = "클라우드 테스트 계정"
        val accountBackend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity("test-user", accountName, null))
            override suspend fun signIn(googleIdToken: String) = Unit
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(accountBackend),
            billing = object : CloudBilling {
                override fun open(uid: String): CloudBillingSession = object : CloudBillingSession {
                    override suspend fun loadPlan() = CloudBillingPlan()
                    override suspend fun load() = error("The navigation test does not open checkout")
                    override suspend fun recover() = error("The navigation test does not restore purchases")
                    override suspend fun purchase(activity: Activity, offer: CloudBillingOffer) =
                        error("The navigation test does not make purchases")
                    override fun close() = Unit
                }
            },
            productionBackupAccess = CloudBackupAccessState { accountBackend.account.value?.uid },
            getGoogleIdToken = { error("The navigation test does not sign in") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { _, _ -> CloudAccountCard { CloudAccountSettings(connection, compose.activity) } },
                    cloudConnection = connection,
                )
            }
        }

        tab("클라우드").performClick()
        val account = compose.onNodeWithText(accountName).assertIsDisplayed()
        val accountTop = account.getUnclippedBoundsInRoot().top
        compose.onNodeWithText("클라우드 요금제는 준비 중입니다.").assertIsDisplayed()
        val storageTop = compose.onNodeWithText("저장공간 사용량").getUnclippedBoundsInRoot().top
        val billingTop = compose.onNodeWithTag("cloud-route-BILLING").getUnclippedBoundsInRoot().top
        assertTrue("Account should be above storage", accountTop < storageTop)
        assertTrue("Account should be above billing", accountTop < billingTop)
    }

    @Test fun myCloudLibraryOpensFilesAtTheCloudLocation() {
        val vm = AppViewModel(compose.activity.application)
        val identity = CloudAccountIdentity("library-test", null, null)
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(identity)
            override suspend fun signIn(googleIdToken: String) = error("Fixture cannot sign in")
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val photoHash = "a".repeat(64)
        val videoHash = "b".repeat(64)
        val catalog = """
            {"result":{"items":[
                {"uploadId":"$photoHash-64","displayName":"library-photo.jpg","mimeType":"image/jpeg",
                 "sizeBytes":64,"sha256":"$photoHash","verifiedAtMs":1730000000000},
                {"uploadId":"$videoHash-128","displayName":"library-video.mp4","mimeType":"video/mp4",
                 "sizeBytes":128,"sha256":"$videoHash","verifiedAtMs":1730000000000}
            ]}}
        """.trimIndent()
        val remoteCatalog = AtomicReference(catalog)
        val transport = CloudBackupTransport("https://fixture.invalid", emptySet(), openConnection = { url, _ ->
            object : HttpsURLConnection(url) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getCipherSuite() = "fixture"
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates(): Array<Certificate>? = null
                override fun getResponseCode() = HttpURLConnection.HTTP_OK
                override fun getOutputStream() = ByteArrayOutputStream()
                override fun getInputStream() = remoteCatalog.get().byteInputStream()
            }
        })
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            backupTransport = CloudBackup(compose.activity, backend.account, { identity.uid }, { "fixture" }, transport),
            getGoogleIdToken = { error("Fixture cannot request Google credentials") },
        )
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(
                    vm, {}, {}, {}, {},
                    cloudContent = { route, _ -> Text("cloud-screen-" + route.name) },
                    cloudConnection = connection,
                )
            }
        }

        val location = compose.onNodeWithTag("files-source-filter")
        val previousFilter = vm.ui.value.filter
        val ordinaryFilter = MediaFilter(kind = MediaKind.PHOTO, query = "ordinary-file")
        try {
            compose.runOnIdle { vm.setFilter(ordinaryFilter) }
            tab("클라우드").performClick()
            compose.onNodeWithTag("cloud-route-LIBRARY").performScrollTo().performClick()
            tab("파일").assertIsSelected()
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "클라우드"))
            compose.onNodeWithText("cloud-screen-LIBRARY").assertDoesNotExist()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText("library-video.mp4").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("library-photo.jpg").assertExists()
            compose.onNodeWithText("library-video.mp4").assertExists()
            compose.runOnIdle { assertEquals(ordinaryFilter, vm.ui.value.filter) }

            val refreshedVideo = "refreshed-library-video.mp4"
            remoteCatalog.set(catalog.replace("library-video.mp4", refreshedVideo))
            compose.onNodeWithContentDescription("새로고침").assertIsDisplayed().performClick()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText(refreshedVideo).fetchSemanticsNodes().isNotEmpty()
            }
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "클라우드"))
            compose.onNodeWithText("library-video.mp4").assertDoesNotExist()

            tab("홈").performClick()
            tab("파일").performClick()
            location.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "전체"))
            compose.onNodeWithText(refreshedVideo).assertDoesNotExist()
            compose.runOnIdle { assertEquals(ordinaryFilter, vm.ui.value.filter) }
        } finally {
            compose.runOnIdle { vm.setFilter(previousFilter) }
        }
    }

    @Test fun fourMainTabsAndCleanupDuplicateChildKeepBackAndSelectionCorrect() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {})
            }
        }

        assertEquals(listOf("홈", "파일", "정리", "설정"), visibleDestinations().map { it.title })
        compose.onAllNodes(tabMatcher).assertCountEquals(4)
        compose.onNode(tabMatcher and hasText("중복")).assertDoesNotExist()

        tab("정리").performClick()
        tab("정리").assertIsSelected()
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertIsDisplayed()
        compose.onNodeWithText("중복 정리").assertIsDisplayed()
        tab("정리").assertIsSelected()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").assertIsDisplayed()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertDoesNotExist()
        tab("정리").assertIsSelected()

        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").performScrollTo().performClick()
        tab("파일").performClick()
        tab("파일").assertIsSelected()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertDoesNotExist()
    }

    @Test fun savedHistoryTrashReturnsToHistoryAndThenItsTab() {
        val vm = AppViewModel(compose.activity.application)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            GalliPickTheme { GalliPickApp(vm, {}, {}, {}, {}) }
        }

        tab("정리").performClick()
        compose.onNodeWithContentDescription("정리 기록 열기").performScrollTo().performClick()
        compose.onNodeWithText("휴지통·복원").performClick()
        screenTitle("휴지통").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        screenTitle("휴지통").assertIsDisplayed()
        tab("정리").assertIsSelected()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        screenTitle("정리 기록").assertIsDisplayed()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        screenTitle("정리").assertIsDisplayed()
        tab("정리").assertIsSelected()
    }

    @Test fun photoAnalysisIsChildOfCleanupAndBackReturnsWithoutFifthTab() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {})
            }
        }
        tab("정리").performClick()
        compose.onNodeWithContentDescription("유사 사진 분석 열기")
            .performScrollTo().performClick()
        compose.onNodeWithTag("similar-analysis-status").assertExists()
        compose.onNodeWithText("비슷한 사진 찾기").assertExists()
        compose.onAllNodes(tabMatcher).assertCountEquals(4)
        tab("정리").assertIsSelected()
        compose.onNodeWithContentDescription("사진 분석 닫기").performClick()
        compose.onNodeWithContentDescription("유사 사진 분석 열기").assertExists()
        compose.onNodeWithTag("similar-analysis-status").assertDoesNotExist()
    }

    @Test fun homeDuplicateShortcutOpensCleanupChildWithoutReintroducingAFifthTab() {
        val vm = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                GalliPickApp(vm, {}, {}, {}, {})
            }
        }

        compose.onNode(hasText("사진·동영상 중복 찾기") and hasClickAction())
            .performScrollTo().performClick()
        tab("정리").assertIsSelected()
        compose.onNodeWithContentDescription("정리로 돌아가기").assertIsDisplayed()
        compose.onNodeWithContentDescription("정리로 돌아가기").performClick()
        compose.onNodeWithContentDescription("사진·동영상 중복 검사 열기").assertIsDisplayed()
        compose.onAllNodes(tabMatcher).assertCountEquals(4)
    }
}
