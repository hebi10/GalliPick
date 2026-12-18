package com.hebi.gallipick.ui

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.SupportMessage
import com.hebi.gallipick.data.cloud.SupportResult
import com.hebi.gallipick.data.cloud.SupportSender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InAppInquiryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val accounts = MutableStateFlow<CloudAccountIdentity?>(null)
    private val received = mutableListOf<SupportMessage>()
    private val receipt = SupportResult.Accepted("GP-0123456789ABCDEF0123")

    private fun openAccount(captureChannels: Boolean = false, onSend: suspend () -> SupportResult = { receipt }) {
        val backend = object : CloudAccountBackend {
            override val account = accounts
            override suspend fun signIn(googleIdToken: String) = error("Inquiry requires no login")
            override fun signOut() = error("Inquiry does not log out")
            override suspend fun clearGoogleState() = Unit
        }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            support = SupportSender { received.add(it); onSend() },
        ) { error("No credentials needed") }
        compose.setContent { GalliPickTheme { CloudScreen(connection) { } } }
        tap("계정·구독 관리")
        if (captureChannels) {
            compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().assertIsDisplayed()
            compose.captureDesignEvidence("support-channels", dark = false)
        }
        tap("앱에서 문의하기")
    }

    private fun tap(label: String) {
        val button = compose.onNodeWithText(label)
        if (label != "보내기" && label != "다시 시도") button.performScrollTo()
        button.performClick()
    }
    private fun type(tag: String, value: String) =
        compose.onNodeWithTag(tag).performScrollTo().performTextInput(value)

    @Test fun signedOutAnonymousSubmissionBlocksBlankAndIgnoresDuplicateTaps() {
        val gate = CompletableDeferred<SupportResult>()
        openAccount(captureChannels = true) { gate.await() }
        compose.onNodeWithText("보내기").assertIsNotEnabled()
        compose.captureDesignEvidence("support-anonymous", dark = false, dialog = true)
        type("support-message", "  기기 용량 문의  ")
        tap("보내기")
        compose.onNodeWithText("보내는 중").assertIsNotEnabled()
        compose.runOnIdle {
            val request = received.single()
            assertEquals("CLOUD_ACCOUNT", request.topic)
            assertEquals("기기 용량 문의", request.message)
            assertNull(request.replyEmail)
            gate.complete(receipt)
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText(receipt.receiptId, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("문의가 접수됐어요").assertIsDisplayed()
        compose.onNodeWithTag("support-message").assertDoesNotExist()
    }

    @Test fun replyRequiresValidExplicitEmailAndSwitchingBackErasesIt() {
        accounts.value = CloudAccountIdentity("mock", "이름", "account@example.org")
        openAccount()
        type("support-message", "결제 문의입니다.")
        tap("이메일로 답변 받기")
        compose.onNodeWithTag("support-reply").assertTextContains("")
        type("support-reply", "bad")
        compose.onNodeWithText("보내기").assertIsNotEnabled()
        tap("익명으로 보내기")
        compose.onNodeWithTag("support-reply").assertDoesNotExist()
        tap("이메일로 답변 받기")
        compose.onNodeWithTag("support-reply").assertTextContains("")
        tap("익명으로 보내기")
        tap("보내기")
        compose.runOnIdle { assertNull(received.single().replyEmail) }
    }

    @Test fun retryPreservesDraftAndUsesSameRequestAfterUnknownResult() {
        openAccount { if (received.size == 1) SupportResult.Error.UNCERTAIN else receipt }
        tap("이메일로 답변 받기")
        type("support-reply", "test+1@example.org")
        type("support-message", "접수 확인")
        tap("보내기")
        compose.onNodeWithTag("support-message").assertTextContains("접수 확인")
        tap("다시 시도")
        compose.runOnIdle {
            assertEquals(2, received.size)
            assertEquals("test+1@example.org", received.first().replyEmail)
            assertEquals(received.first().requestId, received.last().requestId)
        }
    }

    @Test fun billingInquiryCanRecoverFromOfflineWithoutLosingTextOrStartingCheckout() {
        openAccount { if (received.size == 1) SupportResult.Error.OFFLINE else receipt }
        tap("결제·구독 문의로 변경")
        type("support-message", "최근 구독 상태")
        tap("보내기")
        compose.onNodeWithText("연결하지 못했어요", substring = true).assertExists()
        compose.onNodeWithTag("support-message").assertTextContains("최근 구독 상태")
        tap("다시 시도")
        compose.onNodeWithText("문의가 접수됐어요").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("BILLING", received.first().topic)
            assertEquals(received.first().requestId, received.last().requestId)
        }
    }

    @Test fun externalMailGetsOnlyAnEmptyTemplateAndMissingHandlerKeepsTheDraft() {
        var launch: Intent? = null
        val context = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) {
                launch = intent
                throw ActivityNotFoundException("No handler")
            }
        }
        compose.setContent { GalliPickTheme {
            CompositionLocalProvider(LocalContext provides context) {
                SupportInquiryDialog(
                    sender = SupportSender { SupportResult.Error.UNAVAILABLE },
                    start = SupportStart.ACCOUNT_APP, onDismiss = {},
                )
            }
        } }
        type("support-message", "공유하지 않은 본문")
        tap("보내기")
        compose.runOnIdle { assertNull(launch) }
        tap("메일 앱 열기")
        compose.onNodeWithText("문의 양식 복사").assertExists()
        compose.runOnIdle {
            val intent = requireNotNull(launch)
            assertEquals(Intent.ACTION_SENDTO, intent.action)
            assertFalse(Uri.decode(requireNotNull(intent.dataString)).contains("공유하지 않은 본문"))
        }
        compose.onNodeWithText("이전").performClick()
        compose.onNodeWithTag("support-message").assertTextContains("공유하지 않은 본문")
    }

    @Test fun conflictingRequestWaitsForExplicitResubmissionWithANewId() {
        openAccount { if (received.size == 1) SupportResult.Error.CONFLICT else receipt }
        type("support-message", "문의 번호 충돌")
        tap("보내기")
        compose.onNodeWithText("새로 보내기").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, received.size) }
        compose.onNodeWithText("새로 보내기").performClick()
        compose.onNodeWithText("문의가 접수됐어요").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, received.size)
            assertFalse(received.first().requestId == received.last().requestId)
        }
    }

    @Test fun changingAccountsDismissesTheDraft() {
        openAccount()
        type("support-message", "이전 사용자의 글")
        compose.runOnIdle { accounts.value = CloudAccountIdentity("new", null, null) }
        compose.onNodeWithTag("support-message").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, received.size) }
    }
}
