package ru.streetlift.tracker.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import ru.streetlift.tracker.data.backup.BackupJson
import ru.streetlift.tracker.data.db.AppDatabase
import ru.streetlift.tracker.data.db.SetLogEntity
import ru.streetlift.tracker.data.repo.WorkoutRepository

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class DiaryProgressionTest {
    private fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java,
    ).allowMainThreadQueries().build()

    @Test fun editingEarlierSetReplaysProgressWithoutAdvancingCalendar() = runBlocking {
        val db = database()
        try {
            val repo = WorkoutRepository(db)
            repo.ensureSeeded()
            val dao = db.programDao()
            val ex = dao.getAllExercises().first { it.name == "Подтягивания" }
            suspend fun workout(reps: Int): Long {
                val session = repo.startSession(ex.dayId)
                repeat(ex.plannedSets) { i ->
                    repo.logSet(SetLogEntity(sessionId = session, exerciseId = ex.id,
                        exerciseName = ex.name, setIndex = i + 1, weightKg = 0f, reps = reps, rir = 2,
                        isDeload = false, loggedAt = System.currentTimeMillis() + i))
                }
                repo.finishSession(session)
                return session
            }
            val first = workout(ex.maxReps)
            assertEquals(ex.weightStep, dao.getExercise(ex.id)!!.weightKg, 0.001f)
            val second = workout(ex.minReps)
            val calendar = repo.getSettings()
            val set = db.sessionDao().getSets(first).first()
            repo.updateSet(set.copy(reps = ex.minReps))
            val snap = BackupJson.decodeRollback(repo.getSession(second)!!.rollback!!)
            assertEquals(0f, snap.exercises.first { it.id == ex.id }.weightKg, 0.001f)
            assertEquals(calendar, repo.getSettings())
            assertTrue(repo.deleteSession(second))
            assertEquals(0f, dao.getExercise(ex.id)!!.weightKg, 0.001f)
            repo.updateSet(set)
            assertEquals(ex.weightStep, dao.getExercise(ex.id)!!.weightKg, 0.001f)
            repo.deleteSet(set)
            assertEquals(0f, dao.getExercise(ex.id)!!.weightKg, 0.001f)
        } finally {
            db.close()
        }
    }

    @Test fun freeDiaryDoesNotRotateProgramOrMoveCalendar() = runBlocking {
        val db = database()
        try {
            val repo = WorkoutRepository(db)
            repo.ensureSeeded()
            val settings = repo.getSettings()
            repo.saveDiary(listOf(SetLogEntity(sessionId = 0, exerciseId = null, exerciseName = "Пистолетики",
                setIndex = 1, weightKg = 0f, reps = 10, rir = 2, isDeload = false, loggedAt = 1)), true)
            assertEquals(settings, repo.getSettings())
            assertNull(db.sessionDao().getLastAlt())
            assertTrue(db.sessionDao().getAllSets().single().isDeload)
            assertNull(db.sessionDao().getActive())
        } finally {
            db.close()
        }
    }
}
