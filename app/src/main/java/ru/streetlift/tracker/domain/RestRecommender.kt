package ru.streetlift.tracker.domain

data class RestRecommendation(val seconds: Int, val reason: String)

/** Рекомендации времени отдыха по типу упражнения и режиму подходов. */
object RestRecommender {
    const val DELOAD_CUT_SECONDS = 30

    fun between(
        type: ExerciseType, alternating: Boolean, plan: SessionPlan,
    ): RestRecommendation = when {
        plan.isPeakTarget -> RestRecommendation(240, "Пиковые подходы подряд · 4:00")
        else -> recommend(type, alternating, plan.isDeload)
    }

    fun recommend(type: ExerciseType, alternating: Boolean, deload: Boolean): RestRecommendation {
        val (base, reason) = when (type) {
            ExerciseType.HEAVY_LEVER, ExerciseType.HYPERTROPHY_PUMP, ExerciseType.EXPLOSIVE ->
                if (alternating) {
                    150 to "Чередование тяжёлых подходов: 2:30 + подход второго упражнения ≈ 5 мин отдыха для каждой группы мышц"
                } else if (type != ExerciseType.EXPLOSIVE) {
                    240 to "Прямые подходы · 4:00 на восстановление"
                } else {
                    210 to "Прямые взрывные подходы: 3:30–4:00, чтобы сохранить мощность"
                }
            ExerciseType.ACCESSORY ->
                150 to "Подсобка (ноги): 2:30 — крупные мышцы и суставы восстанавливаются дольше"
            ExerciseType.ISOLATION ->
                90 to "Изоляция: 1:30 — мелкая мышца восстанавливается быстро"
            ExerciseType.STATIC_HOLD ->
                180 to "Статика: 3:00 — удержание на пределе требует полного восстановления"
        }
        return if (deload) {
            RestRecommendation((base - DELOAD_CUT_SECONDS).coerceAtLeast(30), "$reason · разгрузка: −0:30")
        } else {
            RestRecommendation(base, reason)
        }
    }
}
