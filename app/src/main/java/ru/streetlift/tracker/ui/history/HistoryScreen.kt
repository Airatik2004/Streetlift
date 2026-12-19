package ru.streetlift.tracker.ui.history

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import ru.streetlift.tracker.ui.common.SetEditDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.streetlift.tracker.data.db.SessionEntity
import ru.streetlift.tracker.data.db.SetLogEntity
import ru.streetlift.tracker.data.db.StageArchiveEntity
import ru.streetlift.tracker.data.repo.WorkoutRepository
import ru.streetlift.tracker.domain.Fmt
import ru.streetlift.tracker.ui.common.ConfirmDialog
import ru.streetlift.tracker.ui.common.Tag
import ru.streetlift.tracker.ui.home.formatDateTime
import ru.streetlift.tracker.ui.theme.DeloadGreen
import java.time.LocalDate

data class HistoryItem(val session: SessionEntity, val byExercise: List<Pair<String, List<SetLogEntity>>>)

/** Строка истории: тренировка или пропущенный день. */
data class HistoryRow(val item: HistoryItem? = null, val skip: ru.streetlift.tracker.data.db.SkipEntity? = null) {
    val at: Long get() = item?.session?.startedAt ?: skip?.skippedAt ?: 0L
    val key: String get() = item?.let { "s${it.session.id}" } ?: "k${skip?.id}"
}

class HistoryViewModel(private val repo: WorkoutRepository) : ViewModel() {

    val diary = androidx.compose.runtime.mutableStateListOf<SetLogEntity>()
    var saving by mutableStateOf(false)
        private set

    fun saveDiary(deload: Boolean, done: () -> Unit, error: (String) -> Unit) {
        if (saving || diary.isEmpty()) return
        saving = true
        viewModelScope.launch {
            try {
                repo.saveDiary(diary.toList(), deload)
                diary.clear()
                done()
            } catch (e: Exception) {
                error("Не удалось сохранить тренировку")
            } finally {
                saving = false
            }
        }
    }

    val items: StateFlow<List<HistoryItem>> = combine(repo.finishedSessions, repo.allSets) { sessions, sets ->
        val bySession = sets.groupBy { it.sessionId }
        sessions.map { s ->
            val logs = bySession[s.id].orEmpty().sortedBy { it.loggedAt }
            // Разные стадии одного упражнения — разные строки статистики
            HistoryItem(
                s,
                logs.groupBy { log ->
                    log.exerciseName + (log.leverageStage?.let { " · $it" } ?: "") + if (log.isCalibration) " (калибровка)" else ""
                }.toList(),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val skips: StateFlow<List<ru.streetlift.tracker.data.db.SkipEntity>> =
        repo.skips.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val archive: StateFlow<List<StageArchiveEntity>> =
        repo.stageArchive.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun export(cr: ContentResolver, uri: Uri, onResult: (String) -> Unit) = viewModelScope.launch {
        val r = runCatching {
            val text = repo.exportJson()
            withContext(Dispatchers.IO) {
                val out = cr.openOutputStream(uri) ?: error("не удалось открыть файл")
                out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            }
        }
        onResult(r.fold({ "База экспортирована" }, { "Ошибка экспорта: ${it.message}" }))
    }

    fun importBackup(cr: ContentResolver, uri: Uri, onResult: (String) -> Unit) = viewModelScope.launch {
        val r = runCatching {
            val text = withContext(Dispatchers.IO) {
                val input = cr.openInputStream(uri) ?: error("не удалось открыть файл")
                input.use { it.readBytes().toString(Charsets.UTF_8) }
            }
            repo.importJson(text)
        }
        onResult(r.fold({ "База восстановлена из файла" }, { "Ошибка импорта: ${it.message}" }))
    }

    val rollbackableId: StateFlow<Long?> =
        repo.rollbackableSessionId.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun updateSet(set: SetLogEntity) = viewModelScope.launch { repo.updateSet(set) }
    fun deleteSet(set: SetLogEntity) = viewModelScope.launch { repo.deleteSet(set) }

    fun delete(id: Long, onResult: (String) -> Unit) = viewModelScope.launch {
        val rolled = repo.deleteSession(id)
        onResult(if (rolled) "Тренировка удалена, план и цикл возвращены к состоянию до неё" else "Тренировка удалена из истории")
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(repo: WorkoutRepository, focusSessionId: Long? = null, onFocused: () -> Unit = {}) {
    val vm: HistoryViewModel = viewModel(factory = viewModelFactory { initializer { HistoryViewModel(repo) } })
    val history by vm.items.collectAsStateWithLifecycle()
    val skips by vm.skips.collectAsStateWithLifecycle()
    val stages by repo.stages.collectAsStateWithLifecycle(initialValue = emptyList())
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("Все") }
    androidx.compose.runtime.LaunchedEffect(focusSessionId) {
        if (focusSessionId != null) { query = ""; filter = "Все" }
    }
    // Тренировки и пропуски — вместе, по дате
    val rows = remember(history, skips, query, filter) {
        val term = query.trim()
        (history.map { HistoryRow(item = it) } + skips.map { HistoryRow(skip = it) }).filter { row ->
            val entry = row.item
            val matches = when (filter) {
                "Тренировки" -> entry != null
                "Пропуски" -> row.skip != null
                "Разгрузки" -> entry?.session?.isDeload == true || entry?.byExercise?.any { (_, sets) -> sets.any { it.isDeload } } == true
                "Пик" -> entry?.session?.peakPhase != null
                "Дневник" -> entry?.session?.roundNumber == 0
                else -> true
            }
            matches && (term.isEmpty() || (entry?.session?.dayName ?: row.skip?.dayName.orEmpty()).contains(term, true) ||
                entry?.byExercise?.any { it.first.contains(term, true) } == true || formatDateTime(row.at).contains(term, true))
        }.sortedByDescending { it.at }
    }
    val archive by vm.archive.collectAsStateWithLifecycle()
    val rollbackableId by vm.rollbackableId.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val toast: (String) -> Unit = { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }

    var journalOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val firstDay = history.filter { it.session.roundNumber == 0 }.minOfOrNull { it.session.startedAt }
        ?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }
    val week = diaryWeek(firstDay, LocalDate.now())
    if (journalOpen) DiaryDialog(vm, week, { journalOpen = false }, toast)
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var toDelete by remember { mutableStateOf<SessionEntity?>(null) }
    var editSet by remember { mutableStateOf<SetLogEntity?>(null) }
    var expanded by remember { mutableStateOf(setOf<Long>()) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Переход из графика: раскрыть и прокрутить к нужной тренировке
    androidx.compose.runtime.LaunchedEffect(focusSessionId, rows) {
        val id = focusSessionId ?: return@LaunchedEffect
        val pos = rows.indexOfFirst { it.item?.session?.id == id }
        if (pos < 0) return@LaunchedEffect
        expanded = expanded + id
        val before = 2 + (if (archive.isNotEmpty()) 1 else 0)
        listState.scrollToItem(before + pos)
        onFocused()
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.export(ctx.contentResolver, uri, toast)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImport = uri
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "filters") {
            Column {
                OutlinedButton(onClick = { journalOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (vm.diary.isNotEmpty()) "Продолжить запись" else if (week == 5)
                        "Свободная тренировка · неделя разгрузки" else "Записать тренировку без программы")
                }
                androidx.compose.material3.OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("День, упражнение, рычаг или дата") },
                    trailingIcon = { if (query.isNotEmpty()) androidx.compose.material3.TextButton(onClick = { query = "" }) { Text("Сброс") } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Все", "Тренировки", "Разгрузки", "Пик", "Пропуски", "Дневник").forEach { option ->
                        androidx.compose.material3.FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) })
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Бэкап базы (JSON)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Цикл, веса, прогресс плана и вся история. Импорт полностью заменяет текущие данные. " +
                            "Автокопии — в «Загрузки/StreetLift» после каждой тренировки и пробежки, хранятся последние ${ru.streetlift.tracker.data.backup.AutoBackup.KEEP}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { exportLauncher.launch("streetlift-backup-${LocalDate.now()}.json") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Экспорт")
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Импорт")
                        }
                    }
                }
            }
        }

        if (archive.isNotEmpty()) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Архив стадий рычага", style = MaterialTheme.typography.titleMedium)
                        archive.forEach { a ->
                            Text(
                                "${a.exerciseName}: ${a.stage} → ${a.newStage ?: "без стадии"}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "${formatDateTime(a.archivedAt)} · было ${Fmt.weight(a.weightKg)}, " +
                                    "${a.plannedSets} подх., цель ${a.targetReps}+, циклов на весе: ${a.roundsAtWeight}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        if (rows.isEmpty()) {
            item {
                Text(
                    if (filter == "Все" && query.isBlank()) "Пока нет завершённых тренировок." else "По этому фильтру записей нет.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        items(rows, key = { it.key }) { row ->
            val sk = row.skip
            if (sk != null) {
                SkipCard(sk)
            } else {
                val entry = row.item!!
                val s = entry.session
                val isOpen = s.id in expanded
                Card(
                    Modifier
                        .fillMaxWidth()
                        .clickable { expanded = if (isOpen) expanded - s.id else expanded + s.id },
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.dayName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${formatDateTime(s.startedAt)}" +
                                        (s.priority?.let { p -> runCatching { ru.streetlift.tracker.domain.Priority.valueOf(p) }.getOrNull() }?.let { " · ${it.title.lowercase()}" } ?: "") +
                                        (if (s.roundNumber == 0) "" else " · цикл ${s.shownCycle} из 5"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (s.isDeload || entry.byExercise.any { (_, logs) -> logs.any { it.isDeload } }) {
                                val emergency = remember(entry) {
                                    !s.isDeload && s.rollback?.let { raw ->
                                        runCatching {
                                            val snap = ru.streetlift.tracker.data.backup.BackupJson.decodeRollback(raw)
                                            snap.exercises.any { ex -> ex.emergencyDeloadNext &&
                                                !ex.plannedDeload(snap.settings.deloadEvery, false) &&
                                                entry.byExercise.any { (_, logs) -> logs.any { it.exerciseId == ex.id && it.isDeload } } }
                                        }.getOrDefault(false)
                                    } == true
                                }
                                Tag("Разгрузка", if (emergency) ru.streetlift.tracker.ui.theme.WarnOrange else DeloadGreen)
                            }
                            IconButton(onClick = { toDelete = s }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Удалить", modifier = Modifier.size(20.dp))
                            }
                        }
                        entry.byExercise.forEach { (name, logs) ->
                            Text(name, style = MaterialTheme.typography.bodyMedium)
                            // Долгое нажатие на подход — изменить
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                logs.forEach { log ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { editSet = log }),
                                    ) {
                                        Text(
                                            (when (log.side) { "L" -> "Л "; "R" -> "П "; else -> "" }) +
                                                (if (log.heightCm != null) "${log.heightCm} см · ${Fmt.weightValue(log.weightKg)}×${log.reps}"
                                                else "${Fmt.weightValue(log.weightKg)}×${log.reps}${if (log.isSeconds) "с" else ""} · ${Fmt.rirValue(log.rir)}"),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                        if (isOpen && s.summary.isNotBlank()) {
                            HorizontalDivider()
                            Text("План после тренировки", style = MaterialTheme.typography.labelLarge)
                            Text(ru.streetlift.tracker.ui.common.planSummary(s.summary, history = true), style = MaterialTheme.typography.bodySmall)
                        } else if (s.summary.isNotBlank()) {
                            Text(
                                "Нажмите, чтобы увидеть пересчёт плана",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }

    pendingImport?.let { uri ->
        ConfirmDialog(
            title = "Импортировать базу?",
            text = "Все текущие данные (цикл, веса, история) будут заменены содержимым файла.",
            confirm = "Импортировать",
            onDismiss = { pendingImport = null },
            onConfirm = {
                pendingImport = null
                vm.importBackup(ctx.contentResolver, uri, toast)
            },
        )
    }
    editSet?.let { log ->
        SetEditDialog(
            log = log,
            stages = stages.filter { it.groupKey == ru.streetlift.tracker.domain.StageGroups.groupForName(log.exerciseName) },
            onDismiss = { editSet = null },
            onSave = {
                vm.updateSet(it)
                editSet = null
            },
            onDelete = {
                vm.deleteSet(it)
                editSet = null
            },
        )
    }
    toDelete?.let { s ->
        ConfirmDialog(
            title = "Удалить тренировку?",
            text = "${s.dayName}, ${formatDateTime(s.startedAt)}. " + if (s.roundNumber == 0) {
                "Запись и её подходы удалятся из дневника."
            } else if (s.id == rollbackableId) {
                "Это последняя тренировка: день цикла, номер цикла, веса и подходы вернутся к состоянию до неё."
            } else {
                "Запись удалится только из истории — план цикла не изменится (на неё уже опираются более поздние тренировки)."
            },
            confirm = "Удалить",
            onDismiss = { toDelete = null },
            onConfirm = {
                vm.delete(s.id, toast)
                toDelete = null
            },
        )
    }
}

/** Пропущенный день в истории. */
@Composable
private fun SkipCard(k: ru.streetlift.tracker.data.db.SkipEntity) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(k.dayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    formatDateTime(k.skippedAt) + (k.cycleInMeso?.let { " · цикл $it из 5" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Tag("Пропущен", MaterialTheme.colorScheme.outline)
        }
    }
}
