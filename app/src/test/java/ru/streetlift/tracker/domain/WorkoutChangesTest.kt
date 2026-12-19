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

    @Test fun leverTransitionRecognizesAdjacentDynamics() {
        val hold = a.copy(id = 3, name = "Удержание переднего виса", type = ExerciseType.STATIC_HOLD, metric = Metric.SECONDS)
        assertEquals(300, WorkoutPlanner.restBetween(a, hold, plan, false))
        assertEquals(240, WorkoutPlanner.restBetween(b, hold, plan, false))
        assertEquals(180, WorkoutPlanner.restBetween(hold, hold, plan, false))
    }

    @Test fun reserveAndStaticInput() {
        val high = plan.copy(repsMin = 15, repsMax = 20, rirMin = 2, rirMax = 2)
        assertEquals(listOf(4, 3, 3, 2), (1..4).map { high.rirForSet(it, 4) })
        assertEquals(2, high.rirForSet(1, 4, seconds = true))
        assertEquals(1, plan.rirForSet(3, 3))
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
        assertEquals(Decision.HOLD, decision(high, 4, 3, 3, 1))
    }
}
