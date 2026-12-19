package ru.streetlift.tracker.ui.history

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.streetlift.tracker.data.db.SetLogEntity
import ru.streetlift.tracker.domain.Fmt
import ru.streetlift.tracker.ui.common.parseSignedFloat
import ru.streetlift.tracker.timer.parseResult
import java.time.LocalDate

internal fun diaryWeek(first: LocalDate?, today: LocalDate): Int {
    val days = (today.toEpochDay() - (first ?: today).toEpochDay()).coerceAtLeast(0)
    return ((days / 7) % 5).toInt() + 1
}

@Composable
internal fun DiaryDialog(vm: HistoryViewModel, week: Int, close: () -> Unit, error: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var weight by rememberSaveable { mutableStateOf("0") }
    var result by rememberSaveable { mutableStateOf("") }
    var reserve by rememberSaveable { mutableStateOf("2") }
    var seconds by rememberSaveable { mutableStateOf(false) }
    var deload by rememberSaveable(week) { mutableStateOf(week == 5) }
    val kg = parseSignedFloat(weight)?.takeIf { it.isFinite() && it in -999f..999f }
    val reps = parseResult(result, seconds)?.takeIf { it in 0..999 }
    val rir = reserve.toIntOrNull()?.takeIf { it in 0..5 }
    AlertDialog(
        onDismissRequest = { if (!vm.saving) close() },
        title = { Text("Свободная тренировка") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Неделя $week из 5 · разгрузка", Modifier.weight(1f))
                    Switch(checked = deload, onCheckedChange = { deload = it })
                }
                Text("Запись не меняет программу. Каждая пятая неделя отмечена как разгрузочная.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text("Упражнение") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!seconds, { seconds = false }, { Text("Повторы") })
                    FilterChip(seconds, { seconds = true }, { Text("Секунды") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(weight, { weight = it }, Modifier.weight(1f), label = { Text("кг") }, singleLine = true)
                    OutlinedTextField(result, { result = it }, Modifier.weight(1f), label = { Text(if (seconds) "с" else "раз") }, singleLine = true)
                    OutlinedTextField(reserve, { reserve = it }, Modifier.weight(1f), label = { Text("RIR") }, singleLine = true)
                }
                OutlinedButton(
                    enabled = !vm.saving && name.isNotBlank() && kg != null && reps != null && rir != null,
                    onClick = {
                        vm.diary.add(SetLogEntity(
                            sessionId = 0L, exerciseId = null, exerciseName = name.trim(),
                            setIndex = vm.diary.count { it.exerciseName == name.trim() } + 1,
                            weightKg = kg!!, reps = reps!!, rir = rir!!, isSeconds = seconds,
                            isDeload = deload, loggedAt = System.currentTimeMillis(),
                        ))
                        result = ""
                    },
                ) { Text("Добавить подход") }
                vm.diary.forEach { log ->
                    Text("${log.exerciseName} · ${Fmt.weightValue(log.weightKg)} × ${log.reps}${if (log.isSeconds) " с" else ""} · RIR ${log.rir}")
                }
                if (vm.diary.isNotEmpty()) TextButton(
                    enabled = !vm.saving, onClick = { vm.diary.removeAt(vm.diary.lastIndex) },
                ) { Text("Убрать последний подход") }
            }
        },
        confirmButton = {
            TextButton(enabled = !vm.saving && vm.diary.isNotEmpty() && result.isBlank(),
                onClick = { vm.saveDiary(deload, close, error) }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(enabled = !vm.saving, onClick = close) { Text("Закрыть") } },
    )
}
