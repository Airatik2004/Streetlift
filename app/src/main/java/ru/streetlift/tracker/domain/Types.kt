package ru.streetlift.tracker.domain

/** Тип упражнения — влияет на рекомендации таймера отдыха. */
enum class ExerciseType(val title: String) {
    EXPLOSIVE("Взрывная сила"),
    HEAVY_LEVER("Тяжёлая сила / рычаг"),
    HYPERTROPHY_PUMP("Многоповторка / закачка"),
    ACCESSORY("Подсобка / ноги"),
    STATIC_HOLD("Статика (удержание)"),
    ISOLATION("Изоляция / мелкие мышцы"),
}

/** Чем меряется подход: повторы или секунды удержания. */
enum class Metric { REPS, SECONDS }

/** Приоритет дней 2–4: что идёт первым. */
enum class Priority(val title: String, val genitive: String) {
    PRESS("Жим", "жима"), PULL("Тяга", "тяги");

    companion object {
        /** Чередование по мезоциклам: чётный — жим, нечётный — тяга (начинаем с жима). */
        fun forMeso(mesoIndex: Int): Priority = if (mesoIndex.mod(2) == 0) PRESS else PULL

        /** «Мезоцикл жима · цикл 3 из 5». */
        fun cycleLabel(priority: Priority, cycleInMeso: Int, total: Int = 5): String =
            "Мезоцикл ${priority.genitive} · цикл $cycleInMeso из $total"
    }
}

/**
 * Устаревший выбор приоритета (Жим / Тяга / Авто). Больше не используется — приоритет всегда
 * чередуется по мезоциклам; enum оставлен только ради колонки settings.priorityMode.
 */
enum class PriorityMode(val title: String) {
    PRESS("Жим"), PULL("Тяга"), AUTO("Авто");
}

object ProgramOrder {
    /** Порядок дня по приоритету мезоцикла: в днях 2–4 при «Тяге» первые два меняются местами. */
    fun <T> order(dayPosition: Int, items: List<T>, priority: Priority): List<T> =
        if (priority == Priority.PULL && dayPosition in 1..3 && items.size >= 2) {
            listOf(items[1], items[0]) + items.drop(2)
        } else items

    /**
     * Порядок дня с подводкой к пику: сначала выбранные для пика упражнения, потом остальные.
     * Внутри обеих групп — обычный порядок с учётом приоритета мезоцикла.
     * Невыбранные «всегда в конце» (задняя дельта) так и остаются в конце.
     */
    fun <T> order(dayPosition: Int, items: List<T>, priority: Priority, isPeak: (T) -> Boolean): List<T> {
        val (peak, rest) = order(dayPosition, items, priority).partition(isPeak)
        return peak + rest
    }
}

/** Ручное управление плановой разгрузкой на текущий круг. */
enum class DeloadOverride { AUTO, FORCE_ON, FORCE_OFF }

/** Статус упражнения: обычная прогрессия или подбор стартовых параметров на 1 круг. */
enum class ExerciseMode {
    ACTIVE, CALIBRATION, PAUSED, PAUSED_CALIBRATION,
    // Шаг уже снят после перерыва. До первого выполнения повторное включение не снимает ещё один.
    RETURNED, PAUSED_RETURNED;

    val paused: Boolean get() = this == PAUSED || this == PAUSED_CALIBRATION || this == PAUSED_RETURNED
    val working: Boolean get() = this == ACTIVE || this == RETURNED
}

/** Справочники стадий: у каждой группы упражнений свой упорядоченный список. */
object StageGroups {
    data class Stage(val name: String, val description: String)

    /** Горизонт, передний вис. */
    const val LEVER = "LEVER"
    /** Отжимания в стойке на руках. */
    const val HANDSTAND = "HANDSTAND"

    val lists: Map<String, List<Stage>> = mapOf(
        LEVER to listOf(
            Stage("Закрытый", "Колени прижаты к груди"),
            Stage("Полузакрытый", "Угол корпус–бедро 90° (колени на уровне таза)"),
            Stage("Ноги врозь (широкие, >60°)", "Прямые ноги разведены широко, больше 60°"),
            Stage("Полуоткрытый", "Угол корпус–бедро 180° (бедро в линию с корпусом), колени согнуты под 90° (голень ⊥ бедру)"),
            Stage("Ноги врозь (узкие, ~30°)", "Прямые ноги разведены немного, около 30°"),
            Stage("Фулл", "Прямые ноги вместе, тело в одной линии"),
        ),
        HANDSTAND to listOf(
            Stage("У стены", ""),
            Stage("Свободная (ноги врозь)", ""),
            Stage("Свободная (ноги вместе)", ""),
        ),
    )

    fun defaultFor(group: String): String? = when (group) {
        LEVER -> "Полуоткрытый"
        HANDSTAND -> "У стены"
        else -> lists[group]?.firstOrNull()?.name
    }

    /** Финальная стадия группы (Фулл / Свободная ноги вместе). */
    fun finalOf(group: String): String? = lists[group]?.lastOrNull()?.name

    /**
     * Резина недопустима: горизонт (отжимания и удержание) — резина крепится к опоре внизу,
     * и её помощь зависит от высоты опоры, прогресс на разных турниках несравним.
     */
    fun noBandsByName(name: String): Boolean = "горизонт" in name.lowercase()

    /** Группа по названию упражнения — для старых данных и импорта. */
    fun groupForName(name: String): String? {
        val n = name.lowercase()
        return when {
            "горизонт" in n -> LEVER
            "передн" in n && "вис" in n -> LEVER
            "стойке" in n -> HANDSTAND
            else -> null
        }
    }
}

/** Совместимость со старым кодом: шкала рычага. */
object LeverageStages {
    const val DEFAULT = "Полуоткрытый"
    val builtIn: List<StageGroups.Stage> get() = StageGroups.lists.getValue(StageGroups.LEVER)
}

/** Фазы подводки к старту (по числу дней до старта). */
enum class PeakPhase(val title: String) {
    NONE(""),
    PRE_PEAK("Предпик"),
    TAPER1("Тейпер 1"),
    TONUS("Тейпер 2 — тонус"),
    REST("Полный отдых перед стартом"),
}
