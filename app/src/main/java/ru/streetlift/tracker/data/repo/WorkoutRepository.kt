package ru.streetlift.tracker.data.repo

import ru.streetlift.tracker.data.db.forDay
import ru.streetlift.tracker.data.db.upcoming
import ru.streetlift.tracker.data.db.DAY3_STRENGTH
import ru.streetlift.tracker.data.db.DAY3_REPS
import ru.streetlift.tracker.data.db.storeVariant
import ru.streetlift.tracker.data.db.day3Main
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import ru.streetlift.tracker.data.backup.BackupData
import ru.streetlift.tracker.data.backup.BackupJson
import ru.streetlift.tracker.data.backup.RollbackData
import ru.streetlift.tracker.data.db.AppDatabase
import ru.streetlift.tracker.data.db.availableSlot
import ru.streetlift.tracker.data.db.DayEntity
import ru.streetlift.tracker.data.db.ExerciseEntity
import ru.streetlift.tracker.data.db.SessionEntity
import ru.streetlift.tracker.data.db.SetLogEntity
import ru.streetlift.tracker.data.db.SettingsEntity
import ru.streetlift.tracker.data.db.StageArchiveEntity
import ru.streetlift.tracker.data.db.StageEntity
import ru.streetlift.tracker.domain.Competition
import ru.streetlift.tracker.domain.actionLabel
import ru.streetlift.tracker.domain.CycleState
import ru.streetlift.tracker.domain.SessionPlan
import ru.streetlift.tracker.domain.Fmt
import ru.streetlift.tracker.domain.Jumps
import ru.streetlift.tracker.domain.DeloadOverride
import ru.streetlift.tracker.domain.ExerciseMode
import ru.streetlift.tracker.domain.PeakPhase
import ru.streetlift.tracker.domain.Peaking
import ru.streetlift.tracker.domain.StageGroups
import ru.streetlift.tracker.domain.ExerciseType
import ru.streetlift.tracker.domain.ProgressionEngine
import ru.streetlift.tracker.domain.ReserveRule
import ru.streetlift.tracker.domain.SetResult
import java.time.LocalDate
import kotlin.math.max

class WorkoutRepository(private val db: AppDatabase) {

    private val settingsDao = db.settingsDao()
    private val programDao = db.programDao()
    private val sessionDao = db.sessionDao()
    private val statsDao = db.statsDao()

    // ---------------- Статистика ----------------

    val manualRecords: Flow<List<ru.streetlift.tracker.data.db.ManualRecordEntity>> = statsDao.observeManual()
    val runs: Flow<List<ru.streetlift.tracker.data.db.RunEntity>> = statsDao.observeRuns()

    suspend fun addManualRecord(r: ru.streetlift.tracker.data.db.ManualRecordEntity) { statsDao.insertManual(r) }
    suspend fun deleteManualRecord(id: Long) = statsDao.deleteManual(id)
    suspend fun saveRun(r: ru.streetlift.tracker.data.db.RunEntity) { statsDao.insertRun(r) }
    suspend fun deleteRun(id: Long) = statsDao.deleteRun(id)

    val settings: Flow<SettingsEntity> = settingsDao.observe().map { (it ?: SettingsEntity()).also(::applyBands) }
    val days: Flow<List<DayEntity>> = programDao.observeDays()
    val exercises: Flow<List<ExerciseEntity>> = programDao.observeExercises()
    val activeSession: Flow<SessionEntity?> = sessionDao.observeActive()
    val lastFinishedSession: Flow<SessionEntity?> = sessionDao.observeLastFinished()
    val finishedSessions: Flow<List<SessionEntity>> = sessionDao.observeFinished()
    suspend fun countSetsAtStage(name: String, stage: String): Int = sessionDao.countSetsAtStage(name, stage)

    /** Последнее сделанное из пары пистолетики / прыжки — от него зависит, что будет в Дне 1. */
    val lastAlt: Flow<ru.streetlift.tracker.data.db.LastAlt?> = sessionDao.observeLastAlt()
    val allSets: Flow<List<SetLogEntity>> = sessionDao.observeAllSets()
    val skips: Flow<List<ru.streetlift.tracker.data.db.SkipEntity>> = sessionDao.observeSkips()
    val stages: Flow<List<StageEntity>> = programDao.observeStages().map { orderedStages(it) }
    val stageArchive: Flow<List<StageArchiveEntity>> = programDao.observeArchive()

    suspend fun getStages(): List<StageEntity> = orderedStages(programDao.getStages())

    private fun orderedStages(stages: List<StageEntity>): List<StageEntity> {
        val order = DefaultTemplate.builtInStages().associate { it.name to it.position }
        return stages.sortedWith(compareBy({ it.groupKey }, { order[it.name] ?: it.position }))
    }

    fun observeSets(sessionId: Long): Flow<List<SetLogEntity>> = sessionDao.observeSets(sessionId)

    suspend fun getSettings(): SettingsEntity = (settingsDao.get() ?: SettingsEntity()).also(::applyBands)

    /** Набор резин из настроек — для лестницы помощи и подписей. */
    private fun applyBands(s: SettingsEntity) {
        val list = s.bandList
        if (list != ru.streetlift.tracker.domain.Bands.current) ru.streetlift.tracker.domain.Bands.current = list
    }

    /** Отрицательные веса — к ближайшему сочетанию резин; где резин нет — 0. */
    private suspend fun snapAssistWeights() {
        getSettings()
        val fixed = programDao.getAllExercises().mapNotNull { e ->
            val w = e.loadScale.snap(e.weightKg)
            if (kotlin.math.abs(w - e.weightKg) > 0.001f) e.copy(weightKg = w) else null
        }
        if (fixed.isNotEmpty()) programDao.updateExercises(fixed)
    }

    /** Напоминания: накануне и в день тренировки (минуты от полуночи). */
    suspend fun setReminders(eve: Boolean, eveMin: Int, day: Boolean, dayMin: Int, late: Boolean, lateMin: Int) {
        settingsDao.upsert(
            getSettings().copy(
                remindEve = eve, remindEveMin = eveMin, remindDay = day, remindDayMin = dayMin,
                remindLate = late, remindLateMin = lateMin,
            ),
        )
    }

    /** Сохранить набор резин (название + помощь в кг + скрыта). Повторы названий отбрасываются. */
    suspend fun setBands(bands: List<ru.streetlift.tracker.domain.Band>) {
        val clean = bands
            .map { it.copy(name = it.name.replace(",", " ").replace(":", " ").trim().trimStart('~').trim()) }
            .filter { it.name.isNotBlank() && it.kg > 0f }
            .distinctBy { ru.streetlift.tracker.domain.Bands.nameKey(it.name) }
        settingsDao.upsert(getSettings().copy(bands = ru.streetlift.tracker.domain.Bands.encode(clean)))
        snapAssistWeights()
    }
    suspend fun getSession(id: Long): SessionEntity? = sessionDao.getSession(id)
    suspend fun getExercisesForDay(dayId: Long): List<ExerciseEntity> = programDao.getExercisesForDay(dayId)
    suspend fun getDay(id: Long): DayEntity? = programDao.getDay(id)

    private fun today(): Long = LocalDate.now().toEpochDay()

    /** Первый запуск: заливаем шаблон цикла. */
    suspend fun ensureSeeded() {
        db.withTransaction {
            if (settingsDao.get() == null) {
                if (programDao.getDays().isEmpty()) DefaultTemplate.seedProgram(programDao)
                settingsDao.upsert(SettingsEntity())
            }
            if (programDao.getStages().isEmpty()) programDao.insertStages(DefaultTemplate.builtInStages())
            snapAssistWeights()
        }
    }

    /** Общий прогресс: состояние упражнения копируется во все его копии с тем же shareKey. */
    private suspend fun syncShared(changed: List<ExerciseEntity>) {
        val keyed = changed.filter { it.shareKey != null }
        if (keyed.isEmpty()) return
        val all = programDao.getAllExercises()
        val copies = keyed.flatMap { src ->
            all.filter { it.shareKey == src.shareKey && it.id != src.id }
                .map {
                    it.withState(src.toState()).copy(
                        leverageStage = src.leverageStage,
                        skipPlannedDeload = src.skipPlannedDeload,
                        deloadSessions = src.deloadSessions,
                    )
                }
        }
        if (copies.isNotEmpty()) programDao.updateExercises(copies)
    }

    // ---------------- Тренировка ----------------

    suspend fun startSession(dayId: Long, readiness: Int = 0): Long = db.withTransaction {
        sessionDao.getActive()?.let { return@withTransaction it.id }
        val s = getSettings()
        val day = programDao.getDay(dayId) ?: error("День не найден")
        val phase = Peaking.phaseOn(s.peakEpochDay, today(), s.peakSpanDays)
        // Подготовка к пику после паузы ≥ 3 дней — первая тренировка на подход легче
        val afterPause = phase == PeakPhase.PRE_PEAK && s.missedDays(today()) >= Peaking.PAUSE_DAYS
        val dayExercises = programDao.getExercisesForDay(day.id)
        sessionDao.insertSession(
            SessionEntity(
                dayId = day.id,
                dayName = if (day.name == DAY3_REPS && phase == PeakPhase.NONE) day.upcoming(sessionDao.getAllSessions()).name else day.name,
                startedAt = System.currentTimeMillis(),
                roundNumber = s.completedRounds + 1,
                // Общая принудительная разгрузка; плановая — у каждого упражнения своя. Подводка перекрывает
                isDeload = s.forcedDeload && phase == PeakPhase.NONE,
                alternating = day.alternating,
                peakPhase = phase.takeIf { it != PeakPhase.NONE }?.name,
                peakIds = if (phase == PeakPhase.NONE) null
                else s.power?.let { k -> powerLiftsNext(s, k).joinToString(",") { it.id.toString() } } ?: s.peakExerciseIds,
                priority = s.priority.name,
                afterPause = afterPause,
                cycleInMeso = s.cycleInMeso,
                readiness = readiness.coerceIn(0, 2),
                // День 1: пистолетики или прыжки — то, что делалось давнее; фиксируется на всю тренировку
                altSlot = if (dayExercises.any { it.altSlot != null }) {
                    availableSlot(dayExercises, ru.streetlift.tracker.data.db.nextAltSlot(sessionDao.getLastAlt()))
                } else null,
            ),
        )
    }

    /** Начать тренировку запланированного дня (из уведомления «Начать»); идущая — вернуть её. */
    suspend fun startPlanned(): Long? {
        sessionDao.getActive()?.let { return it.id }
        val days = programDao.getDays()
        val idx = plannedDayIndex(getSettings(), days, programDao.getAllExercises(), sessionDao.getAllSessions(), today())
        val day = days.getOrNull(idx) ?: return null
        val exs = programDao.getExercisesForDay(day.id)
        if (exs.isNotEmpty() && exs.all { it.mode.paused } && getSettings().power == null) return null
        return startSession(day.id)
    }

    /** Запланированный день цикла (с учётом выхода на пик) — для напоминаний. */
    suspend fun plannedDay(): DayEntity? {
        val days = programDao.getDays()
        val settings = getSettings()
        val history = sessionDao.getAllSessions()
        val idx = plannedDayIndex(settings, days, programDao.getAllExercises(), history, today())
        val day = days.getOrNull(idx) ?: return null
        val phase = Peaking.phaseOn(settings.peakEpochDay, maxOf(today(), settings.nextWorkoutEpochDay ?: today()), settings.peakSpanDays)
        return if (phase == PeakPhase.NONE) day.upcoming(history) else day
    }

    suspend fun hasActiveSession(): Boolean = sessionDao.getActive() != null

    /**
     * Слабая сторона по прошлой тренировке упражнения: меньше повторов в сумме;
     * поровну — ближе к отказу (меньше RIR в сумме); и это поровну или нет данных — левая.
     */
    suspend fun weakSide(exerciseName: String, excludeSession: Long): String {
        val sided = sessionDao.getAllSets().filter { it.exerciseName == exerciseName && it.side != null && it.sessionId != excludeSession }
        val last = sided.maxOfOrNull { it.sessionId } ?: return "L"
        val s = sided.filter { it.sessionId == last }
        val left = s.filter { it.side == "L" }
        val right = s.filter { it.side == "R" }
        val lReps = left.sumOf { it.reps }
        val rReps = right.sumOf { it.reps }
        if (lReps != rReps) return if (rReps < lReps) "R" else "L"
        return if (right.sumOf { it.rir } < left.sumOf { it.rir }) "R" else "L"
    }

    // ---------------- Подводка к старту ----------------

    suspend fun setPeak(epochDay: Long, exerciseIds: Set<Long>, bodyWeightKg: Float?) {
        settingsDao.upsert(
            getSettings().copy(
                peakEpochDay = epochDay,
                // Дата та же — длина подводки сохраняется, иначе считается от сегодня
                peakSpanDays = if (getSettings().peakEpochDay == epochDay && getSettings().peakSpanDays != null) getSettings().peakSpanDays
                else (epochDay - today()).toInt().coerceIn(Peaking.MIN_SPAN, Peaking.FULL_SPAN),
                peakExerciseIds = exerciseIds.joinToString(","),
                bodyWeightKg = bodyWeightKg ?: getSettings().bodyWeightKg,
                peakMode = SettingsEntity.PEAK_RECORDS, compDiscipline = null, compPlan = "",
                powerKind = null, powerRefs = "", powerSince = null,
                runDistM = null, runGoalSec = null, runPerWeek = null, runStart = null, runRace = null, runBaseKm = null,
            ),
        )
    }

    suspend fun clearPeak() {
        settingsDao.upsert(
            getSettings().copy(
                peakEpochDay = null, peakExerciseIds = "", peakSpanDays = null,
                peakMode = SettingsEntity.PEAK_RECORDS, compDiscipline = null, compPlan = "",
                powerKind = null, powerRefs = "", powerSince = null,
                runDistM = null, runGoalSec = null, runPerWeek = null, runStart = null, runRace = null, runBaseKm = null,
            ),
        )
    }

    suspend fun setBirthDate(day: Long?) {
        settingsDao.upsert(getSettings().copy(birthDate = day))
    }

    // ---------------- Соревнования ----------------

    /** Подходы упражнения за последние недели (завершённые тренировки) — для оценки результата. */
    private suspend fun liftSets(names: Set<String>): Map<String, List<ru.streetlift.tracker.domain.Competition.LiftSet>> {
        val since = System.currentTimeMillis() - ru.streetlift.tracker.domain.Competition.HISTORY_DAYS * 86_400_000L
        val finished = sessionDao.getAllSessions().filter { it.finishedAt != null }.map { it.id }.toSet()
        return sessionDao.getAllSets()
            .filter { it.sessionId in finished && it.loggedAt >= since && it.exerciseName in names && !it.isSeconds }
            .groupBy { it.exerciseName }
            .mapValues { (_, v) -> v.map { ru.streetlift.tracker.domain.Competition.LiftSet(it.weightKg, it.reps, it.rir) } }
    }

    /** Оценка текущего результата в дисциплине (null — свой вес не указан). */
    suspend fun competitionEstimate(d: ru.streetlift.tracker.domain.Discipline, bodyWeight: Float?): ru.streetlift.tracker.domain.Competition.Estimate? {
        val bw = bodyWeight?.takeIf { it > 0f } ?: return null
        val sets = liftSets(d.lifts.map { it.exerciseName }.toSet())
        return ru.streetlift.tracker.domain.Competition.estimate(d, bw, d.lifts.associateWith { sets[it.exerciseName].orEmpty() })
    }

    /** Снимок оценок по упражнениям дисциплины для плана пика. */
    private suspend fun competitionSnapshot(d: ru.streetlift.tracker.domain.Discipline, bodyWeight: Float?): String {
        val est = competitionEstimate(d, bodyWeight) ?: return ""
        val byName = programDao.getAllExercises().associateBy { it.name }
        return ru.streetlift.tracker.domain.Competition.encode(
            est.lifts.mapNotNull { l ->
                byName[l.lift.exerciseName]?.let { ru.streetlift.tracker.domain.Competition.Snap(it.id, l.e1rm, l.reps) }
            },
        )
    }

    /** Выход на пик к соревнованиям: дата, дисциплина, свой вес и дата рождения. */
    suspend fun setCompetitionPeak(epochDay: Long, disciplineId: String, bodyWeightKg: Float?, birthDate: Long?) {
        val d = ru.streetlift.tracker.domain.Discipline.byId(disciplineId) ?: return
        val cur = getSettings()
        val bw = bodyWeightKg ?: cur.bodyWeightKg
        val names = d.lifts.map { it.exerciseName }.toSet()
        val ids = programDao.getAllExercises().filter { it.name in names }.map { it.id }.toSet()
        settingsDao.upsert(
            cur.copy(
                peakEpochDay = epochDay,
                peakSpanDays = if (cur.peakEpochDay == epochDay && cur.peakSpanDays != null) cur.peakSpanDays
                else (epochDay - today()).toInt().coerceIn(Peaking.MIN_SPAN, Peaking.FULL_SPAN),
                peakExerciseIds = ids.joinToString(","),
                bodyWeightKg = bw,
                birthDate = birthDate ?: cur.birthDate,
                peakMode = SettingsEntity.PEAK_COMPETITION,
                compDiscipline = d.id,
                powerKind = null, powerRefs = "", powerSince = null,
                compPlan = competitionSnapshot(d, bw),
                runDistM = null, runGoalSec = null, runPerWeek = null, runStart = null, runRace = null, runBaseKm = null,
            ),
        )
    }

    // ---------------- Пауэр ----------------

    /** Подходы движений пауэра с начала подготовки (завершённые тренировки, кроме [exclude]). */
    private suspend fun powerLogs(s: SettingsEntity, exclude: Long?): List<SetLogEntity> {
        val since = s.powerSince ?: return emptyList()
        val zone = java.time.ZoneId.systemDefault()
        val sessions = sessionDao.getAllSessions().filter {
            it.finishedAt != null && it.id != exclude &&
                java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate().toEpochDay() >= since
        }.map { it.id }.toSet()
        val names = ru.streetlift.tracker.domain.Power.Lift.entries.map { it.title }.toSet()
        return sessionDao.getAllSets().filter { it.sessionId in sessions && it.exerciseName in names && !it.isSeconds }
    }

    /** Движения следующей тренировки подготовки. */
    private suspend fun powerLiftsNext(s: SettingsEntity, kind: ru.streetlift.tracker.domain.Power.Kind): List<ru.streetlift.tracker.domain.Power.Lift> =
        ru.streetlift.tracker.domain.Power.liftsFor(kind, powerLogs(s, null).map { it.sessionId }.distinct().size)

    /** Движение в тренировке: план и подпись дня (калибровка / тяжёлая / лёгкая / тонус). */
    data class PowerItem(val lift: ru.streetlift.tracker.domain.Power.Lift, val plan: SessionPlan, val label: String)

    /** Текущий максимум движения: по подходам подготовки, до них — по ориентиру (null — нет ни того, ни другого). */
    private fun powerE1rm(logs: List<SetLogEntity>, lift: ru.streetlift.tracker.domain.Power.Lift): Float? =
        Competition.bestE1rm(0f, logs.filter { it.exerciseName == lift.title }.map { Competition.LiftSet(it.weightKg, it.reps, it.rir) })

    /**
     * Планы движений тренировки. [lifts] — движения (null — как у следующей тренировки),
     * [exclude] — идущая тренировка (её подходы не учитываются).
     */
    suspend fun powerPlans(phase: PeakPhase, lifts: List<ru.streetlift.tracker.domain.Power.Lift>? = null, exclude: Long? = null): List<PowerItem> {
        val s = getSettings()
        val kind = s.power ?: return emptyList()
        if (phase == PeakPhase.NONE) return emptyList()
        val logs = powerLogs(s, exclude)
        val list = lifts ?: ru.streetlift.tracker.domain.Power.liftsFor(kind, logs.map { it.sessionId }.distinct().size)
        val refs = s.powerRefMap
        return list.mapNotNull { lift ->
            val own = logs.filter { it.exerciseName == lift.title }
            val k = own.map { it.sessionId }.distinct().size
            val m = if (k == 0) null else powerE1rm(own, lift)
            val plan = ru.streetlift.tracker.domain.Power.plan(kind, lift, k, m, refs[lift], phase) ?: return@mapNotNull null
            PowerItem(lift, plan, ru.streetlift.tracker.domain.Power.label(kind, lift, k, m != null, phase))
        }
    }

    /** Оценка по движению: максимум на 1 раз сейчас и прогноз к старту (осторожный, средний, смелый). */
    data class PowerEstimate(val lift: ru.streetlift.tracker.domain.Power.Lift, val now: Float?, val forecast: Triple<Float, Float, Float>?)

    /**
     * Оценка движений: по подходам подготовки, иначе по подходам за 8 недель, иначе по ориентиру [refs].
     * Прогноз — по тренду за 12 недель (если данных хватает).
     */
    suspend fun powerEstimate(
        kind: ru.streetlift.tracker.domain.Power.Kind,
        refs: Map<ru.streetlift.tracker.domain.Power.Lift, ru.streetlift.tracker.domain.Power.Ref>,
        target: Long?,
    ): List<PowerEstimate> {
        val s = getSettings()
        val logs = if (s.power == kind) powerLogs(s, null) else emptyList()
        val recent = liftSets(kind.lifts.map { it.title }.toSet())
        return kind.lifts.map { lift ->
            val m = powerE1rm(logs, lift)
                ?: Competition.bestE1rm(0f, recent[lift.title].orEmpty())
                ?: refs[lift]?.e1rm
            val f = target?.let { forecast(lift.title, null, it, 0f) }?.let { r ->
                Triple(
                    ru.streetlift.tracker.domain.Power.oneRm(lift, r.low.toFloat()),
                    ru.streetlift.tracker.domain.Power.oneRm(lift, r.mid.toFloat()),
                    ru.streetlift.tracker.domain.Power.oneRm(lift, r.high.toFloat()),
                )
            }
            PowerEstimate(lift, m?.let { ru.streetlift.tracker.domain.Power.oneRm(lift, it) }, f)
        }
    }

    /** Выход на пик в пауэрлифтинге: дата, движение или сумма, ориентиры, свой вес (для весовой категории). */
    suspend fun setPowerPeak(
        epochDay: Long,
        kind: ru.streetlift.tracker.domain.Power.Kind,
        refs: Map<ru.streetlift.tracker.domain.Power.Lift, ru.streetlift.tracker.domain.Power.Ref>,
        bodyWeightKg: Float?,
    ) {
        val cur = getSettings()
        val span = if (cur.peakEpochDay == epochDay && cur.peakSpanDays != null) cur.peakSpanDays
        else (epochDay - today()).toInt().coerceIn(Peaking.MIN_SPAN, Peaking.FULL_SPAN)
        // То же движение и та же дата — калибровка и история подготовки сохраняются
        val same = cur.power == kind && cur.peakEpochDay == epochDay
        settingsDao.upsert(
            cur.copy(
                peakEpochDay = epochDay, peakSpanDays = span, peakExerciseIds = "",
                bodyWeightKg = bodyWeightKg ?: cur.bodyWeightKg,
                peakMode = SettingsEntity.PEAK_POWER, compDiscipline = null, compPlan = "",
                powerKind = kind.name, powerRefs = ru.streetlift.tracker.domain.Power.encodeRefs(refs),
                // Подготовка начинается за span дней до старта (раньше — обычная программа)
                powerSince = if (same && cur.powerSince != null) cur.powerSince else epochDay - span,
                runDistM = null, runGoalSec = null, runPerWeek = null, runStart = null, runRace = null, runBaseKm = null,
            ),
        )
    }

    // ---------------- Прогноз в силовых ----------------

    suspend fun setBodyWeight(kg: Float?) {
        settingsDao.upsert(getSettings().copy(bodyWeightKg = kg))
    }

    /** Оценочные максимумы полной нагрузки по подходам упражнения (стадия — если задана) за 12 недель. */
    private suspend fun e1rmPoints(name: String, stage: String?, bodyWeight: Float): List<ru.streetlift.tracker.domain.Forecast.Pt> {
        val since = System.currentTimeMillis() - ru.streetlift.tracker.domain.Forecast.WINDOW_DAYS * 86_400_000L
        val finished = sessionDao.getAllSessions().filter { it.finishedAt != null }.map { it.id }.toSet()
        val zone = java.time.ZoneId.systemDefault()
        return sessionDao.getAllSets()
            .filter { it.sessionId in finished && it.exerciseName == name && it.loggedAt >= since && !it.isSeconds && it.reps > 0 }
            .filter { stage == null || it.leverageStage == stage }
            .map {
                ru.streetlift.tracker.domain.Forecast.Pt(
                    java.time.Instant.ofEpochMilli(it.loggedAt).atZone(zone).toLocalDate().toEpochDay(),
                    ru.streetlift.tracker.domain.Competition.e1rm(bodyWeight, ru.streetlift.tracker.domain.Competition.LiftSet(it.weightKg, it.reps, it.rir)).toDouble(),
                )
            }
    }

    /** Прогноз максимума полной нагрузки к дате (null — мало данных или дальше года). */
    suspend fun forecast(name: String, stage: String?, target: Long, bodyWeight: Float): ru.streetlift.tracker.domain.Forecast.Result? =
        ru.streetlift.tracker.domain.Forecast.of(e1rmPoints(name, stage, bodyWeight), today(), target)

    /** Прогноз результата в соревновательной дисциплине к дате: (осторожный, средний, смелый). */
    suspend fun competitionForecast(d: ru.streetlift.tracker.domain.Discipline, bodyWeight: Float, target: Long): Triple<Float, Float, Float>? {
        val per = d.lifts.mapIndexed { i, lift ->
            val f = forecast(lift.exerciseName, null, target, bodyWeight) ?: return null
            val w = d.weights.getOrNull(i) ?: 0f
            fun res(e: Double): Float = if (d.kind == ru.streetlift.tracker.domain.CompKind.MAX) {
                ru.streetlift.tracker.domain.Competition.maxAdded(bodyWeight, e.toFloat())
            } else {
                (ru.streetlift.tracker.domain.Competition.repsAt(bodyWeight, w, e.toFloat(), emptyList()) ?: 0).toFloat()
            }
            Triple(res(f.low), res(f.mid), res(f.high))
        }
        return Triple(per.sumOf { it.first.toDouble() }.toFloat(), per.sumOf { it.second.toDouble() }.toFloat(), per.sumOf { it.third.toDouble() }.toFloat())
    }

    // ---------------- Бег: подготовка к забегу ----------------

    /** Пробежки для плана: день, дистанция, лучшие отрезки. */
    val runData: Flow<List<ru.streetlift.tracker.domain.RunPlan.RunData>> =
        statsDao.observeRuns().map { list -> list.mapNotNull(::toRunData) }.flowOn(kotlinx.coroutines.Dispatchers.Default)

    private fun toRunData(r: ru.streetlift.tracker.data.db.RunEntity): ru.streetlift.tracker.domain.RunPlan.RunData? {
        val tr = runCatching {
            ru.streetlift.tracker.domain.RunStats.track(ru.streetlift.tracker.run.RunTracker.toStats(ru.streetlift.tracker.run.RunTracker.decode(r.route)))
        }.getOrNull() ?: return null
        if (tr.size < 2) return null
        val day = java.time.Instant.ofEpochMilli(r.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val efforts = ru.streetlift.tracker.domain.RunPlan.EFFORT_WINDOWS.mapNotNull { w ->
            ru.streetlift.tracker.domain.RunStats.best(tr, w.toDouble())?.let { w to it.first }
        }.toMap()
        return ru.streetlift.tracker.domain.RunPlan.RunData(day, tr.last().d, efforts)
    }

    suspend fun runDataNow(): List<ru.streetlift.tracker.domain.RunPlan.RunData> = statsDao.getRuns().mapNotNull(::toRunData)

    /** Начать подготовку к забегу: силовые уходят в поддержку, другие виды пика сбрасываются. */
    suspend fun setRunPlan(dist: ru.streetlift.tracker.domain.RunPlan.Dist, race: Long, goalSec: Int?, perWeek: Int) {
        val runs = runDataNow()
        settingsDao.upsert(
            getSettings().copy(
                peakEpochDay = null, peakExerciseIds = "", peakSpanDays = null,
                peakMode = SettingsEntity.PEAK_ENDURANCE, compDiscipline = null, compPlan = "",
                powerKind = null, powerRefs = "", powerSince = null,
                runDistM = dist.m, runGoalSec = goalSec, runPerWeek = perWeek, runStart = today(), runRace = race,
                runBaseKm = ru.streetlift.tracker.domain.RunPlan.recentWeeklyKm(runs, today()).toFloat(),
            ),
        )
    }

    /**
     * Проверка плана бега (при открытии приложения): после старта — подготовка окончена;
     * пропущенная пробежка — план перестраивается с сегодняшнего дня по текущему объёму.
     */
    suspend fun checkRunPlan() {
        val s = getSettings()
        if (!s.endurance) return
        val race = s.runRace ?: return
        if (today() > race) {
            clearPeak()
            return
        }
        val runs = runDataNow()
        val missed = s.runItems().any { it.epochDay < today() && !ru.streetlift.tracker.domain.RunPlan.isDone(it, runs) }
        if (missed) {
            settingsDao.upsert(
                s.copy(runStart = today(), runBaseKm = ru.streetlift.tracker.domain.RunPlan.recentWeeklyKm(runs, today()).toFloat()),
            )
        }
    }

    /** Обновить снимок оценок соревновательного пика (после тренировки). */
    suspend fun refreshCompetitionPlan() {
        val s = getSettings()
        val d = s.discipline ?: return
        settingsDao.upsert(s.copy(compPlan = competitionSnapshot(d, s.bodyWeightKg)))
    }

    /**
     * На следующий день после старта подводка выключается: мезоцикл с круга 1,
     * пиковые упражнения — на 1 круг в калибровку (новая база с учётом выросшей формы).
     */
    suspend fun checkPeakExpired() = db.withTransaction {
        val s = getSettings()
        val d = s.peakEpochDay ?: return@withTransaction
        if (today() <= d) return@withTransaction
        val ids = s.peakIds
        // После старта — новый мезоцикл у всех, пиковые упражнения уходят на калибровку
        val recalibrate = programDao.getAllExercises().filterNot { it.mode.paused }.map {
            if (it.id in ids) it.withState(ProgressionEngine.onStageChanged(it.toState())).copy(strengthPlan = null, deloadSessions = 0, skipPlannedDeload = null)
            else it.copy(deloadSessions = 0, skipPlannedDeload = null)
        }
        if (recalibrate.isNotEmpty()) {
            programDao.updateExercises(recalibrate)
            syncShared(recalibrate)
        }
        settingsDao.upsert(
            s.copy(
                peakEpochDay = null, peakExerciseIds = "", peakSpanDays = null, cycleInMeso = 1, deloadOverride = DeloadOverride.AUTO,
                mesoIndex = s.mesoIndex + 1, peakMode = SettingsEntity.PEAK_RECORDS, compDiscipline = null, compPlan = "",
                powerKind = null, powerRefs = "", powerSince = null,
            ),
        )
    }

    suspend fun logSet(set: SetLogEntity) {
        sessionDao.insertSet(set)
    }

    suspend fun deleteSet(set: SetLogEntity) = editLog(set, delete = true)
    suspend fun updateSet(set: SetLogEntity) = editLog(set, delete = false)

    private suspend fun editLog(set: SetLogEntity, delete: Boolean): String? = db.withTransaction {
        val session = sessionDao.getSession(set.sessionId) ?: return@withTransaction null
        val before = if (session.finishedAt != null) sessionDao.getSets(session.id) else emptyList()
        if (delete) sessionDao.deleteSet(set) else sessionDao.updateSet(set)
        if (session.finishedAt != null) {
            val result = replayExercise(session, set.exerciseId, before)
            refreshCompetitionPlan()
            result
        } else null
    }

    // Импорт пересоздаёт упражнения. В старых снимках остались номера из прежней базы.
    // День обязателен: одно и то же название может встречаться в нескольких днях.
    private fun RollbackData.linkToDay(dayId: Long?, program: List<ExerciseEntity>): RollbackData {
        val day = program.filter { it.dayId == dayId }
        return copy(exercises = exercises.map { old ->
            val name = DefaultTemplate.renamed[old.name] ?: old.name
            val match = day.firstOrNull { it.id == old.id && it.name == name }
                ?: day.singleOrNull { it.name == name }
            if (match == null) old else old.copy(id = match.id, dayId = match.dayId, name = match.name)
        })
    }

    /** Два расчёта по снимкам позволяют отличить ручные изменения плана от автоматической прогрессии. */
    private suspend fun replayExercise(edited: SessionEntity, id: Long?, before: List<SetLogEntity>): String {
        val missing = "Запись сохранена. Нет исходного плана для пересчёта"
        val manualPlan = "Запись сохранена. План менялся вручную или был сброшен"
        if (id == null || edited.rollback == null) return missing
        val program = programDao.getAllExercises()
        val linked = program.singleOrNull { it.id == id } ?: return missing
        // В старых импортах обе копии задней дельты получали один ID.
        val exercise = program.singleOrNull { it.dayId == edited.dayId && it.name == linked.name } ?: linked
        fun List<SetLogEntity>.linkedTo(dayId: Long?): List<SetLogEntity> {
            if (exercise.shareKey == null) return this
            val local = program.singleOrNull { it.dayId == dayId && it.shareKey == exercise.shareKey } ?: return this
            return map { if (it.exerciseName == local.name) it.copy(exerciseId = local.id) else it }
        }
        val finished = sessionDao.getAllSessions().filter { it.finishedAt != null }.sortedBy { it.finishedAt }
        val start = finished.indexOfFirst { it.id == edited.id }
        if (start < 0) return missing
        var expected: ExerciseEntity? = null
        var revised: ExerciseEntity? = null
        var legacy = emptyList<ExerciseEntity>()
        val allLogs = sessionDao.getAllSets().groupBy { it.sessionId }
        val manual = statsDao.getManual()
        val entries = recordEntries(finished.flatMap { allLogs[it.id].orEmpty() }, manual)
        val prior = finished.take(start).mapTo(mutableSetOf()) { it.id }
        val pending = mutableListOf<SessionEntity>()
        for (session in finished.drop(start)) {
            prior.add(session.id)
            val logs = allLogs[session.id].orEmpty().linkedTo(session.dayId).sortedBy { it.loggedAt }
            val snap = session.rollback?.let { runCatching { BackupJson.decodeRollback(it) }.getOrNull() }?.linkToDay(session.dayId, program)
            if (snap == null) {
                if (logs.any { it.exerciseId == id || it.exerciseName == expected?.name }) return missing
                continue
            }
            val old = snap.exercises.firstOrNull {
                (it.id == exercise.id && it.dayId == exercise.dayId && it.name == exercise.name) ||
                    (it.shareKey != null && it.shareKey == expected?.shareKey)
            } ?: if (session.id == edited.id) return missing else continue
            if (expected?.let { !old.sameProgress(it) } == true && legacy.none { old.sameProgress(it) }) return manualPlan
            val input = revised?.let { old.takeProgress(it) } ?: old
            if (!old.activeInSlot(session.effectiveAltSlot)) {
                // Обновляем только снимок для отката, без повторного начисления нагрузки.
                if (input != old) pending.add(session.copy(rollback = BackupJson.encodeRollback(
                    snap.copy(exercises = snap.exercises.map { if (it == old) input else it }),
                )))
                continue
            }
            val originalLogs = if (session.id == edited.id) before.linkedTo(session.dayId) else logs
            val messages = mutableListOf<String>()
            val original = progress(session, snap.settings, listOf(old.restoreBest(session.finishedAt!!)), originalLogs, mutableListOf()).singleOrNull()
            legacy = listOf(ReserveRule.UNIFORM, ReserveRule.BY_SET, ReserveRule.FINAL_FAILURE, ReserveRule.LINEAR, ReserveRule.ADAPTIVE, ReserveRule.SET_LOAD_127).map { rule ->
                progress(session, snap.settings, listOf(old), originalLogs, mutableListOf(), rule, legacyDecline = true).singleOrNull() ?: old
            }
            legacy = legacy + (progress(session, snap.settings, listOf(old), originalLogs,
                mutableListOf(), legacyDecline = true).singleOrNull() ?: old)
            if (old.isJump) {
                legacy = legacy + listOf(Jumps.Rule.WEIGHTS_123, Jumps.Rule.HEIGHT_124).map { jumpRule ->
                    progress(session, snap.settings, listOf(old), originalLogs, mutableListOf(),
                        jumpRule = jumpRule).singleOrNull() ?: old
                }
            }
            val output = progress(session, snap.settings, listOf(input.restoreBest(session.finishedAt!!)), logs, messages).singleOrNull()
            val summary = session.summary.lines().filterNot { it.startsWith("Рекорд:") }.map {
                if (it.startsWith("• ${old.name}: ")) messages.firstOrNull() ?: it else it
            }.toMutableList()
            val day = java.time.Instant.ofEpochMilli(session.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
            val available = entries.filter { if (it.sessionId == null) it.epochDay <= day else it.sessionId in prior }
            ru.streetlift.tracker.domain.Records.newRecords(available, session.id).forEach { summary += recordLine(it) }
            val rollback = if (input == old) session.rollback else BackupJson.encodeRollback(
                snap.copy(exercises = snap.exercises.map { if (it.id == old.id) input else it }),
            )
            pending.add(session.copy(summary = summary.joinToString("\n"), rollback = rollback))
            expected = original ?: old
            revised = output ?: input
        }
        val last = expected ?: return missing
        val next = revised ?: return missing
        val current = program.firstOrNull { it.id == last.id } ?: return missing
        val unchanged = current.sameProgress(next)
        if (!unchanged) {
            if (!current.sameProgress(last) && legacy.none { current.sameProgress(it) }) return manualPlan
            val changed = current.takeProgress(next)
            programDao.updateExercise(changed)
            syncShared(listOf(changed))
        }
        pending.forEach { sessionDao.updateSession(it) }
        val prefix = if (unchanged) "План без изменений" else "План обновлён"
        return if (next.isJump) next.jumpState?.let { "$prefix · ${ru.streetlift.tracker.domain.Jumps.describe(it)}" } ?: prefix
        else next.forDay(edited.dayName).let { plan ->
            "$prefix · ${Fmt.weight(plan.weightKg)} · ${plan.plannedSets} × ${plan.targetReps}${if (plan.isSeconds) " с" else ""}"
        }
    }

    private fun ExerciseEntity.sameProgress(other: ExerciseEntity): Boolean =
        toState() == other.toState() && strengthPlan == other.strengthPlan && leverageStage == other.leverageStage &&
            jumpState == other.jumpState && deloadSessions == other.deloadSessions &&
            skipPlannedDeload == other.skipPlannedDeload

    private fun ExerciseEntity.takeProgress(other: ExerciseEntity): ExerciseEntity {
        val base = withState(other.toState()).copy(
            strengthPlan = other.strengthPlan, leverageStage = other.leverageStage, deloadSessions = other.deloadSessions,
            skipPlannedDeload = other.skipPlannedDeload,
        )
        return if (isJump && other.jumpState != null) base.withJump(other.jumpState!!).copy(mode = other.mode)
        else if (isJump) base.copy(heightCm = null) else base
    }

    suspend fun discardSession(sessionId: Long) = sessionDao.deleteSession(sessionId)

    /**
     * Удаление из истории. Если это последняя завершённая тренировка — откатываем её последствия:
     * позицию в цикле, круг, разгрузку и план упражнений. Возвращает true, если откат выполнен.
     */
    suspend fun deleteSession(sessionId: Long): Boolean = db.withTransaction {
        val session = sessionDao.getSession(sessionId) ?: return@withTransaction false
        val latest = sessionDao.getAllSessions().filter { it.finishedAt != null }.maxByOrNull { it.finishedAt ?: 0L }
        var rolledBack = false
        val snap = session.rollback?.let { runCatching { BackupJson.decodeRollback(it) }.getOrNull() }
        if (latest?.id == session.id && snap != null) {
            val cur = getSettings()
            settingsDao.upsert(
                cur.copy(
                    currentDayIndex = snap.settings.currentDayIndex,
                    cycleInMeso = snap.settings.cycleInMeso,
                    completedRounds = snap.settings.completedRounds,
                    mesoIndex = snap.settings.mesoIndex,
                    manualDay = snap.settings.manualDay,
                    deloadOverride = snap.settings.deloadOverride,
                    nextWorkoutEpochDay = snap.settings.nextWorkoutEpochDay,
                    undoDayIndex = null, undoCycleInMeso = null, undoCompletedRounds = null,
                    undoOverride = null, undoNextEpochDay = null,
                ),
            )
            val now = programDao.getAllExercises().associateBy { it.id }
            val restored = snap.linkToDay(session.dayId, now.values.toList()).exercises.mapNotNull { old ->
                now[old.id]?.takeIf { it.dayId == old.dayId && it.name == old.name && !old.mode.paused && !it.mode.paused }?.takeProgress(old)
            }
            if (restored.isNotEmpty()) {
                programDao.updateExercises(restored)
                syncShared(restored)
            }
            // Цикл вернулся к состоянию до тренировки — пропуски после неё уже не действуют
            sessionDao.deleteSkipsAfter(session.startedAt)
            rolledBack = true
        }
        sessionDao.deleteSession(sessionId)
        rolledBack
    }

    /** Id последней завершённой тренировки, которую можно откатить. */
    val rollbackableSessionId: Flow<Long?> = sessionDao.observeLastFinished().map { s -> s?.takeIf { it.rollback != null }?.id }

    private fun recordLine(r: ru.streetlift.tracker.domain.Records.Entry) =
        "Рекорд: ${r.name}${r.stage?.let { " ($it)" } ?: ""} — ${if (r.isHeight) "${r.value} см · ${Fmt.weight(r.weight)}" else "${Fmt.weight(r.weight)} × ${r.value}${if (r.isSeconds) " с" else ""}"}"

    private fun ExerciseEntity.results(logs: List<SetLogEntity>, liveWeights: Boolean): List<SetResult> {
        if (!unilateral) return logs.map { SetResult(it.weightKg, it.reps, it.rir) }
        // Односторонние упражнения оцениваем по слабой стороне.
        return logs.groupBy { it.setIndex }.toSortedMap().values.mapNotNull { pair ->
            if (liveWeights && (!pair.any { it.side == "L" } || !pair.any { it.side == "R" })) null
            else SetResult(if (liveWeights) pair.minOf { it.weightKg } else pair.first().weightKg,
                pair.minOf { it.reps }, pair.minOf { it.rir })
        }
    }

    // Старые планы хранили только среднее. Восстанавливаем максимум при первом сравнении,
    // а прежний одиночный спад оставляем только если оба показателя действительно снизились.
    private suspend fun ExerciseEntity.restoreBest(before: Long): ExerciseEntity {
        val average = lastScore ?: return this
        val kg = lastScoreWeight ?: return this
        if (lastBestScore != null) return this
        val history = sessionDao.previousPerformances(name, before).groupBy { it.sessionId }.values.map { logs ->
            results(logs.filter {
                (it.exerciseId == id || shareKey != null) && !it.isCalibration && !it.isDeload &&
                    it.leverageStage == leverageStage && (!isJump || it.heightCm == heightCm)
            }, true).filter { it.weightKg == kg }
        }
        val last = history.firstOrNull().orEmpty()
        if (last.isEmpty() || ProgressionEngine.score(last) != average) return this
        val best = last.maxOf { it.reps + it.rir }
        val prev = history.getOrNull(1).orEmpty()
        val confirmed = declineStreak == 1 && prev.isNotEmpty() &&
            average < ProgressionEngine.score(prev) && best < prev.maxOf { it.reps + it.rir }
        return copy(lastBestScore = best, declineStreak = if (confirmed) 1 else 0)
    }

    private fun progress(
        session: SessionEntity, s: SettingsEntity, exercises: List<ExerciseEntity>,
        logs: List<SetLogEntity>, lines: MutableList<String>, reserveRule: ReserveRule = ReserveRule.SET_LOAD,
        legacyDecline: Boolean = false,
        jumpRule: Jumps.Rule = if (reserveRule == ReserveRule.SET_LOAD_127) Jumps.Rule.HEIGHT_127 else Jumps.Rule.CURRENT,
    ): List<ExerciseEntity> {
        if (session.peakPhase != null || s.endurance) return emptyList()
        return exercises.filter { it.activeInSlot(session.effectiveAltSlot) }.map { stored ->
            val ex = stored.forDay(session.dayName)
            val exLogs = logs.filter { it.exerciseId == ex.id }.filter {
                ex.mode == ExerciseMode.CALIBRATION || ex.stageGroup == null || it.leverageStage == null ||
                    it.leverageStage == ex.leverageStage
            }
            // Своя плановая разгрузка упражнения (или общая принудительная) либо аварийная
            val planned = ex.plannedDeload(s.deloadEvery, session.isDeload)
            // Плохое самочувствие — тренировка как разгрузка: веса и прогрессия не меняются
            val wasDeload = planned || ex.emergencyDeloadNext || session.readiness == READINESS_BAD
            val liveWeights = reserveRule.liveWeights
            val accelerate = (liveWeights || reserveRule == ReserveRule.ADAPTIVE) && !wasDeload &&
                !session.afterPause && session.readiness != READINESS_MID &&
                exLogs.size == logs.count { it.exerciseId == ex.id } &&
                (!ex.unilateral || exLogs.groupBy { it.setIndex }.values.all { pair ->
                    pair.map { it.side }.toSet().containsAll(listOf("L", "R")) &&
                        pair.all { it.weightKg == pair.first().weightKg }
                })
            if (ex.isJump) {
                // Прыжки: высота, вес и прыжки по своим правилам
                val jl = exLogs.map { ru.streetlift.tracker.domain.Jumps.Log(it.heightCm ?: 0, it.weightKg, it.reps) }
                val st = ex.jumpState?.let {
                    if (liveWeights && jumpRule != Jumps.Rule.WEIGHTS_123 && jl.isNotEmpty()) it.forPlan() else it
                }
                val (newState, msg) = if (liveWeights && jl.isNotEmpty()) {
                    Jumps.byWeight(st, jl, st == null || ex.mode == ExerciseMode.CALIBRATION,
                        wasDeload, accelerate, jumpRule).let { it.state to it.message }
                } else if (st == null || ex.mode == ExerciseMode.CALIBRATION) {
                    if (jl.isEmpty()) st to "прыжков нет — калибровка на следующей"
                    else ru.streetlift.tracker.domain.Jumps.fromCalibration(jl, st, accelerate).let { it to "калибровка → ${ru.streetlift.tracker.domain.Jumps.describe(it)}" }
                } else ru.streetlift.tracker.domain.Jumps.next(st, jl, wasDeload, accelerate).let { it.state to it.message }
                var updated = newState?.let { ex.withJump(it) } ?: ex
                val worked = exLogs.isNotEmpty() && ex.mode.working
                val track = reserveRule == ReserveRule.SET_LOAD && jumpRule == Jumps.Rule.CURRENT && jl.isNotEmpty()
                if (track) {
                    // Сравниваем прыжки только на той же высоте, в том же коридоре и с тем же весом.
                    val samePlan = worked && !wasDeload && st != null && newState != null &&
                        st.heightCm == newState.heightCm && st.range == newState.range && st.weightKg == newState.weightKg
                    val atWork = if (samePlan) exLogs.filter {
                        it.heightCm == updated.heightCm && it.weightKg == updated.weightKg
                    } else emptyList()
                    val score = if (atWork.isEmpty()) null else ProgressionEngine.score(
                        atWork.map { SetResult(it.weightKg, it.reps, it.rir) }
                    )
                    val best = if (legacyDecline) null else atWork.maxOfOrNull { it.reps + it.rir }
                    val streak = if (samePlan) ProgressionEngine.declineCount(ex.toState(), updated.weightKg,
                        score, best, (jl.size < Jumps.SETS).takeIf { legacyDecline }) else 0
                    updated = updated.copy(lastScore = score, lastBestScore = best, lastScoreWeight = score?.let { updated.weightKg },
                        declineStreak = if (streak >= 2) 0 else streak, emergencyDeloadNext = streak >= 2)
                }
                val action = when {
                    newState == null || jl.isEmpty() -> "Держим"
                    st == null -> "Начинаем рабочие подходы"
                    updated.emergencyDeloadNext -> "Разгрузка"
                    newState.heightCm > st.heightCm -> "Увеличиваем высоту"
                    newState.heightCm < st.heightCm -> "Уменьшаем высоту"
                    newState.weightKg > st.weightKg -> "Увеличиваем вес"
                    newState.weightKg < st.weightKg -> "Уменьшаем вес"
                    newState.reps > st.reps -> "Увеличиваем повторы"
                    newState.reps < st.reps -> "Уменьшаем повторы"
                    else -> "Держим"
                }
                val detail = if (track && updated.emergencyDeloadNext && newState != null) {
                    val (sets, reps, plan) = Jumps.plan(newState, true)
                    "два спада подряд → ${plan.heightCm} см без веса, $sets × $reps. Затем ${Jumps.describe(newState)}"
                } else msg
                lines += "• ${ex.name}: $action — $detail"
                var sessions = ex.deloadSessions
                if (worked) {
                    sessions += 1
                    if (s.deloadEvery > 0 && sessions >= s.deloadEvery || session.isDeload || (track && ex.emergencyDeloadNext)) sessions = 0
                }
                return@map updated.copy(deloadSessions = sessions, skipPlannedDeload = if (sessions == 0) null else ex.skipPlannedDeload)
            }
            // Среднее самочувствие — подходов было на 1 меньше по плану, это не «спад»
            val engineState = if (session.readiness == READINESS_MID && ex.mode.working && !wasDeload) {
                ex.toState().let { it.copy(plannedSets = (it.plannedSets - 1).coerceAtLeast(1)) }
            } else ex.toState()
            val result = ProgressionEngine.computeNext(
                ex.toConfig(),
                engineState,
                ex.results(exLogs, liveWeights),
                wasDeload,
                stageCeilingEligible = if (accelerate && ex.mode == ExerciseMode.CALIBRATION && exLogs.isNotEmpty())
                    ex.copy(weightKg = exLogs.last().weightKg, leverageStage = exLogs.last().leverageStage ?: ex.leverageStage).stageCeilingEligible
                else ex.stageCeilingEligible,
                reserveRule = reserveRule,
                legacyDecline = legacyDecline,
                allowAcceleration = accelerate,
            )
            lines += "• ${ex.name}: ${result.actionLabel()} — ${result.message}"
            // Счётчик разгрузки упражнения: калибровка не считается
            val worked = exLogs.isNotEmpty() && ex.mode.working
            var sessions = ex.deloadSessions
            var skip = ex.skipPlannedDeload
            if (worked) {
                sessions += 1
                val mesoEnd = s.deloadEvery > 0 && sessions >= s.deloadEvery * ex.sessionsPerCycle
                // Аварийная и общая разгрузка тоже дают отдых — мезоцикл упражнения начинается заново
                if (mesoEnd || ex.emergencyDeloadNext || session.isDeload) {
                    sessions = 0
                    skip = null
                }
            }
            val resultState = if (liveWeights && engineState.plannedSets != ex.plannedSets &&
                result.decision == ru.streetlift.tracker.domain.Decision.DECREASE_WEIGHT)
                result.state.copy(plannedSets = ex.plannedSets) else result.state
            val next = ex.withState(resultState).copy(deloadSessions = sessions, skipPlannedDeload = skip,
                mode = if (worked && ex.mode == ExerciseMode.RETURNED) ExerciseMode.ACTIVE else resultState.mode)
            // Калибровка фиксирует и стадию последнего рабочего подхода
            val calibrated = if (ex.mode == ExerciseMode.CALIBRATION && exLogs.isNotEmpty()) {
                val st = exLogs.last().leverageStage ?: ex.leverageStage
                next.copy(leverageStage = st, deloadSessions = if (st != ex.leverageStage) 0 else next.deloadSessions)
            } else next
            stored.storeVariant(calibrated)
        }
    }

    /**
     * Завершение тренировки: пересчёт плана каждого упражнения дня движком прогрессии,
     * сдвиг цикла и счётчика разгрузки. Возвращает текст итогов.
     */
    suspend fun finishSession(sessionId: Long): String = db.withTransaction {
        val session = sessionDao.getSession(sessionId) ?: return@withTransaction ""
        val logs = sessionDao.getSets(sessionId)
        val s = getSettings()
        val days = programDao.getDays()
        val exercises = session.dayId?.let { programDao.getExercisesForDay(it) } ?: emptyList()
        val rollback = runCatching { BackupJson.encodeRollback(RollbackData(s, exercises)) }.getOrNull()

        val lines = mutableListOf<String>()
        val peak = session.peakPhase?.let { runCatching { PeakPhase.valueOf(it) }.getOrNull() }
        if (peak != null) lines += "Выход на пик (${peak.title}) — рабочий план не меняется, результаты в истории."
        // Через цикл (пистолетики / прыжки): не участвовавшее в этой тренировке упражнение не трогаем
        if (s.endurance) lines += "Подготовка к забегу — силовые в поддержке, рабочий план не меняется."
        when (session.readiness) {
            READINESS_MID -> lines += "Самочувствие среднее — объём был меньше, это не считается спадом."
            READINESS_BAD -> lines += "Самочувствие плохое — тренировка прошла как разгрузка, веса не меняются."
        }
        val updated = progress(session, s, exercises.map { it.restoreBest(Long.MAX_VALUE) }, logs, lines)
        if (updated.isNotEmpty()) {
            programDao.updateExercises(updated)
            syncShared(updated)
        }

        val dayIndex = days.indexOfFirst { it.id == session.dayId }.takeIf { it >= 0 } ?: s.currentDayIndex
        val adv = ProgressionEngine.advanceCycle(
            CycleState(s.currentDayIndex, s.cycleInMeso, s.completedRounds, s.deloadOverride),
            dayIndex, days.size, s.deloadEvery,
        )
        if (adv.roundCompleted) {
            lines += "${ru.streetlift.tracker.domain.Priority.cycleLabel(s.priority, s.cycleInMeso, s.deloadEvery)} завершён." +
                if (adv.state.cycleInMeso == 1) " Начинается мезоцикл ${ru.streetlift.tracker.domain.Priority.forMeso(s.mesoIndex + 1).genitive}." else ""
        }
        settingsDao.upsert(
            s.withoutUndo().copy(
                currentDayIndex = adv.state.dayIndex,
                cycleInMeso = adv.state.cycleInMeso,
                completedRounds = adv.state.completedRounds,
                mesoIndex = if (adv.roundCompleted && adv.state.cycleInMeso == 1) s.mesoIndex + 1 else s.mesoIndex,
                deloadOverride = adv.state.override,
                nextWorkoutEpochDay = today() + 2, // через день отдыха
                manualDay = false,
            ),
        )
        // Новые рекорды при весе (лучший подход выше прежнего)
        runCatching {
            val finishedIds = sessionDao.getAllSessions().filter { it.finishedAt != null || it.id == sessionId }.map { it.id }.toSet()
            val entries = recordEntries(sessionDao.getAllSets().filter { it.sessionId in finishedIds }, statsDao.getManual())
            ru.streetlift.tracker.domain.Records.newRecords(entries, sessionId).forEach { r ->
                lines += recordLine(r)
            }
        }
        val summary = lines.joinToString("\n")
        sessionDao.updateSession(session.copy(finishedAt = System.currentTimeMillis(), summary = summary, rollback = rollback))
        // Соревнования: оценка обновляется после каждой тренировки — план пика по свежим данным
        runCatching { refreshCompetitionPlan() }
        summary
    }

    // ---------------- Управление циклом ----------------

    /** Пропуск дня: план не меняется, цикл сдвигается. Первый пропуск запоминает состояние для отмены. */
    suspend fun skipDay() = db.withTransaction {
        val s0 = getSettings()
        val days = programDao.getDays()
        if (days.isEmpty()) return@withTransaction
        val s = if (s0.canUndoSkip) s0 else s0.copy(
            undoDayIndex = s0.currentDayIndex,
            undoCycleInMeso = s0.cycleInMeso,
            undoCompletedRounds = s0.completedRounds,
            undoOverride = s0.deloadOverride.name,
            undoNextEpochDay = s0.nextWorkoutEpochDay,
        )
        // Пропускается показанный день (на пике он может быть выбран не по порядку)
        val shown = plannedDayIndex(s0, days, programDao.getAllExercises(), sessionDao.getAllSessions(), today())
        // Запись пропуска со снимком плана дня — для «Предыдущего цикла» и истории
        days.getOrNull(shown)?.let { day ->
            val round = s0.completedRounds + 1
            val last = sessionDao.getLastAlt()
            sessionDao.insertSkip(
                ru.streetlift.tracker.data.db.SkipEntity(
                    dayId = day.id,
                    dayName = if (Peaking.phaseOn(s0.peakEpochDay, today(), s0.peakSpanDays) == PeakPhase.NONE) day.upcoming(sessionDao.getAllSessions()).name else day.name,
                    skippedAt = System.currentTimeMillis(),
                    roundNumber = round,
                    cycleInMeso = s0.cycleInMeso,
                    priority = s0.priority.name,
                    isDeload = ProgressionEngine.isGlobalDeload(s0.cycleInMeso, s0.deloadEvery, s0.deloadOverride),
                    altSlot = if (last != null && last.roundNumber == round) last.slot else ru.streetlift.tracker.data.db.nextAltSlot(last),
                    plan = runCatching { BackupJson.encodeRollback(RollbackData(s0, programDao.getExercisesForDay(day.id))) }.getOrNull(),
                ),
            )
        }
        val adv = ProgressionEngine.advanceCycle(
            CycleState(s.currentDayIndex, s.cycleInMeso, s.completedRounds, s.deloadOverride),
            shown, days.size, s.deloadEvery,
        )
        settingsDao.upsert(
            s.copy(
                manualDay = true,
                currentDayIndex = adv.state.dayIndex,
                cycleInMeso = adv.state.cycleInMeso,
                completedRounds = adv.state.completedRounds,
                mesoIndex = if (adv.roundCompleted && adv.state.cycleInMeso == 1) s.mesoIndex + 1 else s.mesoIndex,
                deloadOverride = adv.state.override,
                nextWorkoutEpochDay = null,
            ),
        )
    }

    /** Вернуть все пропуски с последней тренировки. */
    suspend fun undoSkip() {
        val s = getSettings()
        if (!s.canUndoSkip) return
        // Записи этих пропусков (после последней тренировки) — тоже убрать
        val lastDone = sessionDao.getAllSessions().mapNotNull { it.finishedAt }.maxOrNull() ?: 0L
        sessionDao.deleteSkipsAfter(lastDone)
        settingsDao.upsert(
            s.withoutUndo().copy(
                manualDay = false,
                currentDayIndex = s.undoDayIndex ?: s.currentDayIndex,
                cycleInMeso = s.undoCycleInMeso ?: s.cycleInMeso,
                completedRounds = s.undoCompletedRounds ?: s.completedRounds,
                deloadOverride = s.undoOverride?.let { runCatching { DeloadOverride.valueOf(it) }.getOrNull() } ?: s.deloadOverride,
                nextWorkoutEpochDay = s.undoNextEpochDay,
            ),
        )
    }

    private fun SettingsEntity.withoutUndo() = copy(
        undoDayIndex = null, undoCycleInMeso = null, undoCompletedRounds = null,
        undoOverride = null, undoNextEpochDay = null,
    )

    /** Вернуть следующую тренировку на день раньше (не раньше сегодня). */
    suspend fun prepone() {
        val s = getSettings()
        val next = s.nextWorkoutEpochDay ?: return
        val moved = next - 1
        settingsDao.upsert(s.copy(nextWorkoutEpochDay = if (moved <= today()) null else moved))
    }

    suspend fun selectDay(index: Int) {
        val s = getSettings()
        settingsDao.upsert(s.copy(currentDayIndex = index, manualDay = true))
    }

    /** Сдвинуть следующую тренировку на день позже. */
    suspend fun postpone() {
        val s = getSettings()
        val base = max(s.nextWorkoutEpochDay ?: today(), today())
        settingsDao.upsert(s.copy(nextWorkoutEpochDay = base + 1))
    }

    suspend fun postponeReminder(sentDay: Long) = db.withTransaction {
        val s = getSettings()
        if (sessionDao.getActive() != null) return@withTransaction
        val date = reminderTomorrow(sentDay, s.nextWorkoutEpochDay, today()) ?: return@withTransaction
        settingsDao.upsert(s.copy(nextWorkoutEpochDay = date))
    }

    suspend fun setDeload(want: Boolean) {
        val s = getSettings()
        // Общая разгрузка всего сразу; выключение — обратно к своим разгрузкам упражнений
        settingsDao.upsert(s.copy(deloadOverride = if (want) DeloadOverride.FORCE_ON else DeloadOverride.AUTO))
    }

    suspend fun setAutoStartTimer(enabled: Boolean) {
        val s = getSettings()
        settingsDao.upsert(s.copy(autoStartTimer = enabled))
    }

    // ---------------- Редактор ----------------

    suspend fun moveDay(dayId: Long, delta: Int) = db.withTransaction {
        val days = programDao.getDays().toMutableList()
        val i = days.indexOfFirst { it.id == dayId }
        val j = i + delta
        if (i < 0 || j !in days.indices) return@withTransaction
        val a = days[i]
        days[i] = days[j]
        days[j] = a
        programDao.updateDays(days.mapIndexed { idx, d -> d.copy(position = idx) })
    }

    suspend fun updateDay(day: DayEntity) = programDao.updateDay(day)

    suspend fun addExercise(dayId: Long) {
        val pos = programDao.getExercisesForDay(dayId).size
        programDao.insertExercise(
            ExerciseEntity(
                dayId = dayId, position = pos, name = "Новое упражнение", type = ExerciseType.ACCESSORY,
                minSets = 3, maxSets = 4, minReps = 8, maxReps = 12, targetRirMin = 1, targetRirMax = 2,
                weightStep = 2.5f, weightKg = 0f, plannedSets = 3, targetReps = 8,
            ),
        )
    }

    data class ReturnPlan(val days: Long?, val exercise: ExerciseEntity)

    suspend fun returnPlan(e: ExerciseEntity): ReturnPlan {
        val days = sessionDao.lastPerformance(e.name)?.let {
            val date = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            (today() - date.toEpochDay()).coerceAtLeast(0L)
        }
        // Четыре дня программы через день. Прыжки и пистолетики чередуются через цикл.
        val normalGap = if (e.altSlot != null) 16L else 14L
        val active = e.copy(mode = ExerciseMode.ACTIVE)
        val next = when {
            e.mode == ExerciseMode.PAUSED_CALIBRATION || (days != null && days > 28) ->
                active.withState(ProgressionEngine.onStageChanged(active.toState())).copy(
                    deloadSessions = 0, skipPlannedDeload = null)
            e.mode == ExerciseMode.PAUSED_RETURNED -> active.copy(mode = ExerciseMode.RETURNED)
            days == null || days <= normalGap -> active
            else -> {
                val kg = if (e.isJump) Jumps.lighter(e.weightKg) else e.loadScale.down(e.weightKg)
                active.copy(mode = ExerciseMode.RETURNED, weightKg = kg, declineStreak = 0, lastScore = null, lastBestScore = null, lastScoreWeight = null,
                    bestTotal = null, stallRounds = 0, roundsAtWeight = 0, ceilingStreak = 0, stageCeiling = false)
            }
        }
        val restored = when {
            !e.day3Main || e.strengthPlan == null || days == null || days <= normalGap -> next
            days > 28 -> next.copy(strengthPlan = null)
            else -> {
                val strength = active.forDay(DAY3_STRENGTH)
                if (strength.mode != ExerciseMode.ACTIVE) next
                else next.storeVariant(strength.copy(
                    mode = ExerciseMode.RETURNED, weightKg = strength.loadScale.down(strength.weightKg),
                    declineStreak = 0, lastScore = null, lastBestScore = null, lastScoreWeight = null,
                    bestTotal = null, stallRounds = 0, roundsAtWeight = 0, ceilingStreak = 0, stageCeiling = false,
                ))
            }
        }
        return ReturnPlan(days, restored)
    }

    suspend fun setPaused(id: Long, pause: Boolean) = db.withTransaction {
        val e = programDao.getExercise(id) ?: return@withTransaction
        if (e.mode.paused == pause || sessionDao.getActive() != null) return@withTransaction
        val next = if (pause) e.copy(mode = when (e.mode) {
            ExerciseMode.CALIBRATION -> ExerciseMode.PAUSED_CALIBRATION
            ExerciseMode.RETURNED -> ExerciseMode.PAUSED_RETURNED
            else -> ExerciseMode.PAUSED
        }) else returnPlan(e).exercise
        programDao.updateExercise(next)
        syncShared(listOf(next))
    }

    /** Сохранение из редактора: план подстраивается под новые диапазоны. */
    suspend fun saveExercise(e: ExerciseEntity) {
        val minSets = e.minSets.coerceIn(1, 20)
        val maxSets = e.maxSets.coerceIn(minSets, 20)
        val minReps = e.minReps.coerceIn(1, 100)
        val maxReps = e.maxReps.coerceIn(minReps, 100)
        val rirMin = e.targetRirMin.coerceIn(0, 5)
        val rirMax = e.targetRirMax.coerceIn(rirMin, 5)
        val fixed = e.copy(
            minSets = minSets, maxSets = maxSets, minReps = minReps, maxReps = maxReps,
            targetRirMin = rirMin, targetRirMax = rirMax,
            weightStep = if (e.weightStep > 0f) e.weightStep else 2.5f,
            weightKg = ProgressionEngine.roundWeight(e.weightKg),
            plannedSets = e.plannedSets.coerceIn(max(1, minSets - 1), maxSets),
            targetReps = if (e.isJump) e.jumpState?.forPlan()?.reps ?: e.targetReps
                else e.targetReps.coerceIn(minReps, maxReps),
        )
        val stored = programDao.getExercise(e.id)
        val old = if (e.day3Main && e.type == ExerciseType.HEAVY_LEVER) stored?.forDay(DAY3_STRENGTH) else stored
        // Вес изменён вручную — сравнение показателей начинаем заново
        var final = if (old != null && old.weightKg != fixed.weightKg) {
            fixed.copy(roundsAtWeight = 0, declineStreak = 0, lastScore = null, lastBestScore = null, lastScoreWeight = null)
        } else fixed
        if (old != null && fixed.isJump && old.heightCm != fixed.heightCm) {
            final = final.copy(declineStreak = 0, lastScore = null, lastBestScore = null, lastScoreWeight = null)
        }
        if (old != null && old.leverageStage != fixed.leverageStage) {
            final = changeStage(old, final, fixed.leverageStage)
        }
        programDao.updateExercise(stored?.storeVariant(final) ?: final)
        syncShared(listOf(final))
    }

    /** Смена стадии: старая уходит в архив, упражнение — на 1 круг в калибровку. */
    private suspend fun changeStage(old: ExerciseEntity, edited: ExerciseEntity, newStage: String?): ExerciseEntity {
        old.leverageStage?.let { oldStage ->
            programDao.insertArchive(
                StageArchiveEntity(
                    exerciseId = old.id,
                    exerciseName = old.name,
                    stage = oldStage,
                    newStage = newStage,
                    weightKg = old.weightKg,
                    plannedSets = old.plannedSets,
                    targetReps = old.targetReps,
                    roundsAtWeight = old.roundsAtWeight,
                    archivedAt = System.currentTimeMillis(),
                ),
            )
        }
        return edited.withState(ProgressionEngine.onStageChanged(edited.toState())).copy(deloadSessions = 0)
            .copy(leverageStage = newStage)
    }

    // ---------------- Первый запуск ----------------

    data class SetupDraft(val exerciseId: Long, val stage: String?, val weightKg: Float, val calibrate: Boolean, val heightCm: Int? = null)

    /** «Настройка стартовых параметров»: вес известен → ACTIVE, иначе → CALIBRATION. */
    suspend fun completeSetup(drafts: List<SetupDraft>) = db.withTransaction {
        val byId = programDao.getAllExercises().associateBy { it.id }
        val updated = drafts.mapNotNull { d ->
            val ex = byId[d.exerciseId] ?: return@mapNotNull null
            ex.copy(
                leverageStage = d.stage,
                weightKg = ProgressionEngine.roundWeight(d.weightKg),
                mode = if (d.calibrate) ExerciseMode.CALIBRATION else ExerciseMode.ACTIVE,
                plannedSets = ex.minSets,
                targetReps = ex.minReps,
                roundsAtWeight = 0,
                declineStreak = 0,
                emergencyDeloadNext = false,
                lastScore = null, lastBestScore = null, strengthPlan = null,
                lastScoreWeight = null,
                // Вес задан вручную — счёт плато с нуля
                bestTotal = null, stallRounds = 0, resetWeight = null, resetCount = 0, repShift = 0,
            ).let { if (it.isJump) it.copy(
                heightCm = d.heightCm?.let(ru.streetlift.tracker.domain.Jumps::snapHeight), weightKg = 0f, targetReps = 3, plateauCm = null,
                jumpBlock = 0, jumpBlockCm = null, jumpStep = 0, jumpRollback = false,
                jumpNextKg = null, jumpNextReps = null, jumpRetryKg = null,
            ) else it }
        }
        if (updated.isNotEmpty()) {
            programDao.updateExercises(updated)
            syncShared(updated)
        }
        settingsDao.upsert(getSettings().copy(setupDone = true))
    }

    suspend fun reopenSetup() {
        settingsDao.upsert(getSettings().copy(setupDone = false))
    }

    suspend fun deleteExercise(e: ExerciseEntity) = db.withTransaction {
        programDao.deleteExercise(e)
        val rest = programDao.getExercisesForDay(e.dayId)
        programDao.updateExercises(rest.mapIndexed { i, x -> x.copy(position = i) })
    }

    suspend fun moveExercise(e: ExerciseEntity, delta: Int) = db.withTransaction {
        val list = programDao.getExercisesForDay(e.dayId).toMutableList()
        val i = list.indexOfFirst { it.id == e.id }
        val j = i + delta
        if (i < 0 || j !in list.indices) return@withTransaction
        val a = list[i]
        list[i] = list[j]
        list[j] = a
        programDao.updateExercises(list.mapIndexed { idx, x -> x.copy(position = idx) })
    }

    /** Сброс программы к шаблону. История тренировок сохраняется. */
    suspend fun resetProgram() = db.withTransaction {
        programDao.clearExercises()
        programDao.clearDays()
        DefaultTemplate.seedProgram(programDao)
        val s = getSettings()
        settingsDao.upsert(
            s.copy(
                currentDayIndex = 0, cycleInMeso = 1, completedRounds = 0,
                deloadOverride = DeloadOverride.AUTO, nextWorkoutEpochDay = null,
                setupDone = false,
            ),
        )
    }

    // ---------------- Бэкап ----------------

    suspend fun exportJson(): String {
        val data = db.withTransaction {
            BackupData(
                exportedAt = System.currentTimeMillis(),
                settings = getSettings(),
                days = programDao.getDays(),
                exercises = programDao.getAllExercises(),
                sessions = sessionDao.getAllSessions(),
                sets = sessionDao.getAllSets(),
                stages = programDao.getStages(),
                stageArchive = programDao.getArchive(),
                manualRecords = statsDao.getManual(),
                runs = statsDao.getRuns(),
                skips = sessionDao.getSkips(),
            )
        }
        return BackupJson.encode(data)
    }

    /** Полная замена базы содержимым JSON. Бросает исключение при неверном формате. */
    /**
     * Импорт бэкапа. Программа зашита в коде, поэтому дни/упражнения берутся из шаблона,
     * а веса, стадии и прогресс переносятся по названию. История — целиком.
     */
    suspend fun importJson(text: String) {
        val data = BackupJson.decode(text)
        db.withTransaction {
            sessionDao.clearSets()
            sessionDao.clearSessions()
            sessionDao.clearSkips()
            programDao.clearExercises()
            programDao.clearDays()
            programDao.clearStages()
            programDao.clearArchive()
            programDao.insertStages(DefaultTemplate.builtInStages())
            DefaultTemplate.seedProgram(programDao)

            val oldByName = data.exercises.associateBy { DefaultTemplate.renamed[it.name] ?: it.name }
            val validStages = DefaultTemplate.builtInStages().groupBy({ it.groupKey }, { it.name })
            val restored = programDao.getAllExercises().map { e ->
                val old = oldByName[e.name] ?: return@map e
                val stage = old.leverageStage?.takeIf { st -> e.stageGroup != null && st in validStages[e.stageGroup].orEmpty() }
                e.withState(old.toState()).copy(
                    strengthPlan = old.strengthPlan,
                    leverageStage = stage ?: e.leverageStage,
                    deloadSessions = old.deloadSessions, skipPlannedDeload = old.skipPlannedDeload,
                    plannedSets = old.plannedSets.coerceIn(maxOf(1, e.minSets - 1), e.maxSets),
                    targetReps = old.targetReps.coerceIn(e.minReps, e.maxReps),
                ).let { ne ->
                    // Прыжки: высота и блок пробивки; старая высота с шагом 5 см — вниз до кратной 15
                    val js = old.jumpState
                    if (!ne.isJump || js == null) ne
                    else ne.withJump(
                        if (js.heightCm % ru.streetlift.tracker.domain.Jumps.STEP_CM != 0 || (js.plateauCm ?: 0) % ru.streetlift.tracker.domain.Jumps.STEP_CM != 0) {
                            ru.streetlift.tracker.domain.Jumps.State(ru.streetlift.tracker.domain.Jumps.snapHeight(js.heightCm))
                        } else js,
                    ).copy(mode = old.mode)
                }
            }
            programDao.updateExercises(restored)

            // Ссылки истории на упражнения — по названию в новой программе
            val sessionDays = data.sessions.associate { it.id to (DefaultTemplate.renamedDays[it.dayName] ?: it.dayName) }
            val dayIdByName = programDao.getDays().associate { it.name to it.id }.toMutableMap()
            dayIdByName[DAY3_REPS]?.let { dayIdByName[DAY3_STRENGTH] = it }
            sessionDao.insertSessions(
                data.sessions.map { ses ->
                    val dn = DefaultTemplate.renamedDays[ses.dayName] ?: ses.dayName
                    val dayId = dayIdByName[dn]
                    val rollback = ses.rollback?.let { raw -> runCatching {
                        BackupJson.encodeRollback(BackupJson.decodeRollback(raw).linkToDay(dayId, restored))
                    }.getOrDefault(raw) }
                    ses.copy(dayName = dn, dayId = dayId, rollback = rollback)
                },
            )
            sessionDao.insertSets(
                data.sets.map { st ->
                    val name = DefaultTemplate.renamed[st.exerciseName] ?: st.exerciseName
                    val dayId = sessionDays[st.sessionId]?.let { dayIdByName[it] }
                    val match = restored.singleOrNull { it.dayId == dayId && it.name == name }
                        ?: restored.singleOrNull { it.name == name }
                    st.copy(exerciseId = match?.id, exerciseName = name)
                },
            )
            sessionDao.insertSkips(
                data.skips.map { sk ->
                    val dn = DefaultTemplate.renamedDays[sk.dayName] ?: sk.dayName
                    sk.copy(id = 0, dayName = dn, dayId = dayIdByName[dn])
                },
            )
            programDao.insertArchives(data.stageArchive)
            statsDao.clearManual()
            statsDao.insertManuals(data.manualRecords.map { it.copy(id = 0, exerciseName = DefaultTemplate.renamed[it.exerciseName] ?: it.exerciseName) })
            statsDao.clearRuns()
            statsDao.insertRuns(data.runs.map { it.copy(id = 0) })
            val days = programDao.getDays()
            settingsDao.upsert(
                data.settings.copy(
                    id = 1,
                    setupDone = true,
                    // Плановая разгрузка всегда на 5-м цикле, даже если в файле другое число
                    deloadEvery = SettingsEntity.DELOAD_EVERY,
                    priorityMode = ru.streetlift.tracker.domain.PriorityMode.AUTO,
                    currentDayIndex = data.settings.currentDayIndex.coerceIn(0, days.size - 1),
                ),
            )
        }
    }
}


/**
 * Индекс следующего дня цикла. На выходе на пик — день с пиковым упражнением,
 * ещё не сделанным в текущей фазе (чтобы пропуски не выбивали пиковые упражнения).
 */
internal fun reminderTomorrow(sentDay: Long, planned: Long?, today: Long): Long? =
    (sentDay + 1).takeIf { it >= today && (planned == null || planned <= sentDay) }

fun plannedDayIndex(
    s: SettingsEntity,
    days: List<DayEntity>,
    exs: List<ExerciseEntity>,
    sessions: List<SessionEntity>,
    today: Long,
): Int {
    if (days.isEmpty()) return 0
    val base = s.currentDayIndex.coerceIn(0, days.size - 1)
    if (s.manualDay) return base
    val peak = s.peakEpochDay ?: return base
    val phase = Peaking.phaseOn(peak, maxOf(today, s.nextWorkoutEpochDay ?: today), s.peakSpanDays)
    if (phase == PeakPhase.NONE) return base
    val zone = java.time.ZoneId.systemDefault()
    val doneDays = sessions
        .filter { it.finishedAt != null && it.peakPhase == phase.name }
        .filter { java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate().toEpochDay() >= peak - Peaking.FULL_SPAN }
        .mapNotNull { it.dayId }
        .toSet()
    val done = exs.filter { it.dayId in doneDays }.map { it.id }.toSet()
    val sorted = days.sortedBy { it.position }
    val perDay = sorted.map { d -> exs.filter { it.dayId == d.id && !it.mode.paused }.map { it.id }.toSet() }
    val pos = days[base].position
    val picked = Peaking.pickPeakDay(sorted.indexOfFirst { it.position == pos }.coerceAtLeast(0), perDay, s.peakIds, done)
    return days.indexOfFirst { it.id == sorted[picked].id }.coerceAtLeast(0)
}


/** Подходы тренировок и ручные рекорды — в общий список для рекордов и графиков. */
fun recordEntries(
    sets: List<SetLogEntity>,
    manual: List<ru.streetlift.tracker.data.db.ManualRecordEntity>,
): List<ru.streetlift.tracker.domain.Records.Entry> {
    val zone = java.time.ZoneId.systemDefault()
    return sets.filter { it.reps > 0 }.map {
        val jump = it.heightCm != null
        ru.streetlift.tracker.domain.Records.Entry(
            name = it.exerciseName + when (it.side) {
                "L" -> " · левая"
                "R" -> " · правая"
                else -> ""
            },
            stage = it.leverageStage,
            weight = it.weightKg,
            // Прыжки: рекорд — высота при весе
            value = if (jump) it.heightCm!! else it.reps,
            isSeconds = it.isSeconds,
            isHeight = jump,
            epochDay = java.time.Instant.ofEpochMilli(it.loggedAt).atZone(zone).toLocalDate().toEpochDay(),
            sessionId = it.sessionId,
        )
    } + manual.map {
        ru.streetlift.tracker.domain.Records.Entry(
            name = it.exerciseName + when (it.side) {
                "L" -> " · левая"
                "R" -> " · правая"
                else -> ""
            },
            stage = it.leverageStage,
            weight = it.weightKg,
            value = it.value,
            isSeconds = it.isSeconds,
            epochDay = it.epochDay,
            manualId = it.id,
        )
    }
}

/** Самочувствие перед тренировкой. */
const val READINESS_GOOD = 0
const val READINESS_MID = 1
const val READINESS_BAD = 2

/**
 * План упражнения с учётом самочувствия: средне — на подход меньше и запас +1,
 * плохо — как разгрузка (подходов вдвое меньше, запас 3–4). Калибровку не трогаем.
 */
fun applyReadiness(plan: ru.streetlift.tracker.domain.SessionPlan, readiness: Int): ru.streetlift.tracker.domain.SessionPlan = when {
    plan.isCalibration -> plan
    readiness == READINESS_MID -> plan.copy(sets = (plan.sets - 1).coerceAtLeast(1), rirMin = plan.rirMin + 1, rirMax = plan.rirMax + 1)
    readiness == READINESS_BAD -> plan.copy(
        sets = ProgressionEngine.deloadSets(plan.sets), rirMin = maxOf(plan.rirMin, 3), rirMax = maxOf(plan.rirMax, 4), isDeload = true,
    )
    else -> plan
}
