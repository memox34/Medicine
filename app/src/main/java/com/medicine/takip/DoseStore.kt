package com.medicine.takip

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.*

@Entity
data class Plan(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val amount: String,
    val days: Int,
    val times: String,
    val start: Long,
    val end: Long?,
    val active: Boolean = true,
    val generatedThrough: Long? = null,
    val effectiveFrom: Long = 0,
    val stockUnit: String? = null,
    val boxQuantity: Long? = null,
    val doseQuantity: Long? = null,
    val reportStart: Long? = null,
    val reportMonths: Int? = null,
    val reportPdfUri: String? = null
) {
    fun reportEnd(): LocalDate? {
        val startDay = reportStart ?: return null
        val months = reportMonths ?: return null
        return LocalDate.ofEpochDay(startDay).plusMonths(months.toLong())
    }
}

@Entity(indices = [Index("planId")])
data class StockBox(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val planId: Long,
    val quantity: Long,
    val openedAt: Long
)

data class StockBalance(val planId: Long, val balance: Long)

@Entity(indices = [Index(value = ["planId", "day", "minute"], unique = true)])
data class Dose(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val planId: Long,
    val day: Long,
    val minute: Int,
    val name: String,
    val amount: String,
    val state: String = PENDING,
    val snooze: Long? = null,
    val recordedAt: Long? = null,
    val notified: Boolean = false,
    val revision: Int = 0,
    val stockQuantity: Long? = null
) {
    fun scheduled(zone: ZoneId) = LocalDate.ofEpochDay(day).atStartOfDay()
        .plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()
    fun reminder(zone: ZoneId) = snooze ?: scheduled(zone)
    fun expires(zone: ZoneId): Long {
        val midnight = LocalDate.ofEpochDay(day + 1).atStartOfDay(zone).toInstant().toEpochMilli()
        return maxOf(midnight, (snooze ?: 0) + 60 * 60 * 1000)
    }
}

const val PENDING = "pending"
const val TAKEN = "taken"
const val SKIPPED = "skipped"
const val MISSED = "missed"
const val SNOOZE = "snooze"
const val UNDO = "undo"

@Dao
interface DoseDao {
    @Query("SELECT * FROM Plan ORDER BY name COLLATE NOCASE") fun observePlans(): Flow<List<Plan>>
    @Query("""
        SELECT Plan.id AS planId,
            COALESCE((SELECT SUM(quantity) FROM StockBox WHERE planId = Plan.id), 0) -
            COALESCE((SELECT SUM(stockQuantity) FROM Dose WHERE planId = Plan.id AND state = 'taken'), 0) AS balance
        FROM Plan WHERE stockUnit IS NOT NULL
    """)
    fun observeStock(): Flow<List<StockBalance>>
    @Query("SELECT * FROM Dose WHERE day BETWEEN :day AND :day + 1 OR state != 'pending' OR snooze IS NOT NULL ORDER BY day DESC, minute")
    fun observeDoses(day: Long): Flow<List<Dose>>
    @Query("SELECT * FROM Plan WHERE active = 1") suspend fun activePlans(): List<Plan>
    @Query("SELECT * FROM Dose WHERE state = 'pending'") suspend fun pending(): List<Dose>
    @Query("SELECT * FROM Dose WHERE id = :id") suspend fun dose(id: Long): Dose?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertDoses(doses: List<Dose>)
    @Insert suspend fun insertPlan(plan: Plan): Long
    @Insert suspend fun insertBox(box: StockBox)
    @Query("SELECT * FROM Plan WHERE id = :id") suspend fun plan(id: Long): Plan?
    @Query("SELECT EXISTS(SELECT 1 FROM Plan WHERE reportPdfUri = :uri)")
    suspend fun isReportPdfLinked(uri: String): Boolean
    @Update suspend fun updatePlan(plan: Plan)
    @Update suspend fun updateDose(dose: Dose)
    @Delete suspend fun deleteDoses(doses: List<Dose>)
    @Query("SELECT id FROM Dose WHERE planId = :planId AND state = 'pending'")
    suspend fun pendingIds(planId: Long): List<Long>
    @Query("DELETE FROM Dose WHERE planId = :planId") suspend fun deletePlanDoses(planId: Long)
    @Query("DELETE FROM StockBox WHERE planId = :planId") suspend fun deletePlanBoxes(planId: Long)
    @Query("DELETE FROM Plan WHERE id = :planId") suspend fun deletePlan(planId: Long)
}

@Database(entities = [Plan::class, Dose::class, StockBox::class], version = 4, exportSchema = false)
abstract class DoseDatabase : RoomDatabase() {
    abstract fun dao(): DoseDao
}

class DoseStore private constructor(private val context: Context) {
    private val db = Room.databaseBuilder(context, DoseDatabase::class.java, "medicine.db")
        .addMigrations(stockMigration, reportMigration, reportPdfMigration).build()
    val dao = db.dao()
    private val lock = Mutex()

    suspend fun save(plan: Plan, initialStock: Long? = null, persistPdf: Boolean = false): Boolean = lock.withLock {
        val previous = dao.plan(plan.id)
        if (plan.id != 0L && previous == null) return@withLock false
        val pdf = plan.reportPdfUri
        if (persistPdf && pdf != null) {
            try {
                context.contentResolver.takePersistableUriPermission(Uri.parse(pdf), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                return@withLock false
            }
        }
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val obsolete = db.withTransaction {
            val current = plan.copy(generatedThrough = null, effectiveFrom = now)
            val planId = if (previous == null) dao.insertPlan(current) else plan.id
            if (initialStock != null && previous?.stockUnit == null) {
                dao.insertBox(StockBox(planId = planId, quantity = initialStock, openedAt = now))
            }
            if (previous == null) {
                emptyList()
            } else {
                val pending = dao.pending().filter { it.planId == plan.id }
                val future = pending.filter { it.scheduled(zone) >= now && it.snooze == null }
                dao.deleteDoses(future)
                if (initialStock != null && previous.stockUnit == null) {
                    val retained = pending - future.toSet()
                    retained.filter { now < it.expires(zone) }.forEach {
                        dao.updateDose(it.copy(amount = plan.amount, stockQuantity = plan.doseQuantity))
                    }
                }
                dao.updatePlan(current)
                future
            }
        }
        previous?.reportPdfUri?.takeIf { it != pdf }?.let { releaseReportPdf(it) }
        obsolete.forEach { Reminders.dismiss(context, it.id) }
        reconcile(now, zone)
        true
    }

    suspend fun openBox(planId: Long, quantity: Long) = lock.withLock {
        val plan = dao.plan(planId)
        if (plan?.stockUnit != null && quantity > 0) {
            dao.insertBox(StockBox(planId = planId, quantity = quantity, openedAt = System.currentTimeMillis()))
        }
    }

    suspend fun delete(planId: Long) = lock.withLock {
        val pdf = dao.plan(planId)?.reportPdfUri
        val pending = db.withTransaction {
            val ids = dao.pendingIds(planId)
            dao.deletePlanDoses(planId)
            dao.deletePlanBoxes(planId)
            dao.deletePlan(planId)
            ids
        }
        pdf?.let { releaseReportPdf(it) }
        pending.forEach { Reminders.dismiss(context, it) }
        reconcile(System.currentTimeMillis(), ZoneId.systemDefault())
    }

    private suspend fun releaseReportPdf(uri: String) {
        if (!dao.isReportPdfLinked(uri)) {
            try {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // The document provider has already revoked access.
            }
        }
    }

    suspend fun act(id: Long, revision: Int, action: String, correction: Boolean = false) = lock.withLock {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val dose = dao.dose(id)
        if (dose != null && dose.revision == revision &&
            ((dose.state == PENDING && now >= dose.scheduled(zone) && now < dose.expires(zone)) ||
                (correction && dose.state != PENDING && action != SNOOZE))) {
            val updated = when (action) {
                TAKEN, SKIPPED -> dose.copy(state = action, snooze = null, recordedAt = now)
                SNOOZE -> dose.copy(snooze = now + 15 * 60 * 1000, notified = false)
                UNDO -> if (correction) {
                    dose.copy(state = if (now < dose.expires(zone)) PENDING else MISSED, recordedAt = null)
                } else return@withLock
                else -> return@withLock
            }
            dao.updateDose(updated.copy(revision = dose.revision + 1))
            Reminders.dismiss(context, id)
        }
        reconcile(now, zone)
    }

    suspend fun refresh() = lock.withLock {
        reconcile(System.currentTimeMillis(), ZoneId.systemDefault())
    }

    private suspend fun reconcile(now: Long, zone: ZoneId) {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        val horizon = today + 7
        db.withTransaction {
            for (plan in dao.activePlans()) {
                val first = maxOf(plan.start, (plan.generatedThrough ?: (today - 1)) + 1)
                val last = minOf(plan.end ?: horizon, horizon)
                if (first > last) continue
                val minutes = plan.times.split(",").map(String::toInt)
                for (day in first..last) {
                    val weekday = LocalDate.ofEpochDay(day).dayOfWeek.value - 1
                    if (plan.days and (1 shl weekday) == 0) continue
                    val doses = minutes.map { Dose(planId = plan.id, day = day, minute = it,
                        name = plan.name, amount = plan.amount, stockQuantity = plan.doseQuantity) }
                    dao.insertDoses(doses.filter {
                        // Include the current minute when a program is saved.
                        it.scheduled(zone) >= plan.effectiveFrom / 60_000 * 60_000
                    })
                }
                dao.updatePlan(plan.copy(generatedThrough = last))
            }
        }
        var next = LocalDate.ofEpochDay(today + 1).atStartOfDay(zone).toInstant().toEpochMilli()
        for (dose in dao.pending()) {
            val expires = dose.expires(zone)
            if (now >= expires) {
                dao.updateDose(dose.copy(state = MISSED, revision = dose.revision + 1))
                Reminders.dismiss(context, dose.id)
                continue
            }
            next = minOf(next, expires)
            if (dose.notified) continue
            val reminder = dose.reminder(zone)
            if (reminder <= now) {
                if (Reminders.show(context, dose)) dao.updateDose(dose.copy(notified = true))
            } else {
                next = minOf(next, reminder)
            }
        }
        Reminders.schedule(context, next)
    }

    companion object {
        @Volatile private var instance: DoseStore? = null
        fun get(context: Context): DoseStore = instance ?: synchronized(this) {
            instance ?: DoseStore(context.applicationContext).also { instance = it }
        }
    }
}

private val stockMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Plan ADD COLUMN stockUnit TEXT")
        db.execSQL("ALTER TABLE Plan ADD COLUMN boxQuantity INTEGER")
        db.execSQL("ALTER TABLE Plan ADD COLUMN doseQuantity INTEGER")
        db.execSQL("ALTER TABLE Dose ADD COLUMN stockQuantity INTEGER")
        db.execSQL("""
            CREATE TABLE StockBox (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                planId INTEGER NOT NULL,
                quantity INTEGER NOT NULL,
                openedAt INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX index_StockBox_planId ON StockBox (planId)")
    }
}

private val reportMigration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Plan ADD COLUMN reportStart INTEGER")
        db.execSQL("ALTER TABLE Plan ADD COLUMN reportMonths INTEGER")
    }
}

private val reportPdfMigration = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Plan ADD COLUMN reportPdfUri TEXT")
    }
}
