package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.R
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.individualProtection
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    state: AppUiState,
    vm: AppViewModel,
    requestAccess: () -> Unit,
    openSettings: () -> Unit,
    openTrash: () -> Unit,
    adsPrivacyOptionsRequired: Boolean = false,
    onAdsPrivacyOptions: () -> Unit = {},
    openAdRemoval: (() -> Unit)? = null,
    adRemoval: AdRemovalStatus = AdRemovalStatus.NOT_PURCHASED,
    photoListView: Boolean = false,
    onPhotoListViewChange: (Boolean) -> Unit = {},
    cloudConnection: CloudAccountConnection? = null,
    onChangeAdvertisingAge: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    onInbox: (() -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    val appName = stringResource(R.string.app_name)
    val cloudAccount = cloudConnection?.session?.account?.collectAsStateWithLifecycle()?.value
    val settingsScroll = rememberScrollState()
    var showSecretPasswordSettings by remember { mutableStateOf(false) }
    var secretPasswordRegistered by remember(cloudAccount?.uid) { mutableStateOf(false) }
    if (showSecretPasswordSettings) {
        SecretCloudPasswordSettings(
            connection = cloudConnection,
            onClose = { showSecretPasswordSettings = false },
            onRegistered = {
                secretPasswordRegistered = true
                showSecretPasswordSettings = false
            },
        )
        return
    }
    var confirmClear by remember { mutableStateOf(false) }
    var cacheCleared by remember { mutableStateOf(false) }
    var confirmEmptyMonth by remember { mutableStateOf(false) }
    var confirmClearOcr by remember { mutableStateOf(false) }
    var showProtectedFolders by rememberSaveable { mutableStateOf(false) }
    var showAccess by rememberSaveable { mutableStateOf(false) }
    var showSupport by rememberSaveable(cloudAccount?.uid) { mutableStateOf(false) }
    if (showProtectedFolders) {
        ProtectedFolderSettings(
            state, remember(vm) { vm.repository.individualProtection() }, vm::protectFolder,
            close = { showProtectedFolders = false },
        )
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxWidth < 440.dp * fontScale
        val gridWidth = (maxWidth - 24.dp).coerceAtLeast(0.dp)
        Column(
            Modifier.fillMaxHeight().widthIn(max = 660.dp).fillMaxWidth()
                .verticalScroll(settingsScroll)
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GalliBrandMark(Modifier.size(32.dp))
                SectionTitle("설정")
            }
            SettingsGroupTitle("개인정보")
            Column(Modifier.fillMaxWidth().galliCardSurface(AppSurface)) {
                SettingsShortcut(
                    "미디어 접근", Icons.Outlined.PhotoLibrary, when (state.access) {
                        MediaAccess.NONE -> "권한 없음"
                        MediaAccess.PARTIAL -> "일부 허용"
                        MediaAccess.FULL -> "전체 허용"
                    }, expanded = showAccess,
                ) { showAccess = !showAccess }
                if (showAccess) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("사진과 영상은 기기에서 분석해요. 클라우드 백업은 별도로 선택할 수 있어요.",
                            color = Muted, style = MaterialTheme.typography.bodyMedium)
                        ActionButton("접근 범위 변경", requestAccess, Modifier.fillMaxWidth())
                        ActionButton("앱 권한 설정", openSettings, Modifier.fillMaxWidth())
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GalliIcon(Icons.Outlined.VisibilityOff, null, Modifier.size(24.dp))
                    Text("홈 미리보기 숨기기", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = state.homePreviewHidden, onCheckedChange = vm::setHomePreviewHidden,
                        modifier = Modifier.semantics { contentDescription = "홈 미리보기 숨기기" })
                }
                if (state.homePreviewHidden) {
                    Text("홈의 사진과 촬영 정보를 가렸어요. 비교 화면에서는 볼 수 있어요.",
                        Modifier.padding(horizontal = 12.dp), color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
                SettingsShortcut("보호 폴더", Icons.Outlined.Lock, "${state.protectedFolders.size}개") {
                    showProtectedFolders = true
                }
            }
            if (onHistory != null || onInbox != null) {
                SettingsGroupTitle("기록")
                Column(Modifier.fillMaxWidth().galliCardSurface(AppSurface)) {
                    onHistory?.let {
                        SettingsShortcut("정리 기록과 복원", Icons.Outlined.History,
                            "${state.cleanupHistory.size}건", onClick = it)
                    }
                    onInbox?.let {
                        SettingsShortcut("검토 기록 관리", Icons.Outlined.CollectionsBookmark,
                            "결정 ${state.reviewEntries.size}건", onClick = it)
                    }
                }
            }
            if (vm.memoryExperiment) SettingsSection("추억 보기 실험") {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("이번 달 고른 사진", Modifier.weight(1f))
                    Switch(checked = state.monthSince > 0, onCheckedChange = vm::startMonth,
                        modifier = Modifier.semantics { contentDescription = "이번 달 고른 사진" })
                }
                Text("켠 뒤 이번 달에 남김으로 저장한 사진을 기기에서만 모아 봐요. 끄면 모아보기가 비워지고 원본과 검토함은 유지돼요.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                if (state.monthSince > 0) TextAction("이번 달 모아보기 비우기", { confirmEmptyMonth = true })
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("1년 전 오늘", Modifier.weight(1f))
                    Switch(checked = state.anniversaryEnabled, onCheckedChange = vm::setAnniversary,
                        modifier = Modifier.semantics { contentDescription = "1년 전 오늘" })
                }
                Text("허용한 사진 중 정확히 1년 전 오늘 촬영한 사진을 찾아요. 홈 미리보기를 숨기면 두 모음 모두 표시하지 않아요.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (openAdRemoval != null) {
                SettingsSection("광고 및 구독") {
                    Text(
                        "클라우드 구독 혜택과 결제 상태를 확인할 수 있습니다.",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    ActionButton(
                        if (adRemoval == AdRemovalStatus.VERIFIED_AD_FREE) "구독 관리" else "광고 제거",
                        openAdRemoval,
                        Modifier.fillMaxWidth(),
                        icon = Icons.Outlined.CreditCard,
                    )
                }
            }
            SettingsGroupTitle("화면")
            SettingsSection("파일 보기") {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("파일 탭을 기기 폴더로 열기", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.fileFolderView, onCheckedChange = vm::setFileFolderView,
                        modifier = Modifier.semantics { contentDescription = "파일 탭을 기기 폴더로 열기" })
                }
                Text("같은 폴더 이름도 저장소와 전체 경로로 나눠 보여요. 검색 결과는 바로 열려요.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                Text("파일 보기 방식", style = MaterialTheme.typography.bodyMedium)
                FlowRow(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = !photoListView,
                        onClick = { onPhotoListViewChange(false) },
                        label = { Text("격자") },
                    )
                    FilterChip(
                        selected = photoListView,
                        onClick = { onPhotoListViewChange(true) },
                        label = { Text("목록") },
                    )
                }
                if (!photoListView) {
                    Text("한 줄에 표시할 파일 수", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(
                        Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf<Int?>(null, 2, 3, 4, 5, 6).forEach { columns ->
                            FilterChip(
                                selected = state.fileGridColumns == columns,
                                onClick = { vm.setFileGridColumns(columns) },
                                label = { Text(columns?.let { "${it}개" } ?: "자동") },
                            )
                        }
                    }
                    Text("작은 화면에서는 표시 개수를 줄여 터치 영역을 확보합니다.",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                    val requested = state.fileGridColumns
                    if (requested != null) {
                        val applied = resolvedFileGridColumns(requested, gridWidth, fontScale, tablet = gridWidth >= 720.dp)
                        if (applied < requested) {
                            Text("현재 화면에서는 한 줄에 ${applied}개가 표시됩니다.",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            SettingsSection("화면 테마") {
                Text("기기 설정을 따르거나 모드를 직접 선택하세요.", color = Muted, style = MaterialTheme.typography.bodySmall)
                Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    AppThemeMode.entries.forEach { mode ->
                        val selected = state.themeMode == mode
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
                                .clip(RoundedCornerShape(GalliUiMetrics.buttonCorner))
                                .background(if (selected) Panel else androidx.compose.ui.graphics.Color.Transparent)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = { vm.setThemeMode(mode) },
                                    indication = null, interactionSource = remember { MutableInteractionSource() })
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(when (mode) {
                                AppThemeMode.SYSTEM -> "기기 설정 따르기"
                                AppThemeMode.LIGHT -> "라이트 모드"
                                AppThemeMode.DARK -> "다크 모드"
                            }, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            SettingsGroupTitle("파일 관리")
            SettingsSection("휴지통") {
                Text("보관 중 ${state.trashed.size}개 · 파일 용량 ${bytesLabel(state.trashed.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.bodyMedium)
                Text("복원은 Android 시스템 확인을 거쳐 진행합니다. 영구 삭제 기능은 제공하지 않습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
                ActionButton("휴지통 열기", openTrash, Modifier.fillMaxWidth(), icon = Icons.Outlined.RestoreFromTrash)
            }
            SettingsSection("분석 캐시") {
                Text("중복 분석 결과와 해시 캐시를 비웁니다. 사진·동영상 원본은 유지됩니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
                ActionButton("분석 캐시 비우기", { confirmClear = true }, Modifier.fillMaxWidth())
                if (cacheCleared) {
                    CloudStatusMessage("분석 캐시를 비웠습니다.")
                    val accessibility = LocalAccessibilityManager.current
                    LaunchedEffect(Unit) {
                        delay(accessibility?.calculateRecommendedTimeoutMillis(4_000L, containsText = true) ?: 4_000L)
                        cacheCleared = false
                    }
                }
            }
            SettingsSection("사진 글자 검색 데이터") {
                Text("기기 안에 저장된 사진 속 글자 색인 ${state.ocrEntryCount}건을 관리합니다.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                Text("초기화해도 사진·동영상 원본, 기존 사진 분석 결과, 보호 설정은 유지됩니다.",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
                ActionButton("사진 글자 색인 초기화", { confirmClearOcr = true }, Modifier.fillMaxWidth())
            }
            if (adsPrivacyOptionsRequired || onChangeAdvertisingAge != null) {
                SettingsSection("광고 개인정보") {
                    if (adsPrivacyOptionsRequired) {
                        ActionButton("광고 개인정보 선택 변경", onAdsPrivacyOptions, Modifier.fillMaxWidth())
                    }
                    onChangeAdvertisingAge?.let {
                        ActionButton("연령대 다시 확인", it, Modifier.fillMaxWidth())
                    }
                }
            }
            SettingsGroupTitle("클라우드 설정")
            SettingsSection("시크릿 클라우드") {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("클라우드 탭에 표시", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = state.secretCloudVisible,
                        onCheckedChange = vm::setSecretCloudVisible,
                        modifier = Modifier.semantics { contentDescription = "시크릿 클라우드 표시" },
                    )
                }
                ActionButton("비밀번호 설정", {
                    secretPasswordRegistered = false
                    showSecretPasswordSettings = true
                }, Modifier.fillMaxWidth())
                if (secretPasswordRegistered) CloudStatusMessage("비밀번호를 설정했습니다")
            }
            if (cloudConnection != null && cloudAccount != null) {
                SettingsSection("계정 관리") {
                    Text("$appName 클라우드 계정 및 연관 데이터 탈퇴를 요청할 수 있습니다.",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                    CloudAccountDeletionButton(cloudConnection)
                }
            }
            SettingsGroupTitle("지원")
            SettingsSection("고객 지원") {
                ActionButton("문의하기", { showSupport = true }, Modifier.fillMaxWidth())
            }
            SettingsSection("개인정보 안내") {
                Text("기기 파일 정리·검색·중복 분석은 기기에서 처리합니다. 클라우드 백업을 선택하면 해당 사진·동영상 원본과 파일 정보가 서버에 전송됩니다.", style = MaterialTheme.typography.bodyMedium)
                if (adsPrivacyOptionsRequired || onChangeAdvertisingAge != null) {
                    Text("광고 요청에 쓰이는 정보와 처리 기준은 개인정보처리방침을 참고해 주세요.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Text("원본 사진의 중복을 정확히 확인하기 위해 촬영 위치 정보에 접근합니다. 클라우드에 백업하면 원본에 포함된 촬영 위치도 함께 저장됩니다. 현재 위치를 수집하거나 GPS로 이동 경로를 추적하지 않습니다.", style = MaterialTheme.typography.bodySmall, color = Muted)
                ActionButton("개인정보처리방침", { uriHandler.openUri("https://hebi10.github.io/GalliPick/privacy.html") }, Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GalliMascot(Modifier.size(38.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("$appName · 기기 내 미디어 정리", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
    if (showSupport) SupportInquiryDialog(cloudConnection?.support, onDismiss = { showSupport = false })
    if (confirmClear) ClearAnalysisCacheDialog(
        onConfirm = {
            confirmClear = false
            cacheCleared = false
            vm.clearAnalysisCache { cacheCleared = true }
        },
        onDismiss = { confirmClear = false },
    )
    if (confirmEmptyMonth && state.monthSince > 0) AlertDialog(
        onDismissRequest = { confirmEmptyMonth = false },
        title = { Text("이번 달 모아보기를 비울까요?") },
        text = { Text("지금부터 남긴 사진만 모아 봐요. 기기 원본, 검토함, 휴지통과 보관함은 그대로예요.") },
        confirmButton = { TextButton(onClick = {
            confirmEmptyMonth = false
            vm.startMonth(true)
        }) { Text("모아보기 비우기") } },
        dismissButton = { TextButton(onClick = { confirmEmptyMonth = false }) { Text("취소") } },
    )
    if (confirmClearOcr) AlertDialog(
        onDismissRequest = { confirmClearOcr = false },
        title = { Text("사진 글자 색인 초기화") },
        text = { Text("기기 안에 저장된 OCR 글자 검색 기록만 삭제합니다. 원본 사진과 정리 기록·보호 설정은 유지됩니다.") },
        confirmButton = {
            ActionButton("색인 초기화", {
                vm.clearOcrIndex()
                confirmClearOcr = false
            }, filled = true)
        },
        dismissButton = { TextAction("취소", { confirmClearOcr = false }) },
    )
}

@Composable
internal fun ClearAnalysisCacheDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, shape = RoundedCornerShape(GalliUiMetrics.dialogCorner),
        containerColor = AppSurface, titleContentColor = Ink, textContentColor = Muted,
        title = { Text("분석 캐시를 비울까요?") },
        text = { Text("중복 분석 결과와 해시 캐시를 초기화합니다. 다음 검사에서 다시 분석하며 사진·동영상 원본과 보호 설정은 유지합니다.") },
        confirmButton = { ActionButton("비우기", onConfirm, filled = true) },
        dismissButton = { TextAction("취소", onDismiss) },
    )
}

@Composable
private fun SettingsShortcut(
    title: String, icon: ImageVector, summary: String, expanded: Boolean? = null, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .semantics {
                role = Role.Button
                heading()
                if (expanded != null) stateDescription = if (expanded) "펼침" else "접힘"
            }
            .plainClick(action = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GalliIcon(icon, null, Modifier.size(24.dp))
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth < 210.dp * LocalDensity.current.fontScale) {
                Column {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(summary, color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Text(summary, color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        GalliIcon(when (expanded) {
            null -> Icons.Outlined.ChevronRight
            true -> Icons.Outlined.ExpandLess
            false -> Icons.Outlined.ExpandMore
        }, null, Modifier.size(20.dp), tint = Muted)
    }
}

@Composable
private fun SettingsGroupTitle(title: String) {
    Text(title, Modifier.padding(top = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = Primary)
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val icon = when (title) {
        "화면 테마" -> Icons.Outlined.DarkMode
        "파일 보기" -> Icons.Outlined.GridView
        "휴지통" -> Icons.Outlined.RestoreFromTrash
        "분석 캐시" -> Icons.Outlined.CleaningServices
        "사진 글자 검색 데이터" -> Icons.Outlined.TextFields
        "고객 지원" -> Icons.Outlined.Email
        "시크릿 클라우드" -> Icons.Outlined.Lock
        "계정 관리" -> Icons.Outlined.ManageAccounts
        else -> Icons.Outlined.Shield
    }
    Column(
        Modifier.fillMaxWidth().galliCardSurface(AppSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(32.dp).background(Panel, RoundedCornerShape(GalliUiMetrics.buttonCorner)),
                contentAlignment = Alignment.Center) {
                GalliIcon(icon, null, Modifier.size(20.dp))
            }
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        }
        content()
    }
}
