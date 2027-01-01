package ru.streetlift.tracker.domain

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Неизменяемые настройки упражнения (из редактора цикла). */
data class ExerciseConfig(
    val minSets: Int,
    val maxSets: Int,
    val minReps: Int,
    val maxReps: Int,
    val targetRirMin: Int,
    val targetRirMax: Int,
    val weightStep: Float,
    /** Статика: minReps..maxReps — секунды удержания, цель растёт на +2 с за цикл. */
    val isSeconds: Boolean = false,
    /** Лестница помощи резин: null — знаковый вес шагами (старое), пусто — ниже 0 нельзя. */
    val assists: List<Float>? = null,
) {
    val scale: LoadScale get() = LoadScale(weightStep, assists)

    val unit: String get() = if (isSeconds) "с" else "повт."
    val targetStep: Int get() = if (isSeconds) 2 else 1
}

/** Состояние плана, которое движок пересчитывает после каждой тренировки. */
@kotlinx.serialization.Serializable
data class PlanState(
    val weightKg: Float,
    val plannedSets: Int,
    val targetReps: Int,
    /** Сколько кругов уже выполнено на текущем весе (0 — первый круг на новом весе). */
    val roundsAtWeight: Int = 0,
    /** Сколько кругов подряд падают показатели. */
    val declineStreak: Int = 0,
    /** Аварийная разгрузка только для этого упражнения на следующий круг. */
    val emergencyDeloadNext: Boolean = false,
    /** Оценка прошлой тренировки: среднее (повторы + RIR) на подход. */
    val lastScore: Float? = null,
    /** Вес, на котором получена [lastScore] — сравниваем только на одинаковом весе. */
    val lastScoreWeight: Float? = null,
    /** ACTIVE — двойная прогрессия; CALIBRATION — круг подбора стартовых веса/повторов. */
    val mode: ExerciseMode = ExerciseMode.ACTIVE,
    /** Сколько кругов подряд закрыт потолок maxSets × maxReps на неконечной стадии. */
    val ceilingStreak: Int = 0,
    /** Потолок стадии достигнут — пора на следующую стадию. */
    val stageCeiling: Boolean = false,
    /** Лучшая сумма повторов на текущем весе — для поиска плато. */
    val bestTotal: Int? = null,
    /** Тренировок подряд без роста суммы повторов на текущем весе. */
    val stallRounds: Int = 0,
    /** Вес, на котором было последнее плато (сброс и разгон). */
    val resetWeight: Float? = null,
    /** Сколько раз подряд упирались в плато на [resetWeight]. */
    val resetCount: Int = 0,
    /** Коридор повторов сдвинут вниз (второе плато на одном весе): 6–10 → 5–8. */
    val repShift: Int = 0,
    /** Максимум повторов + RIR за ту же тренировку, что и lastScore. */
    val lastBestScore: Int? = null,
)

data class SetResult(val weightKg: Float, val reps: Int, val rir: Int)

/** Один шаг от фактического веса последнего законченного подхода. */
internal fun LoadScale.afterSet(kg: Float, actual: Int, range: IntRange, canRaise: Boolean): Float = when {
    range.isEmpty() -> kg
    actual < range.first -> down(kg)
    canRaise && exceedsPlan(actual, range.last) -> up(kg)
    else -> kg
}

enum class Decision { DECREASE_WEIGHT, NOT_PERFORMED, INCREASE_WEIGHT, ADD_VOLUME, HOLD, REDUCE_VOLUME, DELOAD_DONE, CALIBRATED, STAGE_CEILING, PLATEAU_RESET }

data class ProgressionResult(
    val state: PlanState,
    val decision: Decision,
    val emergencyDeloadScheduled: Boolean,
    val message: String,
)

/** Что делать в конкретной тренировке (с учётом разгрузки). */
data class SessionPlan(
    val weightKg: Float,
    val sets: Int,
    val repsMin: Int,
    val repsMax: Int,
    val targetReps: Int,
    val rirMin: Int,
    val rirMax: Int,
    val isDeload: Boolean,
    val isEmergencyDeload: Boolean,
    val isCalibration: Boolean = false,
    val peakPhase: PeakPhase = PeakPhase.NONE,
    /** Упражнение выбрано для выхода на пик. */
    val isPeakTarget: Boolean = false,
    /** Прыжки на тумбу: высота, см. */
    val heightCm: Int? = null,
)

/** Старые правила нужны только для сверки плана при редактировании истории. */
enum class ReserveRule {
    UNIFORM, BY_SET, FINAL_FAILURE, LINEAR, ADAPTIVE, SET_LOAD_127, SET_LOAD;

    val liveWeights: Boolean get() = this == SET_LOAD || this == SET_LOAD_127
}

/** Перевыполнение минимум на 50%, с округлением порога вверх. */
internal fun exceedsPlan(actual: Int, goal: Int) = goal > 0 && actual * 2L >= goal * 3L

private fun SessionPlan.startingReserve(seconds: Boolean): Int =
    if (seconds || isCalibration || isDeload || peakPhase != PeakPhase.NONE || heightCm != null) rirMin
    else maxOf(rirMax, rirMin + if (repsMin >= 15) 2 else 1).coerceAtMost(5)

/** Снижаем запас линейно до технического отказа. Ноль оставляем только на конец. */
fun SessionPlan.rirForSet(number: Int, count: Int, seconds: Boolean = false): Int {
    if (count <= 1 || number >= count) return 0
    val remaining = (count - number).coerceIn(1, count - 1)
    return (startingReserve(seconds) * remaining.toFloat() / (count - 1)).roundToInt().coerceIn(1, 5)
}

private fun SessionPlan.previousReserve(number: Int, count: Int): Int {
    if (count <= 1) return rirMin
    return rirMin + ((startingReserve(false) - rirMin) * (count - number).toFloat() / (count - 1)).roundToInt()
}

fun SessionPlan.rirLabel(number: Int, count: Int, seconds: Boolean): String =
    if (number >= count) {
        if (seconds) "RIR 0 · до потери формы" else "RIR 0 · отказ"
    } else "RIR ${Fmt.rirValue(rirForSet(number, count, seconds))}"

fun SessionPlan.rirSummary(seconds: Boolean): String =
    if (sets <= 1) rirLabel(1, 1, seconds)
    else (1..sets).joinToString(" → ", prefix = "RIR ") { Fmt.rirValue(rirForSet(it, sets, seconds)) }

data class CycleState(
    /** Позиция следующего дня в цикле (0-based). */
    val dayIndex: Int,
    /** Номер круга внутри мезоцикла: 1..N, на N-м — плановая разгрузка. */
    val cycleInMeso: Int,
    val completedRounds: Int,
    val override: DeloadOverride,
)

data class CycleAdvance(val state: CycleState, val roundCompleted: Boolean, val wasDeloadRound: Boolean)

object ProgressionEngine {
    const val DELOAD_RIR_MIN = 3
    const val DELOAD_RIR_MAX = 4

    /** Калибровка: 3 рабочих подхода, запас 2 → 1 → 0. */
    const val CALIBRATION_SETS = 3
    /** Тренировок подряд без роста суммы повторов на одном весе — плато. */
    const val PLATEAU_ROUNDS = 3
    const val CALIBRATION_RIR = 2

    /** Доля подходов, которая остаётся в разгрузке (срез 40–50% с округлением вверх). */
    private const val DELOAD_KEEP = 0.5

    fun roundWeight(w: Float): Float = (w * 100f).roundToInt() / 100f

    /** 5 → 3, 4 → 2, 3 → 2, 2 → 2 (минимум 2 подхода). */
    fun deloadSets(planned: Int): Int = max(2, ceil(planned * DELOAD_KEEP).toInt())

    fun isGlobalDeload(cycleInMeso: Int, deloadEvery: Int, override: DeloadOverride): Boolean =
        when (override) {
            DeloadOverride.FORCE_ON -> true
            DeloadOverride.FORCE_OFF -> false
            DeloadOverride.AUTO -> deloadEvery > 0 && cycleInMeso >= deloadEvery
        }

    /** Какое значение override поставить, чтобы получить желаемое состояние разгрузки. */
    fun overrideFor(wantDeload: Boolean, cycleInMeso: Int, deloadEvery: Int): DeloadOverride {
        val auto = isGlobalDeload(cycleInMeso, deloadEvery, DeloadOverride.AUTO)
        return when {
            wantDeload == auto -> DeloadOverride.AUTO
            wantDeload -> DeloadOverride.FORCE_ON
            else -> DeloadOverride.FORCE_OFF
        }
    }

    fun sessionPlan(config: ExerciseConfig, state: PlanState, globalDeload: Boolean): SessionPlan {
        val baseSets = state.plannedSets.coerceAtLeast(1)
        val target = state.targetReps.coerceIn(config.minReps, max(config.minReps, config.maxReps))
        if (state.mode == ExerciseMode.CALIBRATION) {
            // Калибровка важнее разгрузки: нужна новая база
            return SessionPlan(
                weightKg = state.weightKg,
                sets = CALIBRATION_SETS,
                repsMin = config.minReps,
                repsMax = config.maxReps,
                targetReps = config.minReps,
                rirMin = CALIBRATION_RIR,
                rirMax = CALIBRATION_RIR,
                isDeload = false,
                isEmergencyDeload = false,
                isCalibration = true,
            )
        }
        val deload = globalDeload || state.emergencyDeloadNext
        return if (deload) {
            SessionPlan(
                weightKg = if (state.emergencyDeloadNext) config.scale.down(state.weightKg) else state.weightKg,
                sets = deloadSets(baseSets),
                repsMin = config.minReps,
                repsMax = config.maxReps,
                targetReps = target,
                rirMin = DELOAD_RIR_MIN,
                rirMax = DELOAD_RIR_MAX,
                isDeload = true,
                isEmergencyDeload = !globalDeload,
            )
        } else {
            SessionPlan(
                weightKg = state.weightKg,
                sets = baseSets,
                repsMin = config.minReps,
                repsMax = config.maxReps,
                targetReps = target,
                rirMin = config.targetRirMin,
                rirMax = config.targetRirMax,
                isDeload = false,
                isEmergencyDeload = false,
            )
        }
    }

    /** Рабочий вес тренировки — самый частый вес в подходах (при равенстве — последний). */
    fun workingWeight(sets: List<SetResult>): Float {
        val counts = LinkedHashMap<Float, Int>()
        sets.forEach { val w = roundWeight(it.weightKg); counts[w] = (counts[w] ?: 0) + 1 }
        val best = counts.values.max()
        return sets.map { roundWeight(it.weightKg) }.last { counts[it] == best }
    }

    /** Оценка производительности: среднее (повторы + RIR) на подход. */
    fun score(sets: List<SetResult>): Float = sets.map { (it.reps + it.rir).toFloat() }.average().toFloat()

    internal fun declineCount(
        state: PlanState, weight: Float, score: Float?, best: Int?,
        legacyReduced: Boolean? = null,
    ): Int {
        val comparable = state.lastScoreWeight?.let { abs(it - weight) < 0.001f } == true
        // До №132 недовыполнение объёма само считалось спадом. Только для сверки старых снимков.
        if (legacyReduced != null) {
            val fell = comparable && score != null && state.lastScore != null && score < state.lastScore - 0.01f
            return if (fell || legacyReduced) state.declineStreak + 1 else 0
        }
        val declined = comparable && score != null && state.lastScore != null && score < state.lastScore &&
            best != null && state.lastBestScore != null && best < state.lastBestScore
        return if (declined) state.declineStreak + 1 else 0
    }

    /**
     * Пересчёт плана упражнения на следующий круг.
     * @param wasDeload тренировка выполнялась в режиме разгрузки (плановой или аварийной)
     */
    fun computeNext(
        config: ExerciseConfig,
        state: PlanState,
        sets: List<SetResult>,
        wasDeload: Boolean,
        /** Есть стадии, текущая не финальная и вес ≥ 0 — вес не растёт, подсказываем сменить стадию. */
        stageCeilingEligible: Boolean = false,
        // Для проверки состояния старого плана при правке истории.
        reserveRule: ReserveRule = ReserveRule.ADAPTIVE,
        allowAcceleration: Boolean = true,
        legacyDecline: Boolean = false,
    ): ProgressionResult {
        if (sets.isEmpty()) {
            return ProgressionResult(state, Decision.NOT_PERFORMED, false, "не выполнялось — план без изменений")
        }
        // Снижение между подходами действует до конца тренировки. При недоборе
        // продолжаем считать динамику результата на рабочем весе, не обнуляя серию спадов.
        val protectLoad = reserveRule == ReserveRule.SET_LOAD && state.mode.working
        val missed = protectLoad && !wasDeload && sets.any { it.reps < config.minReps }
        if (reserveRule.liveWeights && !wasDeload && !missed) {
            val goal = sessionPlan(config, state, false).targetReps
            val last = sets.last()
            val range = config.minReps..config.maxReps
            val proposed = config.scale.afterSet(last.weightKg, last.reps, range, allowAcceleration)
            val kg = if (protectLoad) max(state.weightKg, proposed) else proposed
            val calibration = state.mode == ExerciseMode.CALIBRATION
            // Если вес уже подобран между подходами, не повышаем его второй раз по сумме.
            val adjusted = sets.zipWithNext().any { (a, b) ->
                a.weightKg != b.weightKg && abs(config.scale.afterSet(a.weightKg, a.reps, range, allowAcceleration) - b.weightKg) < 0.01f
            }
            if (kg != last.weightKg || adjusted || last.reps < range.first || exceedsPlan(last.reps, range.last)) {
                val next = if (calibration) PlanState(kg, config.minSets, goal)
                else state.copy(weightKg = kg, roundsAtWeight = 0, declineStreak = 0, emergencyDeloadNext = false,
                    lastScore = null, lastBestScore = null, lastScoreWeight = null, bestTotal = null, stallRounds = 0,
                    ceilingStreak = 0, stageCeiling = false)
                val action = when {
                    calibration -> Decision.CALIBRATED
                    kg > state.weightKg -> Decision.INCREASE_WEIGHT
                    kg < state.weightKg -> Decision.DECREASE_WEIGHT
                    else -> Decision.HOLD
                }
                return ProgressionResult(next, action, false,
                    "последний подход ${last.reps} ${config.unit} при диапазоне ${Fmt.range(range.first, range.last)} → ${Fmt.weight(kg)}, ${next.plannedSets} × $goal")
            }
        }
        val adaptive = reserveRule == ReserveRule.ADAPTIVE && allowAcceleration && !wasDeload
        if (state.mode == ExerciseMode.CALIBRATION) {
            return finishCalibration(config, sets, adaptive, stageCeilingEligible)
        }

        val work = when {
            !protectLoad -> workingWeight(sets)
            missed || wasDeload -> state.weightKg
            else -> max(state.weightKg, workingWeight(sets))
        }

        if (wasDeload) {
            val next = state.copy(
                weightKg = work,
                emergencyDeloadNext = false,
                declineStreak = 0,
                lastScore = null, lastBestScore = null,
                lastScoreWeight = null,
            )
            return ProgressionResult(
                next, Decision.DELOAD_DONE, false,
                "разгрузка выполнена — дальше ${Fmt.weight(work)}, ${next.plannedSets} × ${Fmt.range(config.minReps, config.maxReps)}",
            )
        }

        val planned = state.plannedSets.coerceAtLeast(1)
        val minAchieved = sets.minOf { it.reps }
        // Финальный отказ не является признаком утомления. Повторы учитываем во всех подходах.
        val linear = reserveRule == ReserveRule.LINEAR || reserveRule == ReserveRule.ADAPTIVE || reserveRule.liveWeights
        val finalFailure = linear || reserveRule == ReserveRule.FINAL_FAILURE
        val checked = if (finalFailure) sets.dropLast(1) else sets
        val zeroRir = checked.count { it.rir == 0 }
        val avgRir = checked.map { it.rir }.average()
        val belowMin = sets.any { it.reps < config.minReps }
        val fatigue = belowMin || (zeroRir >= 2 && config.targetRirMin > 0)
        // Считаем недобор по каждому подходу. Лишний запас в конце не скрывает
        // слишком тяжёлый старт. Допускаем суммарную погрешность в один повтор.
        val bySet = config.targetRirMin > 0 && (linear || (reserveRule != ReserveRule.UNIFORM && !config.isSeconds))
        val target = sessionPlan(config, state, false)
        val count = if (finalFailure) sets.size else max(planned, sets.size)
        val goals = checked.indices.map { i ->
            when {
                !bySet -> config.targetRirMin
                linear -> target.rirForSet(i + 1, count, config.isSeconds)
                else -> target.previousReserve(i + 1, count)
            }
        }
        val shortfall = if (bySet) checked.indices.sumOf { i -> (goals[i] - checked[i].rir).coerceAtLeast(0) } else 0
        val reserveOk = shortfall <= 1 && checked.indices.all { i ->
            checked[i].rir >= minOf(config.targetRirMin, goals[i])
        }
        val reachedTop = sets.size >= planned && sets.all {
            it.reps >= config.maxReps && (!protectLoad || it.weightKg >= work)
        }
        val last = sets.last().reps
        val accelerate = adaptive && sets.size >= planned && reserveOk && !fatigue &&
            sets.all { it.reps >= target.targetReps && abs(it.weightKg - work) < 0.01f } &&
            work >= state.weightKg - 0.01f && exceedsPlan(last, target.targetReps)
        val skipToLoad = accelerate && exceedsPlan(last, config.maxReps)
        val allMax = (reachedTop && reserveOk) || skipToLoad

        // Детектор падения показателей (2 круга подряд → аварийная разгрузка)
        val atWork = if (protectLoad) sets.filter { abs(it.weightKg - work) < 0.001f } else sets
        val score = if (atWork.isEmpty()) null else score(atWork)
        val reduced = sets.size < planned
        val bestScore = if (legacyDecline) null else atWork.maxOfOrNull { it.reps + it.rir }
        var streak = declineCount(state, work, score, bestScore, reduced.takeIf { legacyDecline })
        var emergency = false
        if (streak >= 2) {
            emergency = true
            streak = 0
        }

        // Поиск плато: сумма повторов на одном весе не растёт PLATEAU_ROUNDS тренировок подряд
        val total = atWork.sumOf { it.reps }
        val sameWeight = state.lastScoreWeight != null && abs(state.lastScoreWeight - work) < 0.001f
        val best = if (sameWeight) state.bestTotal else null
        val improved = best == null || total > best
        val stall = if (improved) 0 else state.stallRounds + 1
        val newBest = if (best == null) total else max(best, total)
        val plateau = !protectLoad && !accelerate && !allMax && !fatigue && !reduced && !emergency && stall >= PLATEAU_ROUNDS

        val next: PlanState
        val decision: Decision
        val msg: String

        val atCeiling = allMax && !fatigue && stageCeilingEligible
        when {
            atCeiling && !skipToLoad && sets.size < config.maxSets -> {
                // Сначала выходим на полный объём maxSets × maxReps, вес не трогаем
                next = state.copy(
                    weightKg = work, plannedSets = config.maxSets, targetReps = config.maxReps,
                    roundsAtWeight = state.roundsAtWeight + 1, declineStreak = 0, emergencyDeloadNext = false,
                    lastScore = score, lastBestScore = bestScore, lastScoreWeight = work, ceilingStreak = 0, stageCeiling = false,
                    bestTotal = newBest, stallRounds = 0,
                )
                decision = Decision.ADD_VOLUME
                emergency = false
                msg = "все подходы на ${config.maxReps}+ — объём до ${config.maxSets} подходов, вес ${Fmt.weight(work)} (на стадии вес не растёт)"
            }

            atCeiling -> {
                val streakNow = if (skipToLoad) 2 else state.ceilingStreak + 1
                val ceiling = streakNow >= 2
                next = state.copy(
                    weightKg = work, plannedSets = config.maxSets, targetReps = config.maxReps,
                    roundsAtWeight = state.roundsAtWeight + 1, declineStreak = 0, emergencyDeloadNext = false,
                    lastScore = score, lastBestScore = bestScore, lastScoreWeight = work, ceilingStreak = streakNow, stageCeiling = ceiling,
                    bestTotal = newBest, stallRounds = 0,
                )
                decision = if (ceiling) Decision.STAGE_CEILING else Decision.HOLD
                emergency = false
                msg = if (ceiling) {
                    "потолок стадии достигнут — можно переходить на следующую стадию в редакторе цикла"
                } else {
                    "${config.maxSets} × ${config.maxReps} закрыто (1 из 2 циклов до потолка стадии), вес ${Fmt.weight(work)}"
                }
            }

            allMax && !fatigue -> {
                // Ступень тяжелее: резина слабее → свой вес → +шаг
                val newWeight = config.scale.up(work)
                // Прошли вес прошлого плато — сдвиг коридора и счётчик плато больше не нужны
                val passed = state.resetWeight == null || newWeight > state.resetWeight + 0.001f
                next = PlanState(
                    weightKg = newWeight,
                    plannedSets = config.minSets,
                    targetReps = config.minReps,
                    resetWeight = if (passed) null else state.resetWeight,
                    resetCount = if (passed) 0 else state.resetCount,
                    repShift = if (passed) 0 else state.repShift,
                )
                decision = Decision.INCREASE_WEIGHT
                emergency = false
                val reason = if (skipToLoad) "последний подход $last ${config.unit} при цели ${target.targetReps}" else "все подходы на ${config.maxReps}+"
                msg = "$reason — вес ${Fmt.weight(work)} → ${Fmt.weight(newWeight)}, " +
                    "${config.minSets} × ${config.minReps}+"
            }

            fatigue -> {
                val floor = max(1, config.minSets - 1)
                val newSets = max(floor, planned - 1)
                next = state.copy(
                    weightKg = work,
                    plannedSets = newSets,
                    targetReps = state.targetReps.coerceIn(config.minReps, max(config.minReps, config.maxReps)),
                    roundsAtWeight = state.roundsAtWeight + 1,
                    declineStreak = streak,
                    emergencyDeloadNext = emergency,
                    lastScore = score, lastBestScore = bestScore,
                    lastScoreWeight = work,
                    ceilingStreak = 0,
                    stageCeiling = false,
                    // Утомление не считается тренировкой «без роста»
                    bestTotal = newBest,
                    stallRounds = if (sameWeight) state.stallRounds else 0,
                )
                decision = Decision.REDUCE_VOLUME
                val why = if (belowMin) "повторы ниже ${config.minReps}" else "RIR 0 в $zeroRir подходах"
                msg = "утомление ($why) — вес ${Fmt.weight(work)} сохранён, подходов: $newSets"
            }

            plateau -> {
                // Плато: сброс на 2 ступени вниз с полным объёмом и разгон заново по 1,25
                val again = state.resetWeight != null && abs(state.resetWeight - work) < 0.001f
                val count = if (again) state.resetCount + 1 else 1
                val down = config.scale.down(config.scale.down(work))
                val shift = if (count >= 2) 1 else state.repShift
                next = PlanState(
                    weightKg = down,
                    plannedSets = config.maxSets,
                    targetReps = config.minReps,
                    resetWeight = work,
                    resetCount = count,
                    repShift = shift,
                )
                decision = Decision.PLATEAU_RESET
                msg = "плато: $PLATEAU_ROUNDS тренировки на ${Fmt.weight(work)} без роста повторов — " +
                    "сброс до ${Fmt.weight(down)}, ${config.maxSets} подходов, и разгон заново" +
                    if (shift > state.repShift) "; второе плато на этом весе — коридор повторов ниже (больше силы)" else ""
            }

            else -> {
                val rounds = state.roundsAtWeight + 1
                val newSets = when {
                    reduced -> max(max(1, config.minSets - 1), sets.size)
                    planned < config.minSets -> config.minSets
                    (if (bySet) reserveOk else checked.isEmpty() || avgRir >= config.targetRirMin) -> config.maxSets
                    else -> planned
                }.coerceIn(1, max(1, config.maxSets))
                val newTarget = if (accelerate) config.maxReps else (minAchieved + config.targetStep).coerceIn(config.minReps, max(config.minReps, config.maxReps))
                next = state.copy(
                    weightKg = work,
                    plannedSets = newSets,
                    targetReps = newTarget,
                    roundsAtWeight = rounds,
                    declineStreak = streak,
                    emergencyDeloadNext = emergency,
                    lastScore = score, lastBestScore = bestScore,
                    lastScoreWeight = work,
                    ceilingStreak = 0,
                    stageCeiling = false,
                    bestTotal = newBest,
                    stallRounds = stall,
                )
                decision = if (newSets > planned || (accelerate && newTarget > target.targetReps)) Decision.ADD_VOLUME else Decision.HOLD
                msg = if (accelerate) {
                    "последний подход $last ${config.unit} — сразу $newSets × $newTarget ${config.unit}, ${Fmt.weight(work)}"
                } else if (reachedTop && !reserveOk && bySet) {
                    val targets = (1..count).joinToString(" → ") { target.rirForSet(it, count, config.isSeconds).toString() }
                    "вес ${Fmt.weight(work)} сохранён, целевой RIR по подходам $targets"
                } else if (reduced) {
                    "подходов меньше плана (${sets.size} из $planned) — объём не растёт, держим ${Fmt.weight(work)}"
                } else if (decision == Decision.ADD_VOLUME) {
                    "объём ↑ до $newSets подходов, вес ${Fmt.weight(work)}, цель ${newTarget}+ ${config.unit}"
                } else {
                    "держим ${Fmt.weight(work)}, $newSets подходов, цель ${newTarget}+ ${config.unit}"
                }
            }
        }

        val fullMsg = if (emergency) {
            val lighter = sessionPlan(config, next, false)
            val volumeChanged = lighter.sets != next.plannedSets
            val weightChanged = lighter.weightKg != next.weightKg
            fun load(sets: Int, kg: Float) = buildList {
                if (volumeChanged) add("$sets подх.")
                if (weightChanged) add(Fmt.weight(kg))
            }.joinToString(" · ")
            if (!volumeChanged && !weightChanged) "Два спада подряд. Разгрузка без изменения веса и объёма"
            else "Два спада подряд. На разгрузке ${load(lighter.sets, lighter.weightKg)}. Затем ${load(next.plannedSets, next.weightKg)}"
        } else msg
        return ProgressionResult(next, decision, emergency, fullMsg)
    }

    /** Итог калибровки: последний рабочий подход становится стартом, статус → ACTIVE. */
    private fun finishCalibration(config: ExerciseConfig, sets: List<SetResult>, adaptive: Boolean, stageCeilingEligible: Boolean): ProgressionResult {
        val last = sets.last()
        val skip = adaptive && sets.size >= CALIBRATION_SETS && exceedsPlan(last.reps, config.minReps)
        val above = skip && exceedsPlan(last.reps, config.maxReps)
        val ceiling = above && stageCeilingEligible && last.weightKg >= 0f
        val raise = above && !ceiling
        val weight = if (raise) config.scale.up(last.weightKg) else roundWeight(last.weightKg)
        val target = when {
            raise -> config.minReps
            skip -> config.maxReps
            else -> last.reps.coerceIn(config.minReps, max(config.minReps, config.maxReps))
        }
        val next = PlanState(
            weightKg = weight,
            plannedSets = config.minSets,
            targetReps = target,
            mode = ExerciseMode.ACTIVE,
            stageCeiling = ceiling,
            ceilingStreak = if (ceiling) 2 else 0,
        )
        val note = when {
            ceiling -> " (можно перейти на следующий рычаг)"
            raise -> " (последний подход ${last.reps} ${config.unit} — сразу на ступень тяжелее)"
            last.reps < config.minReps -> " (повторов меньше коридора — возможно, стоит облегчить)"
            last.reps > config.maxReps -> " (повторов больше коридора — можно утяжелить)"
            else -> ""
        }
        return ProgressionResult(
            next, Decision.CALIBRATED, false,
            "калибровка завершена — старт ${Fmt.weight(weight)}, ${config.minSets} × ${target}+$note",
        )
    }

    /**
     * Смена стадии рычага: прежняя статистика не сравнивается с новой,
     * упражнение уходит на 1 круг в калибровку.
     */
    fun onStageChanged(state: PlanState): PlanState = state.copy(
        mode = ExerciseMode.CALIBRATION,
        ceilingStreak = 0,
        stageCeiling = false,
        roundsAtWeight = 0,
        declineStreak = 0,
        emergencyDeloadNext = false,
        lastScore = null, lastBestScore = null,
        lastScoreWeight = null,
    )

    /** Переход к следующему дню; при завершении круга — обновление счётчика мезоцикла. */
    fun advanceCycle(state: CycleState, completedDayIndex: Int, dayCount: Int, deloadEvery: Int): CycleAdvance {
        val count = max(1, dayCount)
        val idx = completedDayIndex.coerceIn(0, count - 1)
        val next = (idx + 1) % count
        if (idx != count - 1) {
            return CycleAdvance(state.copy(dayIndex = next), roundCompleted = false, wasDeloadRound = false)
        }
        val wasDeload = isGlobalDeload(state.cycleInMeso, deloadEvery, state.override)
        // Разгрузочный круг (или отменённый плановый) начинает новый мезоцикл
        val resetMeso = wasDeload || (deloadEvery > 0 && state.cycleInMeso >= deloadEvery)
        return CycleAdvance(
            CycleState(
                dayIndex = next,
                cycleInMeso = if (resetMeso) 1 else state.cycleInMeso + 1,
                completedRounds = state.completedRounds + 1,
                override = DeloadOverride.AUTO,
            ),
            roundCompleted = true,
            wasDeloadRound = wasDeload,
        )
    }
}

fun ProgressionResult.actionLabel(): String = if (emergencyDeloadScheduled) "Разгрузка" else when (decision) {
    Decision.DECREASE_WEIGHT -> "Уменьшаем вес"
    Decision.INCREASE_WEIGHT -> "Увеличиваем вес"
    Decision.ADD_VOLUME -> "Увеличиваем объём"
    Decision.REDUCE_VOLUME -> "Уменьшаем объём"
    Decision.PLATEAU_RESET -> "Уменьшаем вес"
    Decision.DELOAD_DONE -> "Возвращаем рабочий объём"
    Decision.CALIBRATED -> "Начинаем рабочие подходы"
    Decision.STAGE_CEILING -> "Можно сменить рычаг"
    Decision.HOLD, Decision.NOT_PERFORMED -> "Держим"
}
