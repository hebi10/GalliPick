package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.AdvertisingAge
import com.hebi.gallipick.domain.classifyAdvertisingAge
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun AdvertisingAgeDialog(
    onAnswer: (AdvertisingAge) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("연령 확인") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("생년월일로 연령대를 확인합니다. 기기에는 연령대만 저장됩니다.")
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it.filter { digit -> digit in '0'..'9' }.take(8)
                        invalid = false
                    },
                    label = { Text("생년월일 8자리") },
                    supportingText = {
                        Text(if (invalid) "올바른 생년월일을 입력해 주세요." else "연도 4자리, 월 2자리, 일 2자리")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = invalid,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.length == 8,
                onClick = {
                    val age = classifyAdvertisingAge(input, LocalDate.now(ZoneId.of("Asia/Seoul")))
                    if (age == null) invalid = true else onAnswer(age)
                },
            ) { Text("확인") }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(AdvertisingAge.UNKNOWN) }) { Text("건너뛰기") }
        },
    )
}
