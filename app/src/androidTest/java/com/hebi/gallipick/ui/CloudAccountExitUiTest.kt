package com.hebi.gallipick.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountExit
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudExitScope
import com.hebi.gallipick.data.cloud.CloudExitSnapshot
import com.hebi.gallipick.data.cloud.CloudExitState
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudAccountExitUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class AccountBackend : CloudAccountBackend {
        override val account: StateFlow<CloudAccountIdentity?> = MutableStateFlow(
            CloudAccountIdentity("exit-ui-test-user", "테스트 사용자", "user@example.test"))
        override suspend fun signIn(googleIdToken: String) = Unit
        override fun signOut() = Unit
        override suspend fun clearGoogleState() = Unit
    }

    private class FakeExitApi(private val statusUnavailable: Boolean = false) : CloudAccountExit {
        val requests = mutableListOf<CloudExitScope>()
        var current = CloudExitSnapshot(CloudExitState.NONE)
        override suspend fun status(uid: String): CloudExitSnapshot {
            assertEquals("exit-ui-test-user", uid)
            if (statusUnavailable) throw IOException("Deletion status unavailable")
            return current
        }
        override suspend fun request(activity: Activity, uid: String, scope: CloudExitScope): CloudExitSnapshot {
            assertEquals("exit-ui-test-user", uid)
            requests.add(scope)
            return CloudExitSnapshot(CloudExitState.REQUESTED, scope).also { current = it }
        }
        override suspend fun resumeCloudBackup(activity: Activity, uid: String): CloudExitSnapshot {
            assertEquals("exit-ui-test-user", uid)
            return CloudExitSnapshot(CloudExitState.RESUMED, CloudExitScope.CLOUD).also { current = it }
        }
    }

    @Test
    fun accountExitRequiresTwoExplicitConfirmationsAndDoesNotClaimImmediateDeletion() {
        val api = FakeExitApi()
        show(CloudExitScope.ACCOUNT, api)

        compose.waitUntil(5_000L) {
            compose.onAllNodesWithText("회원 탈퇴").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("회원 탈퇴").performClick()
        compose.onNodeWithText("갤러리픽 회원 탈퇴").assertIsDisplayed()
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsNotEnabled()
        compose.onNodeWithText("삭제된 클라우드 원본은 복원할 수 없음을 확인했습니다.").performClick()
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsNotEnabled()
        compose.onNodeWithText("Google Play 자동 갱신은 직접 취소해야 함을 확인했습니다.").performClick()
        compose.waitUntil(5_000L) {
            compose.onAllNodesWithText("Google 재인증 후 삭제 요청").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsEnabled().performClick()
        compose.waitUntil(5_000L) { compose.runOnIdle { api.requests.size == 1 } }
        compose.onNodeWithText("삭제 요청 처리 현황").assertIsDisplayed()
        compose.onNodeWithText("삭제 요청이 접수됐습니다.", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(CloudExitScope.ACCOUNT), api.requests) }
    }

    @Test
    fun cloudOnlyDeletionDoesNotCallAccountDeletion() {
        val api = FakeExitApi()
        show(CloudExitScope.CLOUD, api)
        compose.waitUntil(5_000L) {
            compose.onAllNodesWithText("클라우드 데이터 삭제 요청").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("클라우드 데이터 삭제 요청").performClick()
        compose.onNodeWithText("클라우드 데이터 삭제").assertIsDisplayed()
        compose.onNodeWithTag("cloud-exit-confirm-permanent").performClick()
        compose.onNodeWithTag("cloud-exit-confirm-billing").performClick()
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsEnabled().performClick()
        compose.waitUntil(5_000L) { compose.runOnIdle { api.requests.size == 1 } }
        compose.runOnIdle { assertEquals(listOf(CloudExitScope.CLOUD), api.requests) }
    }

    @Test
    fun reactivatedCloudCanRequestAnotherDeletionWithBothAcknowledgements() {
        val api = FakeExitApi().apply {
            current = CloudExitSnapshot(CloudExitState.COMPLETED, CloudExitScope.CLOUD)
        }
        show(CloudExitScope.CLOUD, api)
        compose.waitUntil(5_000L) {
            compose.onAllNodesWithText("클라우드 백업 다시 활성화").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("클라우드 백업 다시 활성화").performClick()
        compose.onNodeWithText("새 클라우드 백업이 다시 활성화됐습니다.", substring = true).assertExists()
        compose.onNodeWithText("클라우드 데이터 삭제 요청").performClick()
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsNotEnabled()
        compose.onNodeWithTag("cloud-exit-confirm-permanent").performClick()
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsNotEnabled()
        compose.onNodeWithTag("cloud-exit-confirm-billing").performClick()
        compose.onNodeWithText("Google 재인증 후 삭제 요청").assertIsEnabled().performClick()
        compose.onNodeWithText("삭제 요청 처리 현황").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(CloudExitScope.CLOUD), api.requests) }
    }

    @Test
    fun unavailableAccountStatusShowsOneEmailButtonMatchingRetrySize() {
        show(CloudExitScope.ACCOUNT, FakeExitApi(statusUnavailable = true), AppThemeMode.LIGHT)

        val retry = compose.onNodeWithText("상태 다시 확인").assertIsDisplayed()
        compose.captureDesignEvidence("account-exit-status-error", dark = false)

        val emailActions = compose.onAllNodesWithText("이메일로 문의").assertCountEquals(1)
        val emailBounds = emailActions[0].assertIsDisplayed().getUnclippedBoundsInRoot()
        val retryBounds = retry.getUnclippedBoundsInRoot()
        assertEquals(retryBounds.width, emailBounds.width)
        assertEquals(retryBounds.height, emailBounds.height)
    }

    private fun show(scope: CloudExitScope, api: FakeExitApi, theme: AppThemeMode = AppThemeMode.SYSTEM) {
        val connection = CloudAccountConnection(
            session = CloudAccountSession(AccountBackend()),
            accountExit = api,
            getGoogleIdToken = { "" },
        )
        compose.setContent {
            GalliPickTheme(theme) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (scope == CloudExitScope.ACCOUNT) CloudAccountDeletionButton(connection)
                    else CloudOnlyDeletionButton(connection)
                }
            }
        }
    }
}
