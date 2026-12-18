package com.hebi.gallipick.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.hebi.gallipick.R
import com.hebi.gallipick.data.cloud.SupportSender
import kotlinx.coroutines.launch

internal const val GALLIPICK_SUPPORT_EMAIL = "asdlkj0104@gmail.com"
internal const val PLAY_SUBSCRIPTIONS_URL = "https://play.google.com/store/account/subscriptions"
private const val PLAY_REFUND_URL = "https://support.google.com/googleplay/workflow/9813244?hl=ko"
private const val ACCOUNT_DELETION_GUIDE = "https://hebi10.github.io/GalliPick/privacy.html#account-deletion"

internal enum class SupportTopic(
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

internal enum class SupportStart { TOPICS, ACCOUNT_APP, ACCOUNT_MAIL, DELETION }

@Composable
internal fun AccountSupportActions(sender: SupportSender?) {
    var start by rememberSaveable { mutableStateOf<SupportStart?>(null) }
    Text("고객 지원", style = MaterialTheme.typography.titleSmall, color = Ink)
    CloudStatusMessage("로그인 없이 문의할 수 있어요. 문의만으로 구독이 취소되거나 데이터가 삭제되지는 않아요.")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val buttons: @Composable (Modifier, Modifier) -> Unit = { app, mail ->
            ActionButton("앱에서 문의하기", { start = SupportStart.ACCOUNT_APP }, app, filled = true)
            ActionButton("메일 앱으로 보내기", { start = SupportStart.ACCOUNT_MAIL }, mail)
        }
        if (maxWidth < 320.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons(Modifier.fillMaxWidth(), Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons(Modifier.weight(1f), Modifier.weight(1f))
            }
        }
    }
    start?.let { SupportInquiryDialog(sender, start = it, onDismiss = { start = null }) }
}

@Composable
internal fun SupportInquiryDialog(
    sender: SupportSender?,
    billingOnly: Boolean = false,
    start: SupportStart = SupportStart.TOPICS,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val appName = stringResource(R.string.app_name)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val draft = rememberSaveableStateHolder()
    val accountApp = start == SupportStart.ACCOUNT_APP
    val accountMail = start == SupportStart.ACCOUNT_MAIL
    var selected by rememberSaveable {
        mutableStateOf(SupportTopic.CLOUD_ACCOUNT.takeIf { accountApp || start == SupportStart.DELETION })
    }
    var composing by rememberSaveable { mutableStateOf(accountApp) }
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
            "링크를 열 수 없습니다. 앱이나 메일로 문의해 주세요."
        }
    }

    fun goBack() {
        if (mailUnavailable != null) mailUnavailable = null else selected = null
        notice = null
    }

    val unavailableTopic = mailUnavailable
    val topic = selected
    if (composing && sender != null && topic != null && unavailableTopic == null) {
        draft.SaveableStateProvider("inquiry") {
            InAppInquiryDialog(
                initialTopic = topic,
                allowBillingTopic = accountApp,
                sender = sender,
                onMail = { chosen -> selected = chosen; openMail(chosen) },
                onDismiss = onDismiss,
            )
        }
        return
    }
    val title = (unavailableTopic ?: topic)?.label ?: when {
        accountMail -> "메일 문의 유형 선택"
        billingOnly -> "결제 및 환불"
        else -> "문의 유형 선택"
    }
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
                        if (sender != null) {
                            ActionButton("앱에서 문의하기", {
                                selected = unavailableTopic
                                mailUnavailable = null
                                composing = true
                            }, fullWidth, filled = true)
                        }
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
                    } else if (topic == null) {
                        val topics = when {
                            billingOnly -> listOf(SupportTopic.BILLING, SupportTopic.REFUND)
                            accountMail -> listOf(SupportTopic.CLOUD_ACCOUNT, SupportTopic.BILLING)
                            else -> SupportTopic.entries
                        }
                        if (accountMail) CloudStatusMessage("메일 앱에서 직접 보내면 발신 주소가 개발자에게 표시돼요.")
                        topics.forEach { choice ->
                            ActionButton(choice.label, {
                                if (accountMail) openMail(choice) else selected = choice
                            }, fullWidth)
                        }
                    } else {
                        when (topic) {
                            SupportTopic.BILLING -> {
                                Text("구독 변경과 취소는 Google Play에서 진행해 주세요.")
                                ActionButton("Google Play 구독 관리", { openLink(PLAY_SUBSCRIPTIONS_URL) }, fullWidth)
                            }
                            SupportTopic.REFUND -> {
                                Text("문의만으로 환불이 처리되지는 않아요.")
                                ActionButton("Google Play 환불 요청", { openLink(PLAY_REFUND_URL) }, fullWidth)
                            }
                            SupportTopic.CLOUD_ACCOUNT ->
                                ActionButton("계정·데이터 삭제 안내", { openLink(ACCOUNT_DELETION_GUIDE) }, fullWidth)
                            else -> Unit
                        }
                        ActionButton("앱에서 문의하기", { composing = true }, fullWidth,
                            filled = true, enabled = sender != null)
                        if (sender == null) CloudStatusMessage("이 버전에서는 앱 내 접수를 이용할 수 없어요. 메일 앱으로 문의해 주세요.")
                        ActionButton("메일 앱으로 보내기", { openMail(topic) }, fullWidth)
                        CloudStatusMessage("메일 앱에서 직접 보내면 발신 주소가 개발자에게 표시돼요.")
                    }
                    notice?.let { CloudStatusMessage(it) }
                }
            }
        },
        confirmButton = { TextAction("닫기", onDismiss) },
        dismissButton = {
            if ((selected != null && start == SupportStart.TOPICS) || unavailableTopic != null) TextAction("이전", ::goBack)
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
