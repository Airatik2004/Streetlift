package ru.streetlift.tracker.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SettingsEntity::class,
        DayEntity::class,
        ExerciseEntity::class,
        SessionEntity::class,
        SetLogEntity::class,
        StageEntity::class,
        StageArchiveEntity::class,
        ManualRecordEntity::class,
        RunEntity::class,
        SkipEntity::class,
    ],
    version = 32,
    // Схемы версий — в app/schemas, по ним тест проверяет миграции
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun programDao(): ProgramDao
    abstract fun sessionDao(): SessionDao
    abstract fun statsDao(): StatsDao

    companion object {
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN strengthPlan TEXT")
            }
        }

        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN lastBestScore INTEGER")
            }
        }

        /** v30: пропущенные дни цикла с планом на момент пропуска. */
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `skipped_days` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`dayId` INTEGER, `dayName` TEXT NOT NULL, `skippedAt` INTEGER NOT NULL, `roundNumber` INTEGER NOT NULL, " +
                        "`cycleInMeso` INTEGER, `priority` TEXT, `isDeload` INTEGER NOT NULL, `altSlot` INTEGER, `plan` TEXT)",
                )
            }
        }

        /** v29: выход на пик в пауэрлифтинге — движение/сумма, ориентиры, начало подготовки. */
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN powerKind TEXT")
                db.execSQL("ALTER TABLE settings ADD COLUMN powerRefs TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE settings ADD COLUMN powerSince INTEGER")
            }
        }

        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN readiness INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v27: сторона в ручных рекордах односторонних упражнений. */
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE manual_records ADD COLUMN side TEXT")
            }
        }

        /** v26: дата рождения вместо года (возраст на день старта). */
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN birthDate INTEGER")
            }
        }

        /** v25: подготовка к забегу — дистанция, цель, пробежек в неделю, даты, база объёма. */
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN runDistM INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN runGoalSec INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN runPerWeek INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN runStart INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN runRace INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN runBaseKm REAL")
            }
        }

        /** v24: год рождения, режим выхода на пик (рекорды/соревнования), дисциплина и снимок оценок. */
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN birthYear INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN peakMode TEXT NOT NULL DEFAULT 'RECORDS'")
                db.execSQL("ALTER TABLE settings ADD COLUMN compDiscipline TEXT")
                db.execSQL("ALTER TABLE settings ADD COLUMN compPlan TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v23: описания стадий «Ноги врозь» — по углу, а не «под острым». */
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE leverage_stages SET description = ? WHERE builtIn = 1 AND name = ?",
                    arrayOf("Прямые ноги разведены широко, больше 60°", "Ноги врозь (широкие, >60°)"),
                )
                db.execSQL(
                    "UPDATE leverage_stages SET description = ? WHERE builtIn = 1 AND name = ?",
                    arrayOf("Прямые ноги разведены немного, около 30°", "Ноги врозь (узкие, ~30°)"),
                )
            }
        }

        /** v22: «День 2 · Горизонт + 1 рука» → «День 2 · Горизонт + П1Р» (программа и история). */
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val old = "День 2 · Горизонт + 1 рука"
                val new = "День 2 · Горизонт + П1Р"
                db.execSQL("UPDATE days SET name = ? WHERE name = ?", arrayOf(new, old))
                db.execSQL("UPDATE sessions SET dayName = ? WHERE dayName = ?", arrayOf(new, old))
            }
        }

        /** v21: плато — сброс и разгон, сдвиг коридора повторов. */
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN bestTotal INTEGER")
                db.execSQL("ALTER TABLE exercises ADD COLUMN stallRounds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE exercises ADD COLUMN resetWeight REAL")
                db.execSQL("ALTER TABLE exercises ADD COLUMN resetCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE exercises ADD COLUMN repShift INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v20: прыжки — шаг 15 см, блок пробивки весом, откат и промежуточный вес. */
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpBlock INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpBlockCm INTEGER")
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpStep INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpRollback INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpNextKg REAL")
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpNextReps INTEGER")
                db.execSQL("ALTER TABLE exercises ADD COLUMN jumpRetryKg REAL")
                // Старая высота с шагом 5 см — вниз до кратной 15, старое плато сбрасываем
                db.execSQL("UPDATE exercises SET heightCm = MAX(15, (heightCm / 15) * 15), plateauCm = NULL, weightKg = 0, targetReps = 3, declineStreak = 0 WHERE heightCm IS NOT NULL AND name = 'Прыжки на тумбу'")
            }
        }

        /** v19: у тренировки — цикл в мезоцикле и что выпало в Дне 1 (пистолетики/прыжки). */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN cycleInMeso INTEGER")
                db.execSQL("ALTER TABLE sessions ADD COLUMN altSlot INTEGER")
            }
        }

        /** v18: «Обратные разведения на заднюю дельту» → «Разведения на дельту» (программа, история, рекорды). */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val old = "Обратные разведения на заднюю дельту"
                val new = "Разведения на дельту"
                db.execSQL("UPDATE exercises SET name = ? WHERE name = ?", arrayOf(new, old))
                db.execSQL("UPDATE set_logs SET exerciseName = ? WHERE exerciseName = ?", arrayOf(new, old))
                db.execSQL("UPDATE stage_archive SET exerciseName = ? WHERE exerciseName = ?", arrayOf(new, old))
                db.execSQL("UPDATE manual_records SET exerciseName = ? WHERE exerciseName = ?", arrayOf(new, old))
            }
        }

        /** v17: прыжки на тумбу — высота. */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN heightCm INTEGER")
                db.execSQL("ALTER TABLE exercises ADD COLUMN plateauCm INTEGER")
                db.execSQL("ALTER TABLE set_logs ADD COLUMN heightCm INTEGER")
            }
        }

        /** v16: сторона подхода у односторонних упражнений. */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE set_logs ADD COLUMN side TEXT")
            }
        }

        /** v15: шаг веса 1,25 кг у всех упражнений. */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE exercises SET weightStep = 1.25")
            }
        }

        /** v14: напоминание вечером, если тренировка не сделана. */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN remindLate INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE settings ADD COLUMN remindLateMin INTEGER NOT NULL DEFAULT 1260")
            }
        }

        /** v13: рекорды вручную и пробежки. */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `manual_records` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`exerciseName` TEXT NOT NULL, `leverageStage` TEXT, `weightKg` REAL NOT NULL, `value` INTEGER NOT NULL, " +
                        "`isSeconds` INTEGER NOT NULL, `epochDay` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `runs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`startedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `route` TEXT NOT NULL)",
                )
            }
        }

        /** v12: напоминания о тренировке и пометка «после паузы» у тренировки. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN remindEve INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE settings ADD COLUMN remindEveMin INTEGER NOT NULL DEFAULT 1260")
                db.execSQL("ALTER TABLE settings ADD COLUMN remindDay INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE settings ADD COLUMN remindDayMin INTEGER NOT NULL DEFAULT 1020")
                db.execSQL("ALTER TABLE sessions ADD COLUMN afterPause INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE settings ADD COLUMN manualDay INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v11: набор резин (помощь в кг). Отрицательные веса приводятся к сочетаниям при запуске. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN bands TEXT NOT NULL DEFAULT '$DEFAULT_BANDS'")
            }
        }

        /**
         * v10: свой счётчик разгрузки у каждого упражнения и длина подводки к пику.
         * Счётчик берётся из общего номера цикла, чтобы ближайшая разгрузка не сдвинулась.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN deloadSessions INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE settings ADD COLUMN peakSpanDays INTEGER")
                // Сделано тренировок в мезоцикле = (циклов позади) × тренировок в цикле + уже сделанные в текущем
                db.execSQL(
                    """
                    UPDATE exercises SET deloadSessions = (
                        SELECT
                            (MIN(s.cycleInMeso, s.deloadEvery) - 1) * (CASE WHEN exercises.shareKey IS NULL THEN 1 ELSE 2 END)
                            + (SELECT COUNT(*) FROM exercises e2 JOIN days d ON d.id = e2.dayId
                               WHERE (e2.id = exercises.id OR (exercises.shareKey IS NOT NULL AND e2.shareKey = exercises.shareKey))
                                 AND d.position < s.currentDayIndex)
                        FROM settings s WHERE s.id = 1
                    )
                    """.trimIndent(),
                )
                // Разгрузочный цикл уже пройден целиком — новый мезоцикл
                db.execSQL(
                    """
                    UPDATE exercises SET deloadSessions = 0
                    WHERE deloadSessions >= (SELECT deloadEvery FROM settings WHERE id = 1) * (CASE WHEN shareKey IS NULL THEN 1 ELSE 2 END)
                    """.trimIndent(),
                )
                db.execSQL("UPDATE exercises SET deloadSessions = 0 WHERE deloadSessions IS NULL OR deloadSessions < 0")
            }
        }

        /** v9: пропуск плановой разгрузки и счётчик циклов со смены стадии. Данные сохраняются. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE exercises ADD COLUMN skipPlannedDeload INTEGER")
                db.execSQL("ALTER TABLE exercises ADD COLUMN cyclesSinceStage INTEGER NOT NULL DEFAULT 99")
            }
        }

        /** v4: снимок для отката тренировки. Данные сохраняются. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN rollback TEXT")
            }
        }

        /** v3: поля отмены пропуска дня. Данные сохраняются. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE settings ADD COLUMN undoDayIndex INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN undoCycleInMeso INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN undoCompletedRounds INTEGER")
                db.execSQL("ALTER TABLE settings ADD COLUMN undoOverride TEXT")
                db.execSQL("ALTER TABLE settings ADD COLUMN undoNextEpochDay INTEGER")
            }
        }

        /** Все миграции по порядку — их же прогоняет тест миграций. */
        val ALL_MIGRATIONS: Array<Migration> get() = arrayOf(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32)

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "streetlift.db")
                .addMigrations(*ALL_MIGRATIONS)
                // Самая первая сборка (v1) не сохраняется — пересоздаётся
                .fallbackToDestructiveMigration()
                .build()
    }
}
