package ru.streetlift.tracker.ui.history

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ru.streetlift.tracker.data.db.SetLogEntity
import ru.streetlift.tracker.domain.Fmt
import java.time.*
import java.time.format.DateTimeFormatter

internal data class HistoryFilter(
    val kind: String = "Все",
    val from: LocalDate? = null,
    val until: LocalDate? = null,
    val day: String? = null,
    val exercise: String? = null,
    val stage: String? = null,
    val weight: Float? = null,
) : java.io.Serializable {
    fun matchesSet(log: SetLogEntity) =
        (exercise == null || exercise == log.exerciseName) &&
        (stage == null || stage == log.leverageStage.orEmpty()) &&
        (weight == null || weight == log.weightKg)

    fun accepts(row: HistoryRow, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val entry = row.item
        if (day != null && day != row.dayTitle) return false
        val date = Instant.ofEpochMilli(row.at).atZone(zone).toLocalDate()
        if (from != null && date < from || until != null && date > until) return false
        val typeMatches = when (kind) {
            "Тренировки" -> entry != null
            "Пропуски" -> row.skip != null
            "Пик" -> entry?.session?.peakPhase != null
            "Разгрузки" -> entry?.session?.isDeload == true ||
                entry?.byExercise?.any { it.second.any { log -> log.isDeload } } == true
            else -> true
        }
        return typeMatches && (exercise == null || entry?.byExercise?.any { it.second.any(::matchesSet) } == true)
    }

    fun clearExercise() = copy(exercise = null, weight = null, stage = null)
}

private val HistoryRow.dayTitle get() = item?.session?.dayName ?: skip?.dayName.orEmpty()
private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private fun stageLabel(s: String) = Fmt.stageText(s).ifBlank { "Без рычага" }
private fun weightLabel(w: Float) = if (w == 0f) "Свой вес" else Fmt.weight(w)

@Composable
internal fun HistoryFilters(all: List<HistoryRow>, f: HistoryFilter, count: Int, change: (HistoryFilter) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val summary = buildList {
        if (f.kind != "Все") add(f.kind)
        f.from?.let { add("с " + it.format(dateFormat)) }
        f.until?.let { add("по " + it.format(dateFormat)) }
        f.day?.let { add(it) }
        f.exercise?.let { add(it) }
        f.stage?.let { add(stageLabel(it)) }
        f.weight?.let { add(weightLabel(it)) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { open = !open }, modifier = Modifier.weight(1f)) {
                Text(if (open) "Скрыть фильтр" else "Фильтр" + if (summary.isEmpty()) "" else " (${summary.size})")
            }
            if (f != HistoryFilter()) TextButton(onClick = { change(HistoryFilter()) }) { Text("Сбросить") }
        }
        if (open) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Все", "Тренировки", "Разгрузки", "Пик", "Пропуски").forEach { kind ->
                    FilterChip(selected = f.kind == kind, onClick = {
                        change((if (kind == "Пропуски") f.clearExercise() else f).copy(kind = kind))
                    }, label = { Text(kind) })
                }
            }
            val days = remember(all) { all.map { it.dayTitle }.distinct().sorted() }
            val logs = remember(all, f.day) {
                all.filter { f.day == null || f.day == it.dayTitle }
                    .flatMap { it.item?.byExercise.orEmpty() }.flatMap { it.second }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DateControl("С", f.from, f.until, Modifier.weight(1f)) { d ->
                    change(f.copy(from = d, until = f.until?.let { if (d != null && d > it) d else it }))
                }
                DateControl("По", f.until, f.from, Modifier.weight(1f)) { d ->
                    change(f.copy(until = d, from = f.from?.let { if (d != null && d < it) d else it }))
                }
            }
            Choice("День", days, f.day, { it }) { d ->
                val keep = d == null || all.any { row -> row.dayTitle == d &&
                    row.item?.byExercise?.any { group -> group.second.any(f::matchesSet) } == true }
                change((if (keep) f else f.clearExercise()).copy(day = d))
            }
            if (f.kind != "Пропуски") {
                Choice("Упражнение", logs.map { it.exerciseName }.distinct().sorted(), f.exercise, { it }) {
                    if (it != f.exercise) change(f.clearExercise().copy(exercise = it))
                }
                if (f.exercise != null) {
                    val sets = logs.filter { it.exerciseName == f.exercise }
                    val stages = sets.map { it.leverageStage.orEmpty() }.distinct().sorted()
                    if (stages.any { it.isNotEmpty() } || f.stage != null) {
                        Choice("Рычаг", stages, f.stage, ::stageLabel) { stage ->
                            val next = f.copy(stage = stage)
                            change(if (sets.any(next::matchesSet)) next else next.copy(weight = null))
                        }
                    }
                    val weights = sets.filter { f.stage == null || it.leverageStage.orEmpty() == f.stage }
                        .map { it.weightKg }.distinct().sorted()
                    Choice("Вес", weights, f.weight, ::weightLabel) { change(f.copy(weight = it)) }
                }
            }
            Button(onClick = { open = false }, modifier = Modifier.fillMaxWidth()) { Text("Показать записи ($count)") }
        } else if (summary.isNotEmpty()) {
            Text(summary.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        }
        if (!open && f != HistoryFilter()) Text("Найдено записей: $count", style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun <T : Any> Choice(title: String, options: List<T>, selected: T?, label: (T) -> String, select: (T?) -> Unit) {
    var show by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$title · " + (selected?.let(label) ?: "Все"), Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            DropdownMenuItem(text = { Text("Все") }, onClick = { show = false; select(null) })
            options.forEach { value ->
                DropdownMenuItem(text = { Text(label(value)) }, onClick = { show = false; select(value) })
            }
        }
    }
}

@Composable
private fun DateControl(title: String, value: LocalDate?, other: LocalDate?, modifier: Modifier, select: (LocalDate?) -> Unit) {
    val ctx = LocalContext.current
    Column(modifier) {
        OutlinedButton(onClick = {
            val initial = value ?: other ?: LocalDate.now()
            android.app.DatePickerDialog(ctx, { _, y, m, d -> select(LocalDate.of(y, m + 1, d)) },
                initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
                setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "Очистить") { _, _ -> select(null) }
                show()
            }
        }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
            Text("$title " + (value?.format(dateFormat) ?: "…"))
        }
    }
}
