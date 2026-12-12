package com.hebi.gallipick.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.hebi.gallipick.R
import kotlinx.coroutines.launch

internal const val GALLIPICK_SUPPORT_EMAIL = "asdlkj0104@gmail.com"
internal const val PLAY_SUBSCRIPTIONS_URL = "https://play.google.com/store/account/subscriptions"
private const val PLAY_REFUND_URL = "https://support.google.com/googleplay/workflow/9813244?hl=ko"
private const val ACCOUNT_DELETION_GUIDE = "https://hebi10.github.io/GalliPick/privacy.html#account-deletion"

private enum class SupportTopic(
    val label: String,
    val fields: String,
    val subject: String = label,
) {
    GENERAL("일반 문의", "문의 내용:"),
    ERROR_REPORT("오류 신고", "문제가 발생한 화면:\n문제를 재현하는 방법:\n발생한 오류:"),
    FEATURE_REQUEST("기능 제안", "어떤 상황에서 필요한가요?\n원하는 기능:"),
    BILLING("결제·구독 문의", "상품명 (선택):\n결제일 (선택):\n문의 내용:"),
    REFUND(
        "환불 요청",
        "상품명 (선택):\n결제일 (선택):\n결제 금액 (선택):\n주문번호 (선택):\n환불 사유:",
        subject = "환불 문의",
    ),
    CLOUD_ACCOUNT("클라우드·계정 문의", "문제가 발생한 기능:\n발생 시점 (선택):\n문의 내용:"),
}

@Composable
internal fun SupportInquiryDialog(billingOnly: Boolean = false, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val appName = stringResource(R.string.app_name)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf<SupportTopic?>(null) }
    var mailUnavailable by rememberSaveable { mutableStateOf<SupportTopic?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }

    fun subject(topic: SupportTopic) = "[$appName] ${topic.subject}"
    fun body(topic: SupportTopic): String {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        return "${topic.fields}\n\n앱 버전: ${version ?: "확인할 수 없음"}"
    }

    fun openMail(topic: SupportTopic) {
        val uri = ("mailto:$GALLIPICK_SUPPORT_EMAIL?subject=${Uri.encode(subject(topic))}" +
            "&body=${Uri.encode(body(topic))}").toUri()
        notice = null
        if (!startExternalActivity(context, Intent(Intent.ACTION_SENDTO, uri))) {
            mailUnavailable = topic
        }
    }

    fun openLink(url: String) {
        notice = if (startExternalActivity(context, Intent(Intent.ACTION_VIEW, url.toUri()))) {
            null
        } else {
            "링크를 열 수 없습니다. 메일로 문의해 주세요."
        }
    }

    fun goBack() {
        if (mailUnavailable != null) mailUnavailable = null else selected = null
        notice = null
    }

    val unavailableTopic = mailUnavailable
    val title = (unavailableTopic ?: selected)?.label
        ?: if (billingOnly) "결제 및 환불" else "문의 유형 선택"
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppSurface,
        titleContentColor = Ink,
        textContentColor = Muted,
        title = { Text(title) },
        text = {
            key(selected, unavailableTopic) {
                val fullWidth = Modifier.fillMaxWidth()
                Column(
                    fullWidth.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (unavailableTopic != null) {
                        Text("메일 앱을 열 수 없습니다. 주소와 양식을 복사해 이용해 주세요.")
                        Text(GALLIPICK_SUPPORT_EMAIL)
                        ActionButton("이메일 주소 복사", {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("지원 이메일", GALLIPICK_SUPPORT_EMAIL)))
                                notice = "이메일 주소를 복사했습니다."
                            }
                        }, fullWidth)
                        ActionButton("문의 양식 복사", {
                            scope.launch {
                                val form = "제목: ${subject(unavailableTopic)}\n\n${body(unavailableTopic)}"
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("문의 양식", form)))
                                notice = "문의 양식을 복사했습니다."
                            }
                        }, fullWidth)
                    } else {
                        when (selected) {
                            SupportTopic.BILLING -> {
                                Text("구독을 변경하거나 취소하려면 Google Play에서 관리해 주세요.")
                                ActionButton("Google Play 구독 관리", { openLink(PLAY_SUBSCRIPTIONS_URL) }, fullWidth)
                                ActionButton("결제 문의 메일 작성", { openMail(SupportTopic.BILLING) }, fullWidth)
                            }
                            SupportTopic.REFUND -> {
                                Text("개발자에게 문의할 때는 주문번호를 알고 있다면 함께 적어 주세요.")
                                ActionButton("Google Play 환불 요청", { openLink(PLAY_REFUND_URL) }, fullWidth)
                                ActionButton("개발자에게 메일 문의", { openMail(SupportTopic.REFUND) }, fullWidth)
                            }
                            SupportTopic.CLOUD_ACCOUNT -> {
                                ActionButton("클라우드·계정 문의 메일 작성", { openMail(SupportTopic.CLOUD_ACCOUNT) }, fullWidth)
                                ActionButton("계정·데이터 삭제 안내", { openLink(ACCOUNT_DELETION_GUIDE) }, fullWidth)
                            }
                            else -> {
                                val topics = if (billingOnly) {
                                    listOf(SupportTopic.BILLING, SupportTopic.REFUND)
                                } else {
                                    SupportTopic.entries
                                }
                                topics.forEach { topic ->
                                    ActionButton(topic.label, {
                                        when (topic) {
                                            SupportTopic.BILLING, SupportTopic.REFUND, SupportTopic.CLOUD_ACCOUNT -> selected = topic
                                            else -> openMail(topic)
                                        }
                                    }, fullWidth)
                                }
                            }
                        }
                    }
                    notice?.let { CloudStatusMessage(it) }
                }
            }
        },
        confirmButton = { TextAction("닫기", onDismiss) },
        dismissButton = {
            if (selected != null || unavailableTopic != null) TextAction("이전", ::goBack)
        },
    )
}

internal fun startExternalActivity(context: Context, intent: Intent): Boolean = try {
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
