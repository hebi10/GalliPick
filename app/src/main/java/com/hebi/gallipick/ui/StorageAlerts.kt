package com.hebi.gallipick.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hebi.gallipick.data.configureStorageAlerts
import com.hebi.gallipick.data.storageAlertLimit
import com.hebi.gallipick.data.storageAlertLimits
import com.hebi.gallipick.data.storageAlertsAllowed
import kotlinx.coroutines.launch

@Composable
internal fun StorageAlerts() {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var current by remember { mutableIntStateOf(storageAlertLimit(app)) }
    var selected by rememberSaveable { mutableIntStateOf(current.takeIf { it > 0 } ?: 5) }
    var pending by rememberSaveable { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(storageAlertsAllowed(app)) }
    var message by remember { mutableStateOf("") }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        current = storageAlertLimit(app)
        allowed = storageAlertsAllowed(app)
        if (allowed) message = ""
    }

    fun change(limit: Int) {
        saving = true
        message = ""
        scope.launch {
            try {
                val saved = configureStorageAlerts(app, limit)
                current = storageAlertLimit(app)
                allowed = storageAlertsAllowed(app)
                if (!saved) message = "알림 설정을 변경하지 못했습니다. 기기 설정을 확인하고 다시 시도해 주세요."
            } finally {
                saving = false
            }
        }
    }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val limit = pending
        pending = 0
        allowed = storageAlertsAllowed(app)
        if (limit > 0) {
            if (granted && allowed) change(limit)
            else message = "권한을 허용하지 않아 새 알림을 설정하지 않았습니다."
        }
    }
    GalliCard(Modifier.fillMaxWidth()) {
        Text("저장공간 부족 알림", style = MaterialTheme.typography.titleMedium)
        Text(when {
            current == 0 -> "꺼짐"
            !allowed -> "기기에서 알림 차단 중 · ${current}GB 미만"
            else -> "켜짐 · ${current}GB 미만"
        }, style = MaterialTheme.typography.bodyMedium)
        Text("약 12시간마다 내부 저장공간을 확인합니다. 남은 공간이 기준 아래로 내려가면 한 번 알리고, 공간이 회복되면 다시 알릴 수 있습니다.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
        val busy = saving || pending > 0
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            storageAlertLimits.forEach { limit ->
                FilterChoice("${limit}GB", selected == limit) {
                    if (!busy) {
                        selected = limit
                        message = ""
                    }
                }
            }
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        if (current != selected || !allowed) {
            ActionButton(if (current == 0) "알림 켜기" else if (!allowed) "알림 허용 및 적용" else "기준 변경",
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        pending = selected
                        request.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (storageAlertsAllowed(app)) {
                        change(selected)
                    } else {
                        allowed = false
                        message = "기기 알림 설정에서 저장공간 부족 알림을 허용해 주세요."
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !busy, filled = true)
        }
        if (current != 0) {
            ActionButton("알림 끄기", { change(0) }, Modifier.fillMaxWidth(), enabled = !busy)
        }
        if (!allowed && (current != 0 || message.isNotEmpty())) {
            TextAction("기기 알림 설정 열기", {
                try {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
                } catch (_: ActivityNotFoundException) {
                    message = "기기 설정에서 갤러리픽 알림 권한을 확인해 주세요."
                }
            })
        }
    }
}
