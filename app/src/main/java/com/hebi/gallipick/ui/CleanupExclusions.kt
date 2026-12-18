package com.hebi.gallipick.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.MediaItem
import java.util.Locale

internal enum class ExclusionKind(val label: String) {
    PERIOD("기간"), FOLDER("폴더"), NAME("파일명"), EXTENSION("확장자"),
}

@ConsistentCopyVisibility
internal data class ExclusionRule private constructor(
    val kind: ExclusionKind,
    val value: String,
    val range: LongRange? = null,
) {
    fun matches(item: MediaItem): Boolean = when (kind) {
        ExclusionKind.PERIOD -> item.capturedAt > 0 && item.capturedAt in requireNotNull(range)
        ExclusionKind.FOLDER -> item.relativePath.trim('/').let {
            it.equals(value, ignoreCase = true) || it.startsWith("$value/", ignoreCase = true)
        }
        ExclusionKind.NAME -> item.displayName.contains(value, ignoreCase = true)
        ExclusionKind.EXTENSION -> item.displayName.substringAfterLast('.', "").equals(value, ignoreCase = true)
    }

    val description: String get() = when (kind) {
        ExclusionKind.PERIOD -> requireNotNull(range).let { "${dateText(it.first)} ~ ${dateText(it.last)}" }
        ExclusionKind.FOLDER -> "$value/ 및 하위 폴더"
        ExclusionKind.NAME -> "‘$value’ 포함"
        ExclusionKind.EXTENSION -> ".$value"
    }

    companion object {
        fun period(start: Long, end: Long): ExclusionRule {
            require(start <= end) { "종료일은 시작일 이후로 선택해 주세요." }
            return ExclusionRule(ExclusionKind.PERIOD, "$start:$end", start..end)
        }

        fun folder(input: String): ExclusionRule {
            val path = input.trim('/')
            require(path.isNotBlank()) { "폴더를 선택해 주세요." }
            return ExclusionRule(ExclusionKind.FOLDER, path)
        }

        fun name(input: String): ExclusionRule {
            val name = input.trim()
            require(name.isNotEmpty() && '/' !in name) { "파일명에 포함된 글자를 입력해 주세요." }
            return ExclusionRule(ExclusionKind.NAME, name)
        }

        fun extension(input: String): ExclusionRule {
            val suffix = input.trim().removePrefix(".").lowercase(Locale.ROOT)
            require(suffix.isNotEmpty() && suffix.all { it.isLetterOrDigit() }) {
                "확장자 하나를 입력해 주세요. 예를 들어 jpg 또는 mp4를 입력할 수 있습니다."
            }
            return ExclusionRule(ExclusionKind.EXTENSION, suffix)
        }

        fun decode(record: String): ExclusionRule {
            require(':' in record)
            val value = record.substringAfter(':')
            return when (ExclusionKind.valueOf(record.substringBefore(':'))) {
                ExclusionKind.PERIOD -> {
                    require(':' in value)
                    period(value.substringBefore(':').toLong(), value.substringAfter(':').toLong())
                }
                ExclusionKind.FOLDER -> folder(value)
                ExclusionKind.NAME -> name(value)
                ExclusionKind.EXTENSION -> extension(value)
            }
        }
    }
}

internal data class CleanupExclusions(
    val rules: Set<ExclusionRule> = emptySet(),
    val readError: Boolean = false,
) {
    fun excludes(item: MediaItem): Boolean = readError || rules.any { it.matches(item) }

    fun encoded(): Set<String> = rules.mapTo(linkedSetOf()) { "${it.kind.name}:${it.value}" }

    companion object {
        fun decode(records: Set<String>): CleanupExclusions = try {
            CleanupExclusions(records.sorted().mapTo(linkedSetOf()) { ExclusionRule.decode(it) })
        } catch (_: IllegalArgumentException) {
            // Never silently discard a rule and expose protected media to cleanup.
            CleanupExclusions(readError = true)
        }
    }
}

private fun exclusionStore(context: Context) =
    context.getSharedPreferences("cleanup_exclusions", Context.MODE_PRIVATE)

internal fun loadExclusions(context: Context): CleanupExclusions = try {
    CleanupExclusions.decode(exclusionStore(context).getStringSet("rules", emptySet()).orEmpty())
} catch (_: RuntimeException) {
    CleanupExclusions(readError = true)
}

@Composable
internal fun CleanupExclusionScreen(
    state: AppUiState,
    onBack: () -> Unit,
    onChanged: (CleanupExclusions) -> Unit,
) {
    val context = LocalContext.current
    var exclusions by remember(context) { mutableStateOf(loadExclusions(context)) }
    var kind by rememberSaveable { mutableStateOf(ExclusionKind.PERIOD) }
    var input by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var calendar by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<ExclusionRule?>(null) }

    fun update(next: CleanupExclusions) {
        exclusionStore(context).edit().putStringSet("rules", next.encoded()).apply()
        exclusions = next
        error = null
        onChanged(next)
    }

    val dateField = calendar
    if (dateField != null) {
        BackHandler { calendar = null }
        FilterCalendarPanel(dateField, if (dateField == "시작일") from else to, { calendar = null }) {
            if (dateField == "시작일") from = it else to = it
            calendar = null
            error = null
        }
        return
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            ToolHeader("정리 제외 규칙", onBack)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) content@{
                if (exclusions.readError) {
                    Text("제외 규칙을 읽을 수 없어 정리를 보류했습니다. 앱을 다시 열어 주세요.",
                        color = MaterialTheme.colorScheme.error)
                    return@content
                }
                Text("규칙 하나라도 일치하는 파일은 정리에서 제외합니다. 기존 보호 설정은 유지됩니다.",
                    style = MaterialTheme.typography.bodyMedium)
                GalliCard(Modifier.fillMaxWidth()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExclusionKind.entries.forEach { option ->
                            FilterChoice(option.label, kind == option) {
                                if (kind != option) input = ""
                                kind = option
                                error = null
                            }
                        }
                    }
                    when (kind) {
                        ExclusionKind.PERIOD -> {
                            Text("촬영일 기준으로 시작일과 종료일을 포함합니다. 촬영일이 없으면 기기에 추가된 날짜를 사용합니다.",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                            FilterFieldPair(
                                first = { ActionButton("시작일 ${from.ifBlank { "선택" }}", { calendar = "시작일" }, it) },
                                second = { ActionButton("종료일 ${to.ifBlank { "선택" }}", { calendar = "종료일" }, it) },
                            )
                        }
                        ExclusionKind.FOLDER -> {
                            val paths = remember(state.items) {
                                buildSet {
                                    for (item in state.items) {
                                        var path = item.relativePath.trim('/')
                                        while (path.isNotBlank() && add(path)) {
                                            path = path.substringBeforeLast('/', "")
                                        }
                                    }
                                }.sorted()
                            }
                            Text("모든 저장장치에서 같은 경로의 폴더와 그 하위 폴더에 적용합니다.",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                            if (paths.isEmpty()) {
                                Text("현재 접근 가능한 폴더가 없습니다.")
                            } else {
                                FilterDropdown("폴더 경로", input.ifBlank { "폴더 선택" }, paths.map { it to it }) {
                                    input = it
                                    error = null
                                }
                            }
                        }
                        ExclusionKind.NAME, ExclusionKind.EXTENSION -> {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it; error = null },
                                label = { Text(if (kind == ExclusionKind.NAME) "파일명에 포함된 글자" else "확장자 한 개") },
                                placeholder = { Text(if (kind == ExclusionKind.NAME) "예시  가족여행" else "예시  jpg") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("영문 대소문자를 구분하지 않습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    ActionButton("규칙 추가", {
                        val rule = try {
                            when (kind) {
                                ExclusionKind.PERIOD -> ExclusionRule.period(
                                    requireNotNull(parseDateBound(from, false)) { "시작일을 선택해 주세요." },
                                    requireNotNull(parseDateBound(to, true)) { "종료일을 선택해 주세요." },
                                )
                                ExclusionKind.FOLDER -> ExclusionRule.folder(input)
                                ExclusionKind.NAME -> ExclusionRule.name(input)
                                ExclusionKind.EXTENSION -> ExclusionRule.extension(input)
                            }
                        } catch (invalid: IllegalArgumentException) {
                            error = invalid.message
                            return@ActionButton
                        }
                        if (exclusions.rules.any { it.kind == rule.kind && it.value.equals(rule.value, ignoreCase = true) }) {
                            error = "이미 등록한 규칙입니다."
                        } else {
                            update(exclusions.copy(rules = exclusions.rules + rule))
                            input = ""
                            from = ""
                            to = ""
                        }
                    }, Modifier.fillMaxWidth(), filled = true)
                }
                Text("적용 중인 규칙 ${exclusions.rules.size}개", style = MaterialTheme.typography.titleMedium)
                exclusions.rules.forEach { rule ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(rule.kind.label, style = MaterialTheme.typography.labelMedium, color = Muted)
                            Text(rule.description, style = MaterialTheme.typography.bodyMedium)
                        }
                        TextAction("해제", { removing = rule })
                    }
                }
            }
        }
    }

    removing?.let { rule ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("제외 규칙 해제") },
            text = { Text("${rule.description}\n다른 보호 조건이 없는 파일은 다시 정리 대상이 됩니다.") },
            confirmButton = {
                TextAction("해제 확인", {
                    update(exclusions.copy(rules = exclusions.rules - rule))
                    removing = null
                })
            },
            dismissButton = { TextAction("취소", { removing = null }) },
        )
    }
}
