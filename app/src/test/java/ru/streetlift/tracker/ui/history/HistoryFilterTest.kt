package ru.streetlift.tracker.ui.history

import org.junit.Assert.*
import org.junit.Test
import ru.streetlift.tracker.data.db.*
import java.time.*

class HistoryFilterTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val date = LocalDate.of(2026, 12, 20)
    private val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    private val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    private val session = SessionEntity(dayId = 1, dayName = "День 2", startedAt = start,
        roundNumber = 1, isDeload = false, alternating = true)
    private val log = SetLogEntity(sessionId = 1, exerciseId = 1, exerciseName = "Горизонт",
        setIndex = 1, weightKg = -5f, leverageStage = "А", reps = 5, rir = 1, isDeload = true, loggedAt = start)
    private fun row(time: Long) = HistoryRow(item = HistoryItem(session.copy(startedAt = time),
        listOf("А" to listOf(log), "Б" to listOf(log.copy(weightKg = 0f, leverageStage = "Б")))))

    @Test fun inclusiveLocalCalendarDays() {
        val f = HistoryFilter(from = date, until = date)
        assertFalse(f.accepts(row(start - 1), zone))
        assertTrue(f.accepts(row(start), zone))
        assertTrue(f.accepts(row(end - 1), zone))
        assertFalse(f.accepts(row(end), zone))
        assertTrue(f.copy(from = null).accepts(row(start - 1), zone))
        assertTrue(f.copy(until = null).accepts(row(end), zone))
    }

    @Test fun requireOneMatchingSet() {
        val f = HistoryFilter(kind = "Разгрузки", day = "День 2", exercise = "Горизонт", stage = "А", weight = -5f)
        assertTrue(f.accepts(row(start)))
        assertFalse(f.copy(weight = 0f).accepts(row(start)))
        assertTrue(f.copy(weight = 0f, stage = "Б").accepts(row(start)))
        assertFalse(f.copy(day = "День 1").accepts(row(start)))
        assertFalse(f.copy(exercise = "Вис").accepts(row(start)))
        assertFalse(f.copy(kind = "Пик").accepts(row(start)))
    }

    @Test fun skipHasADayButNoSets() {
        val skip = HistoryRow(skip = SkipEntity(dayId = 1, dayName = "День 2", skippedAt = start, roundNumber = 1))
        val f = HistoryFilter(day = "День 2", kind = "Пропуски")
        assertTrue(f.accepts(skip))
        assertFalse(f.accepts(row(start)))
        assertFalse(f.copy(kind = "Все", exercise = "Горизонт").accepts(skip))
    }
}
