package ru.streetlift.tracker.domain

/**
 * Прыжки на тумбу. Высота меняется только шагом 15 см (тумбы 15/30/45/60 ставятся друг на друга).
 *
 * Текущий план: 0 → 3 → 6 → 9 кг, затем +15 см без веса.
 * Если первый подход без веса не получился, возвращаемся на 15 см ниже с 9 кг в коридор 5–8.
 * С +9 кг 9+ в каждом подходе коридора 5–8 повышают высоту на следующей тренировке, 12+ в одном — сразу.
 * Ниже описаны старые правила для проверки снимков до перехода на подбор веса.
 *
 * Не взял новую высоту X — блок «пробивки» весом между двумя контрольными точками:
 * X−30 и X−15 (освоенная) с весами заходов по очереди: (X−30)+w1, (X−15)+w1, (X−30)+w2, (X−15)+w2 …,
 * затем X без веса. На каждом шаге 4 × 3 → 4 × 4 → 4 × 5.
 * Веса: 1-й блок 2,5 / 5 / 7,5; повторный на той же высоте 5 / 7,5 / 10 / 12,5; дальше 7,5 / 10 / 12,5 / 15.
 *
 * Не закрыл план — прогресс слишком быстрый: одна тренировка отката на то, что уже получалось
 * (та же высота с прошлым весом 4 × 5, либо на прыжок меньше), затем промежуточный вес
 * (посередине, кратно 1,25) 4 × 3 → 4 × 5, затем снова тот вес. Вторая неудача подряд — усталость:
 * следующая тренировка прыжков — разгрузка, после неё тот же план. Делить некуда — сразу разгрузка.
 *
 * Разгрузка: 3 × 3, на 15 см ниже, без веса.
 */
object Jumps {
    const val SETS = 4
    const val MIN_REPS = 3
    const val MAX_REPS = 5
    const val STEP_CM = 15
    const val MIN_CM = 15
    const val WEIGHT_STEP = 3f
    const val MAX_KG = 9f
    private val standardRange = MIN_REPS..MAX_REPS
    private val returnRange = 5..8
    private const val LEGACY_STEP = 1.25f
    private const val LEGACY_MAX_KG = 15f

    /** Веса заходов блока: 0 — первый блок на этой высоте, 1 — повторный, 2+ — дальше. */
    val BLOCK_WEIGHTS: List<List<Float>> = listOf(
        listOf(2.5f, 5f, 7.5f),
        listOf(5f, 7.5f, 10f, 12.5f),
        listOf(7.5f, 10f, 12.5f, 15f),
    )

    fun blockWeights(block: Int): List<Float> = BLOCK_WEIGHTS[block.coerceIn(0, BLOCK_WEIGHTS.lastIndex)]

    /** Шагов в блоке: по две высоты на каждый вес. */
    fun blockSteps(block: Int): Int = blockWeights(block).size * 2

    /** Округление высоты вниз до кратного 15, не ниже 15. */
    fun snapHeight(cm: Int): Int = ((cm / STEP_CM) * STEP_CM).coerceAtLeast(MIN_CM)

    data class State(
        /** Рабочая высота и вес текущего плана. */
        val heightCm: Int,
        val weightKg: Float = 0f,
        val reps: Int = MIN_REPS,
        /** Высота, которую пробиваем блоком (цель); null — обычный режим. */
        val plateauCm: Int? = null,
        /** Неудач подряд в текущей «пробивке» (0/1): вторая — усталость, разгрузка. */
        val fails: Int = 0,
        /** Номер блока на высоте [blockCm] (0 — первый). */
        val block: Int = 0,
        /** Высота, для которой был последний блок; повторное плато на ней — блок тяжелее. */
        val blockCm: Int? = null,
        /** Шаг внутри блока (0 — нижняя высота с первым весом). */
        val step: Int = 0,
        /** Текущая тренировка — откат на то, что уже получалось; после неё — [nextKg] × [nextReps]. */
        val rollback: Boolean = false,
        val nextKg: Float? = null,
        val nextReps: Int? = null,
        /** Идёт промежуточный вес; после 4 × 5 на нём — этот вес, 4 × 3. */
        val retryKg: Float? = null,
        /** Следующая тренировка прыжков — разгрузка (усталость). */
        val deloadNext: Boolean = false,
    ) {
        // В старых блоках с plateauCm всегда заполнен blockCm. Их снимки читаются по прежним правилам.
        val returning: Boolean get() = plateauCm == heightCm + STEP_CM && blockCm == null
        val range: IntRange get() = if (returning) returnRange else standardRange
        val requiredReps: Int get() = range.last + 1
        val fastReps: Int get() = (range.last * 3 + 1) / 2
        fun heightHint(): String = "Переход на ${heightCm + STEP_CM} см без веса. " +
            "С ${Fmt.weight(MAX_KG)} по $requiredReps+ во всех подходах — со следующей тренировки, " +
            "$fastReps+ в одном — со следующего подхода."

        fun forPlan(): State = copy(weightKg = snapWeight(weightKg), reps = reps.coerceIn(range))
    }

    /** Предыдущие правила нужны только для сверки сохранённого плана при правке истории. */
    enum class Rule { WEIGHTS_123, HEIGHT_124, HEIGHT_127, CURRENT }

    data class Log(val heightCm: Int, val weightKg: Float, val reps: Int)

    data class Result(val state: State, val message: String)

    val load = LoadScale(WEIGHT_STEP, emptyList())
    private val legacyLoad = LoadScale(LEGACY_STEP, emptyList())

    /** Приводим только план к новой шкале. Старые положительные веса начинаются с +3 кг. */
    fun snapWeight(kg: Float): Float =
        if (kg <= 0f) 0f else load.snapManual(kg.coerceAtMost(MAX_KG)).coerceAtLeast(WEIGHT_STEP)

    fun lighter(kg: Float): Float = ((kotlin.math.ceil(kg / WEIGHT_STEP) - 1f) * WEIGHT_STEP).coerceIn(0f, MAX_KG)
    fun heavier(kg: Float): Float = ((kotlin.math.floor(kg / WEIGHT_STEP) + 1f) * WEIGHT_STEP).coerceIn(0f, MAX_KG)

    private fun afterSet(last: Log, range: IntRange, canRaise: Boolean): Float = when {
        last.reps < range.first -> lighter(last.weightKg)
        canRaise && exceedsPlan(last.reps, range.last) -> heavier(last.weightKg)
        else -> snapWeight(last.weightKg)
    }

    /** Первая попытка на высоте без веса. В коридоре 5–8 повторно высоту не снижаем. */
    private fun fallback(base: State, first: Log): State? {
        if (base.returning || base.weightKg != 0f || first.weightKg != 0f || first.reps >= MIN_REPS ||
            first.heightCm != base.heightCm || first.heightCm - STEP_CM < MIN_CM) return null
        return State(first.heightCm - STEP_CM, MAX_KG, returnRange.first, plateauCm = first.heightCm)
    }

    /** Подходы с [start] относятся к последней выбранной высоте. */
    private data class Segment(val state: State, val start: Int = 0)

    // Общий расчёт для следующего подхода, завершения тренировки и пересчёта истории.
    private fun segment(base: State, logs: List<Log>, rule: Rule): Segment {
        var active = Segment(base)
        for ((index, log) in logs.withIndex()) {
            val work = active.state
            val next = when {
                (rule == Rule.CURRENT || rule == Rule.HEIGHT_127) && log.heightCm == work.heightCm && log.weightKg == MAX_KG &&
                    log.reps >= work.fastReps -> State(work.heightCm + STEP_CM)
                index == active.start -> fallback(work, log)
                else -> null
            }
            if (next != null) active = Segment(next, index + 1)
        }
        return active
    }

    fun nextSet(base: SessionPlan, state: State?, logs: List<Log>, canRaise: Boolean): SessionPlan {
        val last = logs.lastOrNull() ?: return base
        if (canRaise && !base.isCalibration && !base.isDeload && state != null) {
            val (work, start) = segment(state.forPlan(), logs, Rule.CURRENT)
            if (start > 0) {
                val kg = if (start == logs.size || last.heightCm != work.heightCm) work.weightKg
                    else afterSet(last, work.range, canRaise)
                return base.copy(heightCm = work.heightCm, weightKg = kg, repsMin = work.range.first,
                    repsMax = work.range.last, targetReps = work.reps)
            }
        }
        return base.copy(heightCm = last.heightCm.takeIf { it > 0 } ?: base.heightCm,
            weightKg = afterSet(last, base.repsMin..base.repsMax, canRaise))
    }

    /** Старую шкалу используем только для проверки снимков при редактировании истории. */
    fun byWeight(
        current: State?, logs: List<Log>, calibration: Boolean, deload: Boolean, canRaise: Boolean,
        rule: Rule = Rule.CURRENT,
    ): Result {
        val legacy123 = rule == Rule.WEIGHTS_123
        val saved = current ?: State(60)
        val base = if (legacy123) saved else saved.forPlan()
        if (logs.isEmpty()) return Result(base, "прыжков нет — план тот же")
        if (deload && !calibration) {
            val next = base.copy(deloadNext = false)
            return Result(next, "разгрузка — дальше ${describe(next)}")
        }
        val (work, start) = if (!legacy123 && !calibration && canRaise) segment(base, logs, rule) else Segment(base)
        val sets = logs.drop(start)
        if (sets.isEmpty()) {
            val last = logs.last()
            val reason = if (work.returning) "возвращаемся на ${describe(work)}"
                else "${last.reps} с ${Fmt.weight(last.weightKg)} → ${describe(work)} без веса"
            return Result(work, reason)
        }
        val last = sets.last()
        val height = if (calibration) snapHeight(last.heightCm.takeIf { it > 0 } ?: work.heightCm) else work.heightCm
        val goal = if (calibration) MIN_REPS else work.reps
        val range = if (legacy123 || calibration) standardRange else work.range
        // После возврата считаем все оставшиеся подходы в 5–8, если тренировка выполнена полностью.
        val full = sets.size >= SETS || (work.returning && logs.size >= SETS)
        val required = if (rule == Rule.HEIGHT_124 && !work.returning) MAX_REPS else work.requiredReps
        if (!legacy123 && !calibration && canRaise && full && sets.all {
                it.heightCm == height && it.weightKg == MAX_KG && it.reps >= required
            }) {
            val next = State(height + STEP_CM)
            return Result(next, "${sets.size} × $required+ с ${Fmt.weight(MAX_KG)} → ${describe(next)} без веса")
        }
        val kg = when {
            last.heightCm != height -> work.weightKg
            legacy123 -> legacyLoad.afterSet(last.weightKg, last.reps, standardRange, canRaise).coerceIn(0f, LEGACY_MAX_KG)
            rule == Rule.CURRENT && !calibration -> {
                if (sets.any { it.reps < range.first }) work.weightKg
                else maxOf(work.weightKg, afterSet(last, range, canRaise))
            }
            else -> afterSet(last, range, canRaise)
        }
        val closed = !calibration && full && sets.all {
            it.heightCm == height && it.weightKg == work.weightKg && it.reps >= goal && !exceedsPlan(it.reps, range.last)
        }
        val next = when {
            closed && goal < range.last -> State(height, kg, goal + 1)
            closed && canRaise && legacy123 && kg < LEGACY_MAX_KG -> State(height, legacyLoad.up(kg).coerceAtMost(LEGACY_MAX_KG))
            closed && canRaise && !legacy123 && kg < MAX_KG -> State(height, heavier(kg), range.first)
            else -> State(height, kg, goal)
        }.let { if (!legacy123 && !calibration && work.returning) it.copy(plateauCm = work.plateauCm) else it }
        return Result(next, "последний подход ${last.reps} при диапазоне ${range.first}–${range.last} → ${describe(next)}")
    }

    /** План тренировки: подходы, прыжков в подходе, высота и вес. Разгрузка — ниже и без веса. */
    fun plan(s: State, deload: Boolean): Triple<Int, Int, State> =
        if (deload) Triple(3, MIN_REPS, s.copy(heightCm = (s.heightCm - STEP_CM).coerceAtLeast(MIN_CM), weightKg = 0f, reps = MIN_REPS))
        else s.forPlan().let { Triple(SETS, it.reps, it) }

    /** Высота и вес шага [step] блока [block] при цели [target]. */
    fun stepPlan(target: Int, block: Int, step: Int): Pair<Int, Float> {
        val w = blockWeights(block)[step / 2]
        val h = if (step % 2 == 0) target - 2 * STEP_CM else target - STEP_CM
        return h.coerceAtLeast(MIN_CM) to w
    }

    /** Начать блок пробивки высоты [target]. */
    private fun startBlock(s: State, target: Int): State {
        val block = if (s.blockCm == target) (s.block + 1).coerceAtMost(BLOCK_WEIGHTS.lastIndex) else 0
        val (h, w) = stepPlan(target, block, 0)
        return State(h, w, MIN_REPS, plateauCm = target, block = block, blockCm = target, step = 0)
    }

    /** Вес, который на этой высоте уже получался до текущего шага блока (0 — без веса). */
    private fun prevWeight(s: State): Float {
        if (s.plateauCm == null) return 0f
        val k = s.step / 2
        return if (k == 0) 0f else blockWeights(s.block)[k - 1]
    }

    /** Итог тренировки → следующее состояние. */
    fun next(s: State, logs: List<Log>, deload: Boolean, adaptive: Boolean = true): Result {
        if (logs.isEmpty()) return Result(s, "прыжков нет — план тот же")
        if (deload) return Result(s.copy(deloadNext = false), "разгрузка — дальше прежний план: ${describe(s)}")
        val done = logs.size >= SETS && logs.all {
            it.reps >= s.reps && it.heightCm >= s.heightCm && it.weightKg >= s.weightKg - 0.01f
        }
        if (!done) return onFail(s)
        val last = logs.last().reps
        if (adaptive && !s.rollback && s.reps < MAX_REPS && exceedsPlan(last, s.reps)) {
            val n = if (exceedsPlan(last, MAX_REPS)) onSuccess(s.copy(reps = MAX_REPS))
                else s.copy(reps = MAX_REPS, fails = 0)
            return Result(n, "последний подход $last при цели ${s.reps} → ${describe(n)}")
        }
        val n = onSuccess(s)
        return Result(n, "закрыто → ${describe(n)}")
    }

    private fun onSuccess(s: State): State {
        val h = s.heightCm
        // Откат получился — дальше то, что запланировали после него
        if (s.rollback) {
            return s.copy(rollback = false, weightKg = s.nextKg ?: s.weightKg, reps = s.nextReps ?: MIN_REPS, nextKg = null, nextReps = null)
        }
        // Промежуточный вес: 4 × 3 → 4 × 5, потом тот вес, что не получился
        if (s.retryKg != null) {
            return if (s.reps < MAX_REPS) s.copy(reps = s.reps + 1)
            else s.copy(weightKg = s.retryKg, reps = MIN_REPS, retryKg = null)
        }
        // Обычный шаг закрыт — неудачи забыты
        val ok = s.copy(fails = 0)
        if (ok.reps < MAX_REPS) return ok.copy(reps = ok.reps + 1)
        val target = ok.plateauCm
        if (target == null) {
            // Без веса 4 × 5 — выше на 15 см; новая высота выше прошлого плато — блоки с нуля
            val nh = h + STEP_CM
            return State(nh, 0f, MIN_REPS, block = if (ok.blockCm != null && nh > ok.blockCm) 0 else ok.block,
                blockCm = if (ok.blockCm != null && nh > ok.blockCm) null else ok.blockCm)
        }
        val nextStep = ok.step + 1
        if (nextStep < blockSteps(ok.block)) {
            val (nh, nw) = stepPlan(target, ok.block, nextStep)
            return ok.copy(heightCm = nh, weightKg = nw, reps = MIN_REPS, step = nextStep)
        }
        // Блок пройден — пробуем цель без веса
        return State(target, 0f, MIN_REPS, block = ok.block, blockCm = target)
    }

    private fun onFail(s: State): Result {
        // Вторая неудача подряд — усталость: разгрузка, после неё тот же план
        if (s.fails >= 1) {
            return Result(s.copy(fails = 0, deloadNext = true), "второй раз не закрыто — усталость: следующая тренировка прыжков — разгрузка, потом ${describe(s)}")
        }
        // Новая высота без веса не взята — блок пробивки весом
        if (s.plateauCm == null && s.weightKg <= 0f && s.reps == MIN_REPS && !s.rollback && s.retryKg == null &&
            s.heightCm - STEP_CM >= MIN_CM
        ) {
            val n = startBlock(s, s.heightCm)
            return Result(n, "${s.heightCm} см не взяты — блок с весом: ${describe(n)}")
        }
        // Не хватило прыжков — откат на прыжок меньше, потом снова
        if (s.reps > MIN_REPS) {
            val n = s.copy(fails = 1, rollback = true, reps = s.reps - 1, nextKg = s.weightKg, nextReps = s.reps)
            return Result(n, "не закрыто — откат: ${describe(n)}, потом снова ${s.reps} прыжка")
        }
        // Новый вес не пошёл — откат на прошлый вес, потом промежуточный
        val failedKg = s.retryKg ?: s.weightKg
        val base = if (s.retryKg != null) s.weightKg else prevWeight(s)
        val mid = Math.round((base + failedKg) / 2f / LEGACY_STEP) * LEGACY_STEP
        if (failedKg > 0f && mid > base + 0.01f && mid < failedKg - 0.01f && !s.rollback) {
            val n = s.copy(
                fails = 1, rollback = true, weightKg = base, reps = MAX_REPS,
                nextKg = mid, nextReps = MIN_REPS, retryKg = failedKg,
            )
            return Result(n, "не закрыто — откат: ${describe(n)}, потом промежуточный ${Fmt.weight(mid)}")
        }
        // Делить некуда — разгрузка
        return Result(s.copy(fails = 0, deloadNext = true), "не закрыто — следующая тренировка прыжков — разгрузка, потом ${describe(s)}")
    }

    /** Старые снимки калибровки: максимальная высота, где были прыжки (кратно 15), без веса. */
    fun fromCalibration(logs: List<Log>, current: State?, adaptive: Boolean = true): State {
        val h = logs.filter { it.reps > 0 }.maxOfOrNull { it.heightCm } ?: current?.heightCm ?: 60
        val base = State(snapHeight(h))
        val last = logs.lastOrNull() ?: return base
        if (!adaptive || last.heightCm != h || last.weightKg < 0f) return base
        return when {
            exceedsPlan(last.reps, MAX_REPS) -> onSuccess(base.copy(reps = MAX_REPS))
            exceedsPlan(last.reps, MIN_REPS) -> base.copy(reps = MAX_REPS)
            else -> base
        }
    }

    fun describe(s: State): String =
        "${s.heightCm} см" + (if (s.weightKg > 0f) " + ${Fmt.weight(s.weightKg)}" else "") + " · $SETS × ${s.reps}" +
            when {
                s.rollback -> " (откат)"
                s.retryKg != null -> " (промежуточный)"
                else -> ""
            } +
            (if (s.returning) " · ${returnRange.first}–${returnRange.last} · ${s.heightHint()}"
            else s.plateauCm?.let { " · блок ${s.block + 1}, шаг ${s.step + 1} из ${blockSteps(s.block)}, цель $it см" } ?: "") +
            (if (s.deloadNext) " · сначала разгрузка" else "")
}

/**
 * План прыжков на тренировку поверх общего плана [base] (разгрузка/подводка из него).
 * Высота не задана — калибровка на выбранной высоте, первый подход без веса.
 */
fun jumpPlan(state: Jumps.State?, base: SessionPlan): SessionPlan {
    if (state == null || base.isCalibration) {
        return base.copy(
            weightKg = 0f, sets = 3, repsMin = Jumps.MIN_REPS, repsMax = Jumps.MAX_REPS, targetReps = Jumps.MIN_REPS,
            rirMin = 2, rirMax = 2, isCalibration = true, heightCm = state?.heightCm,
        )
    }
    val (sets, reps, s) = Jumps.plan(state, base.isDeload || state.deloadNext)
    val range = if (base.isDeload || state.deloadNext) Jumps.MIN_REPS..Jumps.MAX_REPS else s.range
    return base.copy(
        weightKg = s.weightKg, sets = sets, repsMin = range.first, repsMax = range.last, targetReps = reps,
        rirMin = 2, rirMax = 2, heightCm = s.heightCm, isDeload = base.isDeload || state.deloadNext,
        isEmergencyDeload = base.isEmergencyDeload || (state.deloadNext && !base.isDeload),
    )
}
