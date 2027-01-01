package ru.streetlift.tracker.ui.editor

import ru.streetlift.tracker.data.db.forDay
import ru.streetlift.tracker.data.db.upcoming
import ru.streetlift.tracker.data.db.DAY3_STRENGTH
import ru.streetlift.tracker.data.db.DAY3_REPS
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.streetlift.tracker.data.db.DayEntity
import ru.streetlift.tracker.data.db.ExerciseEntity
import ru.streetlift.tracker.data.db.SettingsEntity
import ru.streetlift.tracker.data.db.StageEntity
import ru.streetlift.tracker.data.repo.WorkoutRepository
import ru.streetlift.tracker.domain.ExerciseMode
import ru.streetlift.tracker.domain.Fmt
import ru.streetlift.tracker.domain.Peaking
import ru.streetlift.tracker.domain.PeakPhase
import ru.streetlift.tracker.domain.rirSummary
import ru.streetlift.tracker.workout.WorkoutPlanner
import ru.streetlift.tracker.workout.StepRow
import ru.streetlift.tracker.ui.common.ConfirmDialog
import ru.streetlift.tracker.ui.common.StagePicker
import ru.streetlift.tracker.ui.common.Stepper
import ru.streetlift.tracker.ui.common.Tag
import ru.streetlift.tracker.ui.common.parseSignedFloat

data class EditorUi(
    val settings: SettingsEntity = SettingsEntity(),
    val days: List<DayEntity> = emptyList(),
    val exercises: Map<Long, List<ExerciseEntity>> = emptyMap(),
    val stages: List<StageEntity> = emptyList(),
    /** Последнее сделанное из пары пистолетики / прыжки. */
    val lastAlt: ru.streetlift.tracker.data.db.LastAlt? = null,
    /** Предыдущий цикл: план, с каким выходил на каждый день; null — предыдущего цикла нет. */
    val past: PastBlock? = null,
    /** Текущий цикл: уже прошедшие дни (сделан / пропущен) — план из снимка, как в предыдущем. */
    val currentPast: Map<Long, List<PastEntry>> = emptyMap(),
    /** Данные пришли из базы (до этого — пустое состояние по умолчанию). */
    val loaded: Boolean = false,
    val nextId: Long? = null,
    val nextThird: String = DAY3_STRENGTH,
    val active: ru.streetlift.tracker.data.db.SessionEntity? = null,
)

/** Один выход на день прошлого цикла: тренировка или пропуск, план из снимка. */
data class PastEntry(
    /** Дата; null — записи нет, план восстановлен. */
    val title: String? = null,
    val at: Long?,
    val skipped: Boolean,
    /** Записи нет: «по следующему выполнению» (true) или по действующему плану (false); null — запись есть. */
    val restoredFromNext: Boolean?,
    /** Упражнения дня по плану; null — снимок не сохранился. */
    val exercises: List<ExerciseEntity>?,
    val deloadEvery: Int,
    val isDeload: Boolean,
    val slot: Int,
    val priority: ru.streetlift.tracker.domain.Priority,
)

data class PastBlock(
    val cycleInMeso: Int?,
    val priority: ru.streetlift.tracker.domain.Priority?,
    val days: List<Pair<DayEntity, List<PastEntry>>>,
)

class EditorViewModel(private val repo: WorkoutRepository) : ViewModel() {
    /** Есть ли подходы на текущей стадии упражнения — от этого зависит текст про архив. */
    @Composable
    fun hasStageHistory(e: ExerciseEntity): Boolean {
        val v by androidx.compose.runtime.produceState(true, e.id, e.leverageStage) {
            value = e.leverageStage?.let { repo.countSetsAtStage(e.name, it) > 0 } ?: false
        }
        return v
    }

    private val program = combine(repo.settings, repo.days, repo.exercises, repo.stages, repo.lastAlt) { s, d, e, st, la ->
        EditorUi(s, d, e.groupBy { it.dayId }.mapValues { (_, v) -> v.sortedBy { it.position } }, st, la)
    }

    val state: StateFlow<EditorUi> = combine(program, repo.finishedSessions, repo.skips, repo.activeSession) { ui, sessions, skips, active ->
        val ev = ru.streetlift.tracker.domain.PastCycle.events(sessions, skips, ui.days.map { it.id }.toSet())
        val r = ru.streetlift.tracker.domain.PastCycle.rounds(ev, ui.settings.completedRounds + 1)
        val index = ru.streetlift.tracker.data.repo.plannedDayIndex(ui.settings, ui.days, ui.exercises.values.flatten(),
            sessions, java.time.LocalDate.now().toEpochDay())
        ui.copy(nextThird = ui.days.firstOrNull { it.name == DAY3_REPS }?.upcoming(sessions)?.name ?: DAY3_STRENGTH, active = active, nextId = ui.days.getOrNull(index)?.id, past = if (r.previous.isEmpty()) null else pastBlock(ui, r), currentPast = currentPast(ui, r), loaded = true)
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EditorUi())

    private fun decode(plan: String?) =
        plan?.let { runCatching { ru.streetlift.tracker.data.backup.BackupJson.decodeRollback(it) }.getOrNull() }

    private fun prio(p: String?) = p?.let { runCatching { ru.streetlift.tracker.domain.Priority.valueOf(it) }.getOrNull() }

    private fun entry(ui: EditorUi, e: ru.streetlift.tracker.domain.PastCycle.Event): PastEntry {
        val snap = decode(e.plan)
        val title = e.session?.dayName ?: e.skip?.dayName.orEmpty()
        return PastEntry(
            title = title, at = e.at, skipped = e.skip != null, restoredFromNext = null,
            exercises = snap?.exercises?.map { it.forDay(title) }?.sortedBy { it.position },
            deloadEvery = snap?.settings?.deloadEvery ?: ui.settings.deloadEvery,
            isDeload = e.isDeload, slot = e.altSlot, priority = prio(e.priority) ?: ui.settings.priority,
        )
    }

    /**
     * Прошедшие дни текущего цикла. Есть запись — план из снимка. Записи нет, но день по очереди уже позади
     * (пропуск до записи пропусков) — «пропущен» с действующим планом (он с тех пор не менялся).
     */
    private fun currentPast(ui: EditorUi, r: ru.streetlift.tracker.domain.PastCycle.Rounds): Map<Long, List<PastEntry>> {
        val s = ui.settings
        val round = s.completedRounds + 1
        val last = ui.lastAlt
        val slotNow = if (last != null && last.roundNumber == round) last.slot else ru.streetlift.tracker.data.db.nextAltSlot(last)
        return ui.days.mapNotNull { day ->
            val evs = r.current.filter { it.dayId == day.id }
            when {
                evs.isNotEmpty() -> day.id to evs.map { entry(ui, it) }
                day.position < s.currentDayIndex -> day.id to listOf(
                    PastEntry(
                        at = null, skipped = true, restoredFromNext = false,
                        exercises = ui.exercises[day.id].orEmpty(),
                        deloadEvery = s.deloadEvery, isDeload = s.forcedDeload, slot = slotNow, priority = s.priority,
                    ),
                )
                else -> null
            }
        }.toMap()
    }

    private fun pastBlock(ui: EditorUi, r: ru.streetlift.tracker.domain.PastCycle.Rounds): PastBlock {
        val s = ui.settings
        val first = r.previous.first()
        val days = ui.days.map { day ->
            val evs = r.previous.filter { it.dayId == day.id }
            val entries = if (evs.isNotEmpty()) {
                evs.map { entry(ui, it) }
            } else {
                // Записи нет (пропуск до этой версии или день перескочен) — план не менялся до следующего выполнения дня
                val next = decode(ru.streetlift.tracker.domain.PastCycle.nextPlanFor(day.id, r.current))
                listOf(
                    PastEntry(
                        at = null, skipped = true, restoredFromNext = next != null,
                        exercises = (next?.exercises ?: ui.exercises[day.id].orEmpty()).sortedBy { it.position },
                        deloadEvery = s.deloadEvery, isDeload = first.isDeload,
                        slot = r.current.firstOrNull { it.dayId == day.id }?.altSlot
                            ?: ru.streetlift.tracker.data.db.nextAltSlot(ui.lastAlt),
                        priority = prio(first.priority) ?: s.priority,
                    ),
                )
            }
            day to entries
        }
        return PastBlock(first.cycleInMeso, prio(first.priority), days)
    }

    fun setPaused(e: ExerciseEntity, pause: Boolean) = viewModelScope.launch { repo.setPaused(e.id, pause) }
    fun saveExercise(e: ExerciseEntity) = viewModelScope.launch { repo.saveExercise(e) }
    fun setAlternating(day: DayEntity, on: Boolean) = viewModelScope.launch { repo.updateDay(day.copy(alternating = on)) }
    fun setDeload(want: Boolean) = viewModelScope.launch { repo.setDeload(want) }
    fun setBands(b: List<ru.streetlift.tracker.domain.Band>) = viewModelScope.launch { repo.setBands(b) }
    fun setReminders(s: SettingsEntity) =
        viewModelScope.launch { repo.setReminders(s.remindEve, s.remindEveMin, s.remindDay, s.remindDayMin, s.remindLate, s.remindLateMin) }
    fun setAutoStart(b: Boolean) = viewModelScope.launch { repo.setAutoStartTimer(b) }
    fun resetProgram() = viewModelScope.launch { repo.resetProgram() }
    fun reopenSetup() = viewModelScope.launch { repo.reopenSetup() }
}

/**
 * Вкладка «Цикл»: программа фиксирована (дни, упражнения, порядок, диапазоны).
 * Меняется только калибровка упражнения: текущий вес, стадия рычага, повторная калибровка.
 */
@Composable
fun EditorScreen(repo: WorkoutRepository, away: Boolean = false) {
    val vm: EditorViewModel = viewModel(factory = viewModelFactory { initializer { EditorViewModel(repo) } })
    val ui by vm.state.collectAsStateWithLifecycle()
    val s = ui.settings

    var confirmReset by remember { mutableStateOf(false) }
    var pauseMenu by remember { mutableStateOf(false) }
    var resume by remember { mutableStateOf<ExerciseEntity?>(null) }
    var editExercise by remember { mutableStateOf<ExerciseEntity?>(null) }
    var editBands by remember { mutableStateOf(false) }

    // Предыдущий цикл — выше текущего; вкладка всегда открывается на текущем.
    // Перематываем, пока вкладка не на экране (и один раз при загрузке), чтобы список не дёргался на глазах.
    val past = ui.past
    val currentHead = 1 + if (past != null) 1 + past.days.size else 0
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var placedOnce by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(away, currentHead, ui.loaded) {
        if (ui.loaded && (away || !placedOnce)) {
            listState.scrollToItem(currentHead)
            placedOnce = true
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Цикл", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        // Два цикла подряд: текущий и следующий. В Дне 1 — то, что там реально будет
        // (пистолетики / прыжки по очереди по факту); порядок — по приоритету мезоцикла,
        // на подводке первыми идут упражнения пика.
        val round1 = s.completedRounds + 1
        val mesoEnds = s.cycleInMeso >= s.deloadEvery || s.forcedDeload
        val nextMeso = if (mesoEnds) s.mesoIndex + 1 else s.mesoIndex
        val nextCycle = if (mesoEnds) 1 else s.cycleInMeso + 1
        // День 1 этого цикла уже сделан — в первом блоке то, что делали; иначе — что будет
        val last = ui.lastAlt
        val slot0 = if (last != null && last.roundNumber == round1) last.slot else ru.streetlift.tracker.data.db.nextAltSlot(last)
        val workoutDay = maxOf(java.time.LocalDate.now().toEpochDay(), s.nextWorkoutEpochDay ?: 0L)
        val peakOn = ru.streetlift.tracker.domain.Peaking.phaseOn(s.peakEpochDay, workoutDay, s.peakSpanDays) !=
            ru.streetlift.tracker.domain.PeakPhase.NONE
        val peakIds = if (peakOn) s.peakIds else emptySet()
        if (past != null) {
            item(key = "head_prev") {
                Column {
                    Text("Предыдущий цикл", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    val cyc = past.cycleInMeso
                    if (cyc != null) {
                        Text(
                            past.priority?.let { ru.streetlift.tracker.domain.Priority.cycleLabel(it, cyc, s.deloadEvery) }
                                ?: "Цикл $cyc из ${s.deloadEvery}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(past.days, key = { "dprev_${it.first.id}" }) { (day, entries) ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("День ${day.position + 1} из 4", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(entries.firstOrNull()?.title ?: day.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        entries.forEach { en -> PastEntryView(day, en) }
                    }
                }
            }
        }

        listOf(0, 1).forEach { block ->
            val slot = if (block == 0) slot0 else 1 - slot0
            val priority = ru.streetlift.tracker.domain.Priority.forMeso(if (block == 0) s.mesoIndex else nextMeso)
            val cycleNo = if (block == 0) s.cycleInMeso else nextCycle
            item(key = "head_$block") {
                Column(Modifier.padding(top = if (block == 0) 0.dp else 8.dp)) {
                    Text(
                        if (block == 0) "Текущий цикл" else "Следующий цикл",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        ru.streetlift.tracker.domain.Priority.cycleLabel(priority, cycleNo, s.deloadEvery) +
                            if (peakOn) " · подводка: упражнения пика — первыми" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (block == 0) item(key = "pause") {
                val paused = ui.exercises.values.flatten().filter { it.mode.paused }.distinctBy { it.name }
                Column {
                    TextButton(onClick = { pauseMenu = true }) {
                        Text("Пауза упражнений" + if (paused.isEmpty()) "" else " · ${paused.size}")
                    }
                    if (paused.isNotEmpty()) Text("На паузе · " + paused.joinToString { it.name },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(ui.days, key = { "d${block}_${it.id}" }) { day ->
                val passed = if (day.id != (ui.active?.dayId ?: ui.nextId)) ui.currentPast[day.id] else null
                val running = ui.active?.takeIf { it.dayId == day.id }
                val title = when {
                    day.name != DAY3_REPS -> day.name
                    block == 0 -> running?.dayName ?: passed?.lastOrNull()?.title ?: if (peakOn) DAY3_REPS else ui.nextThird
                    passed != null || peakOn -> ui.nextThird
                    (running?.dayName ?: ui.nextThird) == DAY3_STRENGTH -> DAY3_REPS
                    else -> DAY3_STRENGTH
                }
                val dayExercises = ui.exercises[day.id].orEmpty().map { it.forDay(title) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("День ${day.position + 1} из 4", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            }
                            if (block == 0 && day.id == (ui.active?.dayId ?: ui.nextId)) {
                                Tag(if (ui.active != null) "Текущая" else "Следующая", MaterialTheme.colorScheme.primary)
                            }
                        }
                        // Суперсет — только в текущем цикле, чтобы не дублировать
                        if (block == 0 && dayExercises.size > 1) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Суперсет", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        if (day.alternating) "сейчас: А1 → Б1 → А2 → Б2…" else "сейчас: все подходы А, потом все подходы Б",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(checked = day.alternating, onCheckedChange = { vm.setAlternating(day, it) })
                            }
                        }
                        // Уже прошедший день этого цикла — как в предыдущем: дата и план, с каким выходил
                        if (block == 0 && passed != null) {
                            passed.forEach { en -> PastEntryView(day, en) }
                        } else {
                            HorizontalDivider()
                            val active = ui.active?.takeIf { block == 0 && it.dayId == day.id }
                            val phase = when {
                                active != null -> active.peakPhase?.let { PeakPhase.valueOf(it) } ?: PeakPhase.NONE
                                block == 0 -> Peaking.phaseOn(s.peakEpochDay, workoutDay, s.peakSpanDays)
                                else -> PeakPhase.NONE
                            }
                            val available = ru.streetlift.tracker.data.db.availableSlot(dayExercises, slot)
                            val ordered = ru.streetlift.tracker.domain.ProgramOrder.order(
                                day.position, dayExercises.filter { it.activeInSlot(active?.effectiveAltSlot ?: available) }, priority,
                            ) { phase != PeakPhase.NONE && it.id in peakIds }
                            val preview = remember(ordered, day, active, s, phase, block) {
                                cyclePreview(day, ordered, s, phase, active, block == 0)
                            }
                            ordered.forEach { e ->
                                // Во втором цикле упражнение, которое было и в первом, показываем «на цикл вперёд»
                                val ahead = block == 1 && e.activeInSlot(ru.streetlift.tracker.data.db.availableSlot(dayExercises, slot0))
                                ExerciseRow(e, s, ahead, preview[e.id]) { editExercise = e }
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ReminderSettings(s) { vm.setReminders(it) }
                    HorizontalDivider()
                    Row(
                        Modifier.fillMaxWidth().clickable { editBands = true },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Резины", style = MaterialTheme.typography.titleMedium)
                            Text(
                                s.bandList.joinToString(" · ") { "${it.name} ${Fmt.step(it.kg)} кг" + if (it.hidden) " (скрыта)" else "" }.ifEmpty { "нет" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Filled.Edit, contentDescription = "Изменить")
                    }
                    HorizontalDivider()
                    val globalDeload = s.forcedDeload
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Разгрузка на этот цикл", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "все упражнения: вес 100%, подходы −50% (мин. 2), RIR от 3 до 0",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = globalDeload, onCheckedChange = { vm.setDeload(it) })
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Автостарт таймера", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "после записи подхода с рекомендуемым временем",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = s.autoStartTimer, onCheckedChange = { vm.setAutoStart(it) })
                    }
                    TextButton(onClick = { vm.reopenSetup() }) { Text("Настройка стартовых параметров…") }
                    TextButton(onClick = { confirmReset = true }) { Text("Сбросить программу к шаблону") }
                }
            }
        }
    }

    if (pauseMenu) {
        val selected = resume
        if (selected == null) {
            AlertDialog(
                onDismissRequest = { pauseMenu = false },
                title = { Text("Пауза упражнений") },
                text = {
                    Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                        Text(if (ui.active != null) "Изменить паузы можно после завершения тренировки."
                            else "Включите паузу, чтобы убрать упражнение из тренировок. История и рабочий план сохранятся.",
                            style = MaterialTheme.typography.bodySmall)
                        ui.days.forEach { day ->
                            Text(day.name, modifier = Modifier.padding(top = 14.dp),
                                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            ui.exercises[day.id].orEmpty().forEach { e ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(e.name, style = MaterialTheme.typography.bodyMedium)
                                        if (e.shareKey != null) Text("Для всех дней", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = e.mode.paused, enabled = ui.active == null,
                                        onCheckedChange = { pause ->
                                            if (pause) vm.setPaused(e, true) else resume = e
                                        })
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { pauseMenu = false }) { Text("Готово") } },
            )
        } else {
            val plan by androidx.compose.runtime.produceState<WorkoutRepository.ReturnPlan?>(null, selected) {
                value = repo.returnPlan(selected)
            }
            AlertDialog(
                onDismissRequest = { resume = null },
                title = { Text("Вернуть упражнение?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selected.name, fontWeight = FontWeight.SemiBold)
                        plan?.let { result ->
                            val next = result.exercise
                            Text(result.days?.let { "С последнего выполнения прошло $it " +
                                ru.streetlift.tracker.ui.home.plural(it.toInt(), "день", "дня", "дней") }
                                ?: "В истории пока нет выполненных подходов.")
                            Text(when {
                                next.mode == ExerciseMode.CALIBRATION -> "На следующей тренировке — калибровка для подбора нагрузки."
                                selected.weightKg != next.weightKg -> "Вес на шаг ниже · ${Fmt.weight(selected.weightKg)} → ${Fmt.weight(next.weightKg)}"
                                else -> "Сохраняем прежний план · ${Fmt.weight(next.weightKg)}"
                            }, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = plan != null && ui.active == null, onClick = {
                        vm.setPaused(selected, false)
                        resume = null
                    }) { Text("Вернуть") }
                },
                dismissButton = { TextButton(onClick = { resume = null }) { Text("Отмена") } },
            )
        }
    }
    if (confirmReset) {
        ConfirmDialog(
            title = "Сбросить программу?",
            text = "Веса и прогресс плана обнулятся, откроется настройка стартовых параметров. История тренировок останется.",
            confirm = "Сбросить",
            onDismiss = { confirmReset = false },
            onConfirm = {
                confirmReset = false
                vm.resetProgram()
            },
        )
    }
    if (editBands) {
        BandsDialog(
            initial = s.bandList,
            onDismiss = { editBands = false },
            onSave = { vm.setBands(it); editBands = false },
        )
    }
    editExercise?.let { e ->
        CalibrationDialog(
            exercise = e,
            stages = ui.stages.filter { it.groupKey == e.stageGroup },
            deloadEvery = s.deloadEvery,
            hasStageHistory = vm.hasStageHistory(e),
            onDismiss = { editExercise = null },
            onSave = {
                vm.saveExercise(it)
                editExercise = null
            },
        )
    }
}

/** Калибровка упражнения: вес, стадия рычага, повторная калибровка. */
@Composable
private fun CalibrationDialog(
    exercise: ExerciseEntity,
    stages: List<StageEntity>,
    deloadEvery: Int,
    /** Есть подходы на текущей стадии (иначе про архив не пишем). */
    hasStageHistory: Boolean,
    onDismiss: () -> Unit,
    onSave: (ExerciseEntity) -> Unit,
) {
    var stage by remember { mutableStateOf(exercise.leverageStage) }
    var calibrate by remember { mutableStateOf(exercise.mode == ExerciseMode.CALIBRATION) }
    var deload by remember { mutableStateOf(exercise.emergencyDeloadNext) }
    var skipPlanned by remember { mutableStateOf(exercise.skipPlannedDeload == true) }
    var weight by remember { mutableStateOf(exercise.loadScale.snap(exercise.weightKg)) }
    var height by remember { mutableStateOf(exercise.heightCm ?: 60) }
    var error by remember { mutableStateOf<String?>(null) }
    val stageChanged = stage != exercise.leverageStage

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(exercise.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (exercise.isJump) {
                        ru.streetlift.tracker.ui.common.Stepper(
                            label = "Высота, см",
                            value = "$height",
                            onMinus = { height = (height - ru.streetlift.tracker.domain.Jumps.STEP_CM).coerceAtLeast(ru.streetlift.tracker.domain.Jumps.MIN_CM) },
                            onPlus = { height += ru.streetlift.tracker.domain.Jumps.STEP_CM },
                        )
                    } else {
                        ru.streetlift.tracker.ui.common.WeightStepper(weight, exercise.loadScale, { weight = it })
                    }
                }
                if (exercise.stageGroup != null) {
                    StagePicker(
                        stages = stages,
                        selected = stage,
                        onSelect = { if (it != null) stage = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (stageChanged) {
                        Text(
                            when {
                                // Уже на калибровке — она просто пройдёт на новой стадии
                                exercise.mode == ExerciseMode.CALIBRATION || calibrate -> "Калибровка пройдёт на новой стадии."
                                !hasStageHistory -> "Упражнение на 1 цикл перейдёт в калибровку."
                                else -> "История «${Fmt.stageText(exercise.leverageStage.orEmpty())}» уйдёт в архив, упражнение на 1 цикл перейдёт в калибровку."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Калибровка на следующей тренировке", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = calibrate || stageChanged, onCheckedChange = { calibrate = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Разгрузка на следующей тренировке", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (exercise.isJump) "3 × 3 без веса, высота на 15 см ниже"
                            else "Вес на шаг ниже, подходы −50%, RIR от 3 до 0",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = deload, onCheckedChange = { deload = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Пропустить плановую разгрузку", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Этот разгрузочный цикл — без разгрузки. Следующая — через $deloadEvery " +
                                ru.streetlift.tracker.ui.home.plural(deloadEvery, "цикл", "цикла", "циклов") + ", как обычно",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = skipPlanned, onCheckedChange = { skipPlanned = it })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val w = weight
                run {
                    onSave(
                        exercise.copy(
                            weightKg = if (exercise.isJump) exercise.weightKg else w,
                            heightCm = if (exercise.isJump) height else exercise.heightCm,
                            leverageStage = stage,
                            mode = when {
                                calibrate || stageChanged -> ExerciseMode.CALIBRATION
                                exercise.mode == ExerciseMode.RETURNED -> ExerciseMode.RETURNED
                                else -> ExerciseMode.ACTIVE
                            },
                            emergencyDeloadNext = deload,
                            skipPlannedDeload = skipPlanned.takeIf { it },
                        ),
                    )
                }
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** «Разгрузка через k циклов» для упражнения; null — разгрузка выключена или идёт сейчас. */
internal fun deloadInText(e: ExerciseEntity, every: Int): String? {
    if (every <= 0) return null
    val k = e.cyclesToDeload(every)
    if (k <= 0) return null
    val w = when {
        k % 100 in 11..14 -> "циклов"
        k % 10 == 1 -> "цикл"
        k % 10 in 2..4 -> "цикла"
        else -> "циклов"
    }
    return "Разгрузка через $k $w"
}

/** Набор резин: название и помощь в кг; можно добавить новую и удалить. */
@Composable
private fun BandsDialog(
    initial: List<ru.streetlift.tracker.domain.Band>,
    onDismiss: () -> Unit,
    onSave: (List<ru.streetlift.tracker.domain.Band>) -> Unit,
) {
    val rows = remember {
        androidx.compose.runtime.mutableStateListOf<BandRow>().apply { addAll(initial.map { BandRow(it.name, Fmt.step(it.kg), it.hidden) }) }
    }
    val dups = ru.streetlift.tracker.domain.Bands.duplicateIndices(rows.map { it.name })
    val valid = dups.isEmpty() && rows.all { r -> r.name.isNotBlank() && (r.kg.replace(',', '.').toFloatOrNull() ?: 0f) > 0f }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Резины") },
        text = {
            Column(
                Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Помощь каждой резины в кг. Лестница сочетаний собирается сама. Скрытая резина не попадает в программу, но остаётся в списке.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rows.forEachIndexed { i, r ->
                    val dim = if (r.hidden) Modifier.alpha(0.5f) else Modifier
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            value = r.name,
                            onValueChange = { rows[i] = r.copy(name = it) },
                            label = { Text(if (r.hidden) "Название (скрыта)" else "Название") },
                            singleLine = true,
                            isError = i in dups,
                            supportingText = if (i in dups) ({ Text("Такое название уже есть") }) else null,
                            modifier = Modifier.weight(1.4f).then(dim),
                        )
                        OutlinedTextField(
                            value = r.kg,
                            onValueChange = { rows[i] = r.copy(kg = it) },
                            label = { Text("кг") },
                            singleLine = true,
                            isError = (r.kg.replace(',', '.').toFloatOrNull() ?: 0f) <= 0f,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f).then(dim),
                        )
                        IconButton(onClick = { rows[i] = r.copy(hidden = !r.hidden) }) {
                            Icon(
                                if (r.hidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (r.hidden) "Показать" else "Скрыть",
                            )
                        }
                        IconButton(onClick = { rows.removeAt(i) }) { Icon(Icons.Filled.Delete, contentDescription = "Удалить") }
                    }
                }
                if (rows.size < 8) {
                    TextButton(onClick = { rows.add(BandRow("", "", false)) }) { Text("+ Добавить резину") }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        rows.map { r -> ru.streetlift.tracker.domain.Band(r.name.trim(), r.kg.replace(',', '.').toFloat(), r.hidden) }
                            .sortedByDescending { it.kg },
                    )
                },
                enabled = valid,
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** Строка редактора резин. */
private data class BandRow(val name: String, val kg: String, val hidden: Boolean)

/** Напоминания о тренировке: накануне, в день и вечером, если не сделана; время — по нажатию. */
@Composable
private fun ReminderSettings(s: SettingsEntity, onChange: (SettingsEntity) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var exact by remember { mutableStateOf(ru.streetlift.tracker.reminder.Reminders.canExact(ctx)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        exact = ru.streetlift.tracker.reminder.Reminders.canExact(ctx)
        onPauseOrDispose { }
    }
    fun hm(m: Int) = String.format(java.util.Locale.US, "%d:%02d", m / 60, m % 60)
    fun pick(current: Int, set: (Int) -> Unit) {
        android.app.TimePickerDialog(ctx, { _, h, m -> set(h * 60 + m) }, current / 60, current % 60, true).show()
    }
    @Composable
    fun Item(title: String, sub: String, on: Boolean, minutes: Int, onToggle: (Boolean) -> Unit, onTime: (Int) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { pick(minutes, onTime) }) {
                Text("$title · ${hm(minutes)}", style = MaterialTheme.typography.bodyMedium)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = onToggle)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Напоминания", style = MaterialTheme.typography.titleMedium)
        Text("Нажмите на строку, чтобы изменить время.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Item("Накануне", "«Завтра тренировка» — если по плану она завтра", s.remindEve, s.remindEveMin,
            { onChange(s.copy(remindEve = it)) }, { onChange(s.copy(remindEveMin = it)) })
        Item("В день тренировки", "«Сегодня тренировка», кнопки «Начать» и «Завтра»", s.remindDay, s.remindDayMin,
            { onChange(s.copy(remindDay = it)) }, { onChange(s.copy(remindDayMin = it)) })
        Item("Вечером, если не сделана", "«Тренировка сегодня ещё не сделана», «Начать» и «Завтра»", s.remindLate, s.remindLateMin,
            { onChange(s.copy(remindLate = it)) }, { onChange(s.copy(remindLateMin = it)) })
        if (!exact && (s.remindEve || s.remindDay || s.remindLate)) {
            Text(
                "Нет разрешения на точное время — напоминание может прийти с опозданием на несколько минут.",
                style = MaterialTheme.typography.bodySmall,
                color = ru.streetlift.tracker.ui.theme.WarnOrange,
            )
            TextButton(onClick = {
                ru.streetlift.tracker.reminder.Reminders.exactSettingsIntent(ctx)?.let { runCatching { ctx.startActivity(it) } }
            }) { Text("Разрешить точное время") }
        }
    }
}

/**
 * Строка упражнения в «Цикле». [block] — 0 текущий цикл, 1 следующий.
 * [ahead] — во втором цикле для упражнения, которое есть и в первом: значения текущие,
 * разгрузка показывается, только если она придётся именно на следующий цикл.
 */
private val pastDateFmt = java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM", java.util.Locale.forLanguageTag("ru"))

/** Выход на день прошлого цикла: дата, сделан/пропущен и план упражнений, с каким выходил. */
@Composable
private fun PastEntryView(day: DayEntity, en: PastEntry) {
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                en.at == null && en.restoredFromNext == true -> "пропущен · план по следующему выполнению дня"
                en.at == null -> "пропущен · действующий план"
                else -> (if (en.skipped) "пропущен: " else "сделан: ") +
                    java.time.Instant.ofEpochMilli(en.at).atZone(java.time.ZoneId.systemDefault()).format(pastDateFmt)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (en.skipped) Box(Modifier.alpha(0.6f)) { Tag("Пропущен", MaterialTheme.colorScheme.outline) }
    }
    val list = en.exercises
    if (list == null) {
        Text("план не сохранился", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    ru.streetlift.tracker.domain.ProgramOrder.order(day.position, list.filter { it.activeInSlot(en.slot) }, en.priority).forEach { e ->
        PastExerciseRow(e, en)
    }
}

/** Упражнение по плану прошлой тренировки (только просмотр). */
@Composable
private fun PastExerciseRow(e: ExerciseEntity, en: PastEntry) {
    // Приглушённо: прошедший день — только просмотр
    Column(Modifier.fillMaxWidth().alpha(0.6f).padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (e.mode == ExerciseMode.CALIBRATION) Tag("Калибровка", MaterialTheme.colorScheme.secondary)
            else if (e.emergencyDeloadNext && !e.plannedDeload(en.deloadEvery, en.isDeload)) Tag("Разгрузка", ru.streetlift.tracker.ui.theme.WarnOrange)
            else if (en.isDeload || e.plannedDeload(en.deloadEvery, false)) Tag("Разгрузка", ru.streetlift.tracker.ui.theme.DeloadGreen)
        }
        Text(
            "${Fmt.range(e.minSets, e.maxSets)} × ${Fmt.range(e.effMinReps, e.effMaxReps)}${if (e.isSeconds) " с" else ""} · " +
                "${Fmt.rir(e.targetRirMin, e.targetRirMax)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        e.leverageStage?.let { Text("Стадия: ${Fmt.stageText(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (e.mode != ExerciseMode.CALIBRATION) {
            Text(
                if (e.isJump) "План: ${e.jumpState?.let { "${it.heightCm} см · ${Fmt.weight(it.weightKg)} × ${it.reps}" } ?: "высота не задана"}"
                else "План: ${Fmt.weight(e.weightKg)}, ${e.plannedSets} подх., цель ${e.targetReps}+${if (e.isSeconds) " с" else ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExerciseRow(e: ExerciseEntity, s: SettingsEntity, ahead: Boolean, preview: CycleExercise?, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            if (preview?.plan?.isCalibration == true) Tag("Калибровка", MaterialTheme.colorScheme.secondary)
        }
        if (preview == null) {
            Text("Пропуск на подводке", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        val plan = preview.plan
        Text(
            "${plan.sets} × ${Fmt.range(plan.repsMin, plan.repsMax)}${if (e.isSeconds) " с" else ""} · " +
                "${plan.rirSummary(e.isSeconds)} · шаг ${Fmt.step(if (e.isJump) ru.streetlift.tracker.domain.Jumps.WEIGHT_STEP else e.weightStep)} кг",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val pauses = buildList<String> {
            if (e.unilateral) add("смена стороны ${Fmt.clock(WorkoutPlanner.SIDE_SWITCH_SECONDS)}")
            preview.rest.forEach { add(it) }
        }
        if (pauses.isNotEmpty()) Text(
            "Отдых · " + pauses.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
        )
        e.leverageStage?.let { Text("Стадия: ${Fmt.stageText(it)}", style = MaterialTheme.typography.bodySmall) }
        if (e.stageCeiling) {
            Tag("Потолок стадии достигнут — можно переходить на следующую стадию", ru.streetlift.tracker.ui.theme.WarnOrange)
        }
        if (ahead) {
            // Разгрузка на цикл вперёд: сейчас её нет, а следующий цикл упражнения — N-й
            val nowDeload = s.forcedDeload || e.plannedDeload(s.deloadEvery, false)
            if (e.mode.working && !nowDeload && e.cycleNo == s.deloadEvery - 1) {
                Tag("Разгрузка", ru.streetlift.tracker.ui.theme.DeloadGreen)
            }
        } else if (e.mode != ExerciseMode.CALIBRATION) {
            when {
                plan.isEmergencyDeload ->
                    Tag("Разгрузка", ru.streetlift.tracker.ui.theme.WarnOrange)
                plan.isDeload ->
                    Tag("Разгрузка", ru.streetlift.tracker.ui.theme.DeloadGreen)
                e.deloadDue(s.deloadEvery) && e.skipPlannedDeload == true ->
                    Tag("Без разгрузки", ru.streetlift.tracker.ui.theme.DeloadGreen)
                else -> deloadInText(e, s.deloadEvery)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (e.mode != ExerciseMode.CALIBRATION) {
            Text(
                (if (plan.isPeakTarget) "На пике · ${Fmt.weight(plan.weightKg)}" else if (e.isJump) "Сейчас: ${e.jumpState?.let { ru.streetlift.tracker.domain.Jumps.describe(it.forPlan()) } ?: "высота не задана"}"
                else "${Fmt.weight(plan.weightKg)} · цель ${plan.targetReps}+${if (e.isSeconds) " с" else ""}") +
                    (if (e.altSlot != null) " · через цикл" else ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private data class CycleExercise(val plan: ru.streetlift.tracker.domain.SessionPlan, val rest: List<String>)

/** Те же переходы и длительности, что в плеере. Будущий цикл — ориентир по рабочему плану. */
private fun cyclePreview(
    day: DayEntity, exercises: List<ExerciseEntity>, s: SettingsEntity, phase: PeakPhase,
    active: ru.streetlift.tracker.data.db.SessionEntity?, current: Boolean,
): Map<Long, CycleExercise> {
    val session = active ?: ru.streetlift.tracker.data.db.SessionEntity(
        dayId = day.id, dayName = day.name, startedAt = 0L, roundNumber = s.completedRounds + 1,
        isDeload = current && s.forcedDeload && phase == PeakPhase.NONE, alternating = day.alternating,
        peakIds = if (phase != PeakPhase.NONE) s.peakExerciseIds else null,
    )
    val ids = session.peakIds?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
    val plans = exercises.mapNotNull { e ->
        val due = phase == PeakPhase.NONE && if (current) e.plannedDeload(s.deloadEvery, session.isDeload)
            else e.mode.working && !s.forcedDeload && e.cycleNo == s.deloadEvery - 1
        val state = if (current) e.toState() else e.toState().copy(emergencyDeloadNext = false)
        val plan = Peaking.resolve(e.toConfig(), state, e.type, due, phase,
            e.id in ids, s.bodyWeightKg, s.compTarget(e.id, e.name)) ?: return@mapNotNull null
        val supported = if (s.endurance && !e.isJump) ru.streetlift.tracker.domain.RunPlan.support(plan) else plan
        val ready = if (e.isJump && session.readiness == 1) supported
            else ru.streetlift.tracker.data.repo.applyReadiness(supported, session.readiness)
        val adjusted = if (session.afterPause) ready.copy(sets = (ready.sets - 1).coerceAtLeast(1)) else ready
        e.id to if (e.isJump) ru.streetlift.tracker.domain.jumpPlan(e.jumpState, adjusted) else adjusted
    }.toMap()
    val result = WorkoutPlanner.compute(session, exercises.filter { it.id in plans }, plans,
        emptyList(), emptyMap(), emptyMap(), false)
    val rests = result.rows.windowed(3, 2).mapNotNull { transition ->
        val from = transition[0] as? StepRow.Work ?: return@mapNotNull null
        val rest = transition[1] as? StepRow.Rest ?: return@mapNotNull null
        val to = transition[2] as? StepRow.Work ?: return@mapNotNull null
        val label = when {
            from.block.exercise.id == to.block.exercise.id -> "между подходами"
            from.setNumber < from.block.plannedCount -> "в суперсете"
            else -> "до смены упражнения"
        }
        from.block.exercise.id to "$label ${Fmt.clock(rest.seconds)}"
    }.groupBy({ it.first }, { it.second })
    return plans.mapValues { (id, plan) -> CycleExercise(plan, rests[id].orEmpty().distinct()) }
}
