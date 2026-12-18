package com.hebi.gallipick.ui

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.data.cloud.CloudAccountBackend
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudAccountIdentity
import com.hebi.gallipick.data.cloud.CloudAccountSession
import com.hebi.gallipick.data.cloud.CloudBilling
import com.hebi.gallipick.data.cloud.CloudBillingSession
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupportInquiryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun generalTopicOffersBothChannelsBeforeOpeningAnyExternalApp() {
        val launches = mutableListOf<Intent>()
        openSettings { launches.add(it) }
        compose.onNodeWithText("일반 문의").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(launches.isEmpty()) }
        compose.onNodeWithText("앱에서 문의하기").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().assertIsDisplayed()
    }

    @Test fun settingsOpensTopicSpecificMailAndExistingAccountDeletionGuide() {
        val launches = mutableListOf<Intent>()
        openSettings { launches.add(it) }

        for (label in listOf("일반 문의", "오류 신고", "기능 제안")) {
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().performClick()
            compose.onNodeWithText("이전").performClick()
        }
        compose.onNodeWithText("클라우드·계정 문의").performScrollTo().performClick()
        compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().performClick()
        compose.onNodeWithText("계정·데이터 삭제 안내").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals(5, launches.size)
            assertMail(launches[0], "일반 문의", "문의 내용")
            assertMail(launches[1], "오류 신고", "문제를 재현하는 방법")
            assertMail(launches[2], "기능 제안", "원하는 기능")
            assertMail(launches[3], "클라우드·계정 문의", "문제가 발생한 기능")
            assertEquals(Intent.ACTION_VIEW, launches[4].action)
            assertEquals("https://hebi10.github.io/GalliPick/privacy.html#account-deletion", launches[4].dataString)
        }
    }

    @Test fun billingShortcutOffersSeparateRefundAndSubscriptionActionsWhileSignedOut() {
        val launches = mutableListOf<Intent>()
        val context = recordingContext { launches.add(it) }
        val backend = object : CloudAccountBackend {
            override val account = MutableStateFlow<CloudAccountIdentity?>(null)
            override suspend fun signIn(googleIdToken: String) = error("No account needed")
            override fun signOut() = Unit
            override suspend fun clearGoogleState() = Unit
        }
        val connection = CloudAccountConnection(
            session = CloudAccountSession(backend),
            billing = object : CloudBilling {
                override fun open(uid: String): CloudBillingSession = error("No billing session needed")
            },
            getGoogleIdToken = { error("No sign-in needed") },
        )
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalContext provides context) {
                    CloudScreen(connection) { route ->
                        if (route == CloudRoute.BILLING) {
                            CloudBillingSection(connection, compose.activity) { _, _ -> }
                        }
                    }
                }
            }
        }

        compose.onNodeWithText("요금제·결제").performScrollTo().performClick()
        compose.onNodeWithText("결제·환불 문의").performScrollTo().performClick()
        compose.onNodeWithText("일반 문의").assertDoesNotExist()
        compose.onNodeWithText("환불 요청").performScrollTo().performClick()
        compose.onNodeWithText("Google Play 환불 요청").performScrollTo().performClick()
        compose.onNodeWithText("앱에서 문의하기").assertExists()
        compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().performClick()
        compose.onNodeWithText("이전").performClick()
        compose.onNodeWithText("결제·구독 문의").performScrollTo().performClick()
        compose.onNodeWithText("Google Play 구독 관리").performScrollTo().performClick()
        compose.onNodeWithText("앱에서 문의하기").assertExists()
        compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals(4, launches.size)
            assertEquals(Intent.ACTION_VIEW, launches[0].action)
            assertEquals("https://support.google.com/googleplay/workflow/9813244?hl=ko", launches[0].dataString)
            assertMail(launches[1], "환불 문의", "주문번호 (선택)")
            assertEquals(Intent.ACTION_VIEW, launches[2].action)
            assertEquals("https://play.google.com/store/account/subscriptions", launches[2].dataString)
            assertMail(launches[3], "결제·구독 문의", "상품명 (선택)")
        }
    }

    @Test fun missingMailAppLetsUsersCopyRecipientAndTemplate() {
        openSettings { throw ActivityNotFoundException("No email handler in this test") }
        compose.onNodeWithText("일반 문의").performScrollTo().performClick()
        compose.onNodeWithText("메일 앱으로 보내기").performScrollTo().performClick()
        compose.onNodeWithText("메일 앱을 열 수 없습니다.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("이메일 주소 복사").performScrollTo().performClick()
        compose.onNodeWithText("이메일 주소를 복사했습니다.").assertIsDisplayed()
        assertClipboardContains("asdlkj0104@gmail.com")

        compose.onNodeWithText("문의 양식 복사").performScrollTo().performClick()
        compose.onNodeWithText("문의 양식을 복사했습니다.").assertIsDisplayed()
        assertClipboardContains("문의 내용")
    }

    private fun openSettings(launch: (Intent) -> Unit) {
        val context = recordingContext(launch)
        val viewModel = AppViewModel(compose.activity.application)
        compose.setContent {
            GalliPickTheme {
                CompositionLocalProvider(LocalContext provides context) {
                    SettingsScreen(AppUiState(), viewModel, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText("문의하기").performScrollTo().performClick()
    }

    private fun recordingContext(launch: (Intent) -> Unit) = object : ContextWrapper(compose.activity) {
        override fun startActivity(intent: Intent) = launch(intent)
    }

    private fun assertMail(intent: Intent, subject: String, formField: String) {
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        val raw = requireNotNull(intent.dataString)
        assertEquals("mailto:asdlkj0104@gmail.com", raw.substringBefore('?'))
        assertEquals("[갤러리픽] $subject", Uri.decode(raw.substringAfter("subject=").substringBefore('&')))
        assertEquals(null, intent.type)
        assertEquals(null, intent.extras)
        val body = Uri.decode(raw.substringAfter("&body="))
        assertTrue(body.contains(formField))
        val version = compose.activity.packageManager.getPackageInfo(compose.activity.packageName, 0).versionName
        assertTrue(body.endsWith("앱 버전: $version"))
    }

    private fun assertClipboardContains(expected: String) {
        compose.runOnIdle {
            val manager = checkNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
            val clip = checkNotNull(manager.primaryClip)
            assertTrue(clip.getItemAt(0).text.toString().contains(expected))
        }
    }
}
