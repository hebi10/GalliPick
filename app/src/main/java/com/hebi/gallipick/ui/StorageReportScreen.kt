package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import java.time.LocalDate
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private fun changeLabel(current: Long, baseline: Long): String = when {
    current == baseline -> "변동 없음"
    current > baseline -> "+${bytesLabel(current - baseline)}"
    else -> "−${bytesLabel(baseline - current)}"
}

@Composable
internal fun StorageReportScreen(state: AppUiState, vm: AppViewModel, back: () -> Unit) {
    val records by vm.storageDays.collectAsStateWithLifecycle()
    val days = if (state.access == MediaAccess.FULL) records else emptyList()
    val latest = days.lastOrNull()
    var period by remember { mutableIntStateOf(30) }
    val window = days.filter { it.day >= (latest?.day ?: 0L) - period + 1 }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("용량 변화 리포트", back)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(when {
                    state.totalStorageBytes == 0L -> "내부 저장공간 확인 중"
                    state.freeStorageBytes !in 0..state.totalStorageBytes -> "내부 저장공간 확인 불가"
                    else -> "내부 저장공간 ${bytesLabel(state.freeStorageBytes)} 남음"
                }, style = MaterialTheme.typography.titleMedium)
                Text("전체 접근으로 목록을 새로 읽은 날의 마지막 용량 합계만 기기에 최대 90일 보관합니다. 갤러리 합계는 외장 저장소도 포함할 수 있습니다.", color = Muted)
                TextAction("다시 측정", vm::refresh)
            }
            if (latest != null) {
                item {
                    val forecast = lowStorageDays(days)
                    Text(when (forecast) {
                        null -> "여유 공간 감소 추세를 추정할 자료가 충분하지 않습니다."
                        0L -> "현재 여유 공간이 5 GB 이하입니다."
                        else -> "현재 추세라면 약 ${forecast}일 뒤에 여유 공간이 5 GB 이하가 됩니다."
                    })
                    Text("최근 30일 중 7일 이상 간격으로 3일 이상 측정했을 때의 내부 저장공간 추정치입니다. 다른 앱의 사용량에도 영향을 받습니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    Row {
                        for (n in listOf(7, 30, 90)) ActionButton("${n}일", { period = n }, Modifier.weight(1f), filled = period == n)
                    }
                    val start = window.first()
                    Text("${LocalDate.ofEpochDay(start.day)} ~ ${LocalDate.ofEpochDay(latest.day)} · ${window.size}일 측정")
                    Text("사진 ${bytesLabel(latest.photos)} · ${changeLabel(latest.photos, start.photos)}")
                    Text("영상 ${bytesLabel(latest.videos)} · ${changeLabel(latest.videos, start.videos)}")
                    Text("내부 여유 공간 · ${changeLabel(latest.free, start.free)}")
                }
            } else item { Text(if (state.access == MediaAccess.FULL) "아직 측정 기록이 없습니다." else "전체 접근이 필요한 리포트입니다.") }
            item { StorageAlerts() }
            item { Text("홈 화면 위젯에서 GalliPick을 추가하면 앱을 열지 않고도 내부 여유 공간을 볼 수 있습니다.") }
            items(window.asReversed()) { sample ->
                Text("${LocalDate.ofEpochDay(sample.day)} · 여유 ${bytesLabel(sample.free)}")
                Text("사진 ${bytesLabel(sample.photos)} · 영상 ${bytesLabel(sample.videos)}", color = Muted)
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
