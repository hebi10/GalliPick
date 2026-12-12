package com.hebi.gallipick.update

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.shape.RoundedCornerShape
import com.hebi.gallipick.ui.ActionButton
import com.hebi.gallipick.ui.AppSurface
import com.hebi.gallipick.ui.Ink
import com.hebi.gallipick.ui.Line
import com.hebi.gallipick.ui.Muted

@Composable
internal fun PlayUpdateNotice(canPresent: Boolean, canInterrupt: () -> Boolean, installNotice: Boolean) {
    val updates = LocalPlayUpdates.current ?: return
    val currentGuard by rememberUpdatedState(canInterrupt)
    val prompt = updates.prompt(canPresent) ?: return
    if ((prompt == UpdatePrompt.INSTALL) != installNotice) return

    val dismiss = { updates.dismiss(prompt) }
    val confirm = { updates.act(prompt) { currentGuard() } }
    if (installNotice) {
        UpdatePanel(prompt, updates.actionFailed, updates.busy, confirm, dismiss)
    } else {
        Dialog(onDismissRequest = dismiss) {
            UpdatePanel(prompt, updates.actionFailed, updates.busy, confirm, dismiss)
        }
    }
}

@Composable
private fun UpdatePanel(
    prompt: UpdatePrompt,
    failed: Boolean,
    busy: Boolean,
    confirm: () -> Unit,
    dismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val installation = prompt == UpdatePrompt.INSTALL
    val label = when (prompt) {
        UpdatePrompt.DOWNLOAD -> "업데이트"
        UpdatePrompt.STORE -> "Google Play에서 열기"
        UpdatePrompt.INSTALL -> "재시작 후 설치"
    }
    Surface(
        modifier = Modifier.padding(if (installation) 12.dp else 0.dp).widthIn(max = 336.dp).fillMaxWidth()
            .testTag(if (installation) "play-update-install" else "play-update-offer"),
        shape = RoundedCornerShape(16.dp),
        color = AppSurface,
        border = BorderStroke(1.dp, Line),
    ) {
        BoxWithConstraints(Modifier.padding(if (installation) 12.dp else 20.dp)) {
            val stacked = maxWidth < 245.dp || LocalDensity.current.fontScale > 1.25f || prompt == UpdatePrompt.STORE
            val panelContent = if (installation) Modifier else Modifier.verticalScroll(rememberScrollState())
            Column(panelContent, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (installation) "업데이트 준비 완료" else "업데이트가 있어요",
                    modifier = Modifier.semantics { heading() },
                    color = Ink,
                    style = if (installation) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                )
                if (!installation) {
                    Text("Google Play에서 새 버전을 받을 수 있어요.", color = Muted,
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (failed) {
                    Text(
                        if (installation) "설치하지 못했어요. 다시 시도해 주세요."
                        else "업데이트를 시작하지 못했어요. 다시 시도해 주세요.",
                        color = colors.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        UpdateButton("나중에", dismiss, Modifier.fillMaxWidth(), filled = false)
                        UpdateButton(label, confirm, Modifier.fillMaxWidth(), filled = true, enabled = !busy)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UpdateButton("나중에", dismiss, Modifier.weight(1f), filled = false)
                        UpdateButton(label, confirm, Modifier.weight(1f), filled = true, enabled = !busy)
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateButton(
    label: String,
    action: () -> Unit,
    modifier: Modifier,
    filled: Boolean,
    enabled: Boolean = true,
) {
    ActionButton(label, action, modifier, filled = filled, enabled = enabled)
}
