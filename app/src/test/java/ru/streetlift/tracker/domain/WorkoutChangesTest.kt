package ru.streetlift.tracker.domain

import org.junit.Assert.*
import org.junit.Test
import ru.streetlift.tracker.data.db.*
import ru.streetlift.tracker.data.repo.reminderTomorrow
import ru.streetlift.tracker.timer.parseResult
import ru.streetlift.tracker.workout.*

class WorkoutChangesTest {
    private val plan = SessionPlan(0f, 3, 5, 8, 5, 1, 2, false, false)
    private val a = ExerciseEntity(id = 1, dayId = 1, position = 0, name = "Подтягивания в переднем висе",
        type = ExerciseType.HEAVY_LEVER, minSets = 4, maxSets = 4, minReps = 5, maxReps = 8,
        targetRirMin = 1, targetRirMax = 2, weightStep = 1.25f, plannedSets = 3, targetReps = 5,
        stageGroup = StageGroups.LEVER)
    private val b = a.copy(id = 2, name = "Отжимания", stageGroup = null)
    private val day = SessionEntity(dayId = 1, dayName = "День", startedAt = 0, roundNumber = 1,
        isDeload = false, alternating = true)
    private val log = SetLogEntity(sessionId = 1, exerciseId = 1, exerciseName = a.name, setIndex = 1,
        weightKg = 0f, reps = 6, rir = 2, isDeload = false, loggedAt = 0)

    @Test fun reminderUsesDateSent() {
        assertEquals(101L, reminderTomorrow(100, 99, 100))
        assertEquals(101L, reminderTomorrow(100, null, 101))
        assertNull(reminderTomorrow(100, 101, 101))
        assertNull(reminderTomorrow(100, 102, 100))
        assertNull(reminderTomorrow(100, 100, 102))
    }

    @Test fun previousRestKeepsLogAndUsesPairing() {
        fun state(logs: List<SetLogEntity>) = WorkoutPlanner.compute(day, listOf(a, b),
            mapOf(1L to plan, 2L to plan), logs, emptyMap(), emptyMap(), false)
        assertNull(state(emptyList()).previousRest())
        assertEquals(150, state(emptyList()).restAfterCurrent())
        assertEquals(150, state(listOf(log)).previousRest())
        assertEquals(1, state(listOf(log)).doneSets)
    }

    @Test fun peakIsStraightAndPreservesTaperVolume() {
        val peak = plan.copy(isPeakTarget = true, peakPhase = PeakPhase.TONUS, sets = 2)
        val r = WorkoutPlanner.compute(day.copy(peakIds = "1"), listOf(a.copy(type = ExerciseType.HYPERTROPHY_PUMP), b, b.copy(id = 3)),
            mapOf(1L to peak, 2L to plan, 3L to plan), emptyList(), emptyMap(), emptyMap(), false)
        assertEquals(2, r.current!!.plannedCount)
        assertEquals(240, r.restAfterCurrent())
    }

    @Test fun leverTransitionUsesOrdinaryRest() {
        val hold = a.copy(id = 3, name = "Удержание переднего виса", type = ExerciseType.STATIC_HOLD, metric = Metric.SECONDS)
        val r = WorkoutPlanner.compute(day, listOf(a, hold), mapOf(1L to plan, 3L to plan),
            emptyList(), emptyMap(), emptyMap(), false)
        assertEquals(listOf(240, 240, 240, 180, 180), r.rows.filterIsInstance<StepRow.Rest>().map { it.seconds })
    }

    @Test fun lastSetAlwaysHasZeroReserve() {
        val modes = listOf(plan, plan.copy(isDeload = true, rirMin = 3, rirMax = 4),
            plan.copy(isCalibration = true, rirMin = 2), plan.copy(heightCm = 60)) +
            PeakPhase.values().map { plan.copy(peakPhase = it) }
        for (p in modes) for (seconds in listOf(false, true)) {
            assertEquals(0, p.rirForSet(1, 1, seconds))
            assertEquals(0, p.rirForSet(3, 3, seconds))
            assertTrue(p.rirLabel(3, 3, seconds).contains("RIR 0"))
            assertTrue(p.rirSummary(seconds).endsWith("→ 0"))
            assertTrue(p.rirForSet(2, 3, seconds) > 0)
        }
        assertEquals("RIR 2 → 1 → 0", plan.rirSummary(false))
    }

    @Test fun reserveDeclinesEvenlyToZero() {
        val high = plan.copy(repsMin = 15, repsMax = 20, rirMin = 2, rirMax = 2)
        assertEquals("RIR 4 → 3 → 2 → 1 → 0", high.copy(sets = 5).rirSummary(false))
        assertEquals("RIR 2 → 1 → 0", high.rirSummary(true))
        assertEquals("RIR 3 → 2 → 1 → 0", high.copy(sets = 4, isDeload = true, rirMin = 3).rirSummary(false))
        for (count in 2..15) for (p in listOf(plan, high)) {
            val targets = (1..count).map { p.rirForSet(it, count) }
            assertEquals(1, targets.count { it == 0 })
            assertEquals(0, targets.last())
            val drops = targets.zipWithNext { a, b -> a - b }
            assertTrue(drops.all { it >= 0 })
            assertTrue(drops.maxOrNull()!! - drops.minOrNull()!! <= 1)
        }
    }

    @Test fun bothSidesUseActualSetCount() {
        fun state(n: Int, extra: Int) = WorkoutPlanner.compute(day, listOf(a), mapOf(1L to plan),
            List(n) { log.copy(setIndex = it / 2 + 1, loggedAt = it.toLong()) },
            mapOf(1L to extra), emptyMap(), false, mapOf(1L to "L"))
        assertEquals(0, state(4, 0).defaults.rir)
        assertEquals(0, state(5, 0).defaults.rir)
        assertTrue(state(4, 1).defaults.rir > 0)
        assertEquals(0, state(6, 1).defaults.rir)
        assertEquals(0, state(7, 1).defaults.rir)
    }

    @Test fun reserveAndStaticInput() {
        val high = plan.copy(repsMin = 15, repsMax = 20, rirMin = 2, rirMax = 2)
        assertEquals(listOf(4, 3, 1, 0), (1..4).map { high.rirForSet(it, 4) })
        assertEquals(2, high.rirForSet(1, 4, seconds = true))
        assertEquals(0, plan.rirForSet(3, 3))
        assertEquals(8, parseResult("8,99", true))
        assertEquals(8, parseResult("8.99", true))
        assertNull(parseResult("8.99", false))
    }

    @Test fun reserveDependsOnOrderAndRange() {
        fun decision(config: ExerciseConfig, vararg reserve: Int) = ProgressionEngine.computeNext(
            config, PlanState(0f, reserve.size, config.maxReps),
            reserve.map { SetResult(0f, config.maxReps, it) }, false,
        ).decision
        val low = ExerciseConfig(3, 3, 5, 8, 1, 2, 1.25f)
        val high = ExerciseConfig(4, 4, 15, 20, 2, 2, 1.25f)
        assertEquals(Decision.INCREASE_WEIGHT, decision(low, 2, 2, 2))
        assertEquals(Decision.HOLD, decision(high, 2, 2, 2, 2))
        assertEquals(Decision.INCREASE_WEIGHT, decision(high, 4, 3, 3, 2))
        assertEquals(Decision.INCREASE_WEIGHT, decision(high, 3, 3, 3, 2))
        assertEquals(Decision.HOLD, decision(high, 2, 3, 3, 4))
        assertEquals(Decision.INCREASE_WEIGHT, decision(high, 4, 3, 1, 0))
        assertEquals(Decision.INCREASE_WEIGHT, decision(low, 2, 1, 0))
        assertEquals(Decision.INCREASE_WEIGHT, decision(low.copy(isSeconds = true, targetRirMin = 2), 2, 1, 0))
        assertEquals(Decision.HOLD, decision(low, 2, 0, 0))
        assertEquals(Decision.REDUCE_VOLUME, decision(low, 0, 0, 0))
    }

    @Test fun previousRulesCanStillIdentifyUneditedPlans() {
        val config = ExerciseConfig(3, 3, 5, 8, 1, 2, 1.25f)
        fun decision(rule: ReserveRule, last: Int) = ProgressionEngine.computeNext(
            config, PlanState(0f, 3, 8), listOf(1, 1, last).map { SetResult(0f, 8, it) },
            false, reserveRule = rule,
        ).decision
        assertEquals(Decision.INCREASE_WEIGHT, decision(ReserveRule.UNIFORM, 1))
        assertEquals(Decision.HOLD, decision(ReserveRule.BY_SET, 1))
        assertEquals(Decision.HOLD, decision(ReserveRule.FINAL_FAILURE, 0))
        assertEquals(Decision.INCREASE_WEIGHT, decision(ReserveRule.LINEAR, 0))
    }
}
