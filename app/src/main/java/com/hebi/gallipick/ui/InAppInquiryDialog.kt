package com.hebi.gallipick.ui

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.data.cloud.SUPPORT_MESSAGE_LIMIT
import com.hebi.gallipick.data.cloud.SupportMessage
import com.hebi.gallipick.data.cloud.SupportResult
import com.hebi.gallipick.data.cloud.SupportSender
import com.hebi.gallipick.data.cloud.validSupportDraft
import com.hebi.gallipick.data.cloud.validSupportEmail
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun InAppInquiryDialog(
    initialTopic: SupportTopic,
    allowBillingTopic: Boolean,
    sender: SupportSender,
    onMail: (SupportTopic) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var topic by rememberSaveable { mutableStateOf(initialTopic) }
    var message by rememberSaveable { mutableStateOf("") }
    var reply by rememberSaveable { mutableStateOf<String?>(null) }
    var requestId by rememberSaveable { mutableStateOf<String?>(null) }
    var receipt by rememberSaveable { mutableStateOf<String?>(null) }
    var failure by rememberSaveable { mutableStateOf<SupportResult.Error?>(null) }
    var sending by remember { mutableStateOf(false) }
    val email = reply?.trim()
    val valid = validSupportDraft(message, email)
    val locked = sending || failure == SupportResult.Error.UNCERTAIN
    val full = Modifier.fillMaxWidth()
    val scroll = rememberScrollState()

    fun edited() {
        requestId = null
        failure = null
    }

    fun submit() {
        if (sending || !valid || receipt != null) return
        val id = requestId ?: UUID.randomUUID().toString().also { requestId = it }
        val inquiry = SupportMessage(id, topic.name, message.trim(), email)
        sending = true
        // A recreated screen may retry this same request, but must never resubmit automatically.
        val uncertain = failure == SupportResult.Error.UNCERTAIN
        failure = SupportResult.Error.UNCERTAIN
        scope.launch {
            val result = try {
                sender.send(inquiry)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                SupportResult.Error.UNCERTAIN
            }
            when (result) {
                is SupportResult.Accepted -> {
                    receipt = result.receiptId
                    message = ""
                    reply = null
                    edited()
                }
                SupportResult.Error.CONFLICT -> {
                    requestId = null
                    failure = SupportResult.Error.CONFLICT
                }
                is SupportResult.Error -> if (!uncertain) failure = result
            }
            sending = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        containerColor = AppSurface,
        titleContentColor = Ink,
        textContentColor = Muted,
        title = { Text(if (receipt != null) "문의가 접수됐어요" else topic.label) },
        text = {
            Column(
                full.heightIn(max = 440.dp).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val number = receipt
                if (number != null) {
                    Text("접수번호 $number", color = Ink)
                    Text("접수번호를 보관해 주세요. 익명 문의에는 개별 답변을 드릴 수 없어요.")
                    ActionButton("접수번호 복사", {
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("접수번호", number))) }
                    }, full)
                    return@Column
                }
                if (allowBillingTopic) {
                    val other = if (topic == SupportTopic.CLOUD_ACCOUNT) SupportTopic.BILLING else SupportTopic.CLOUD_ACCOUNT
                    ActionButton(other.label + "로 변경", { topic = other; edited() }, full, enabled = !locked)
                }
                Column(Modifier.selectableGroup()) {
                    listOf(false, true).forEach { wantsReply ->
                        val selected = (reply != null) == wantsReply
                        Row(
                            full.heightIn(min = 48.dp).selectable(selected, enabled = !locked, role = Role.RadioButton) {
                                if (!selected) {
                                    reply = if (wantsReply) "" else null
                                    edited()
                                }
                            },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(selected, onClick = null, enabled = !locked)
                            Text(if (wantsReply) "이메일로 답변 받기" else "익명으로 보내기", color = Ink)
                        }
                    }
                }
                if (email == null) {
                    Text("이메일 없이 보낼 수 있어요. 개별 답변은 받을 수 없어요.")
                } else {
                    OutlinedTextField(
                        value = reply.orEmpty(),
                        onValueChange = { reply = it; edited() },
                        modifier = full.testTag("support-reply"),
                        label = { Text("답변 받을 이메일") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        isError = email.isNotEmpty() && !validSupportEmail(email),
                        singleLine = true,
                        readOnly = locked,
                    )
                    if (email.isNotEmpty() && !validSupportEmail(email)) Text("이메일 주소를 확인해 주세요.")
                }
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it; edited() },
                    modifier = full.testTag("support-message"),
                    label = { Text("문의 내용") },
                    supportingText = { Text("${message.length} / $SUPPORT_MESSAGE_LIMIT") },
                    minLines = 3, maxLines = 5,
                    readOnly = locked,
                    isError = message.length > SUPPORT_MESSAGE_LIMIT,
                )
                Text("계정 정보, 주문번호, 비밀번호 등 개인정보는 적지 마세요.", style = MaterialTheme.typography.bodySmall)
                if (!sending) failure?.let {
                    LaunchedEffect(it) {
                        withFrameNanos { }
                        scroll.animateScrollTo(scroll.maxValue)
                    }
                    Text(it.description(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Ink)
                    if (!locked) {
                        Text("메일 앱에는 빈 양식이 열려요. 직접 전송하면 발신 주소가 표시돼요.")
                        ActionButton("메일 앱 열기", { onMail(topic) }, full)
                    }
                }
            }
        },
        confirmButton = {
            if (receipt == null) {
                val label = when {
                    sending -> "보내는 중"
                    failure == SupportResult.Error.CONFLICT -> "새로 보내기"
                    failure != null -> "다시 시도"
                    else -> "보내기"
                }
                ActionButton(label, ::submit, filled = true, enabled = !sending && valid)
            } else TextAction("확인", onDismiss)
        },
        dismissButton = { if (!sending && receipt == null) TextAction("닫기", onDismiss) },
    )
}

private fun SupportResult.Error.description() = when (this) {
    SupportResult.Error.OFFLINE -> "연결하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요."
    SupportResult.Error.UNCERTAIN -> "접수 여부를 확인하지 못했어요. 다시 시도하면 같은 요청으로 접수 여부를 확인해요."
    SupportResult.Error.INVALID -> "문의 내용과 답변 주소를 확인해 주세요."
    SupportResult.Error.CONFLICT -> "다른 문의에서 이미 사용한 요청 번호예요. 내용을 확인한 뒤 새 번호로 보내 주세요."
    SupportResult.Error.LIMIT -> "문의가 많아요. 잠시 후 다시 시도해 주세요."
    SupportResult.Error.UNAVAILABLE -> "지금은 앱 내 접수를 이용할 수 없어요. 잠시 후 다시 시도하거나 메일 앱을 이용해 주세요."
}
