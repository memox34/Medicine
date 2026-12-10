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
data class FamilyProfile(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

internal const val DEFAULT_PROFILE_NAME = "Ben"

internal fun List<FamilyProfile>.withPersonalProfile(): List<FamilyProfile> {
    val personal = firstOrNull { it.id == 0L } ?: FamilyProfile(name = DEFAULT_PROFILE_NAME)
    return listOf(personal) + filter { it.id != 0L }
}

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
    val reportPdfUri: String? = null,
    val usageNote: String? = null,
    @ColumnInfo(defaultValue = "0") val profileId: Long = 0,
    @ColumnInfo(defaultValue = "0") val manualTracking: Boolean = false,
    val stockCheckedAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    val continuousUse: Boolean? = null
) {
    fun isContinuous() = continuousUse ?: (reportStart != null)
    fun doseSlots() = times.split(",").map(String::toInt)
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
    val openedAt: Long,
    @ColumnInfo(defaultValue = "0") val isCorrection: Boolean = false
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
    @get:Ignore
    val hasFixedTime: Boolean get() = minute >= 0
    fun scheduled(zone: ZoneId) = LocalDate.ofEpochDay(day).atStartOfDay()
        .plusMinutes(minute.coerceAtLeast(0).toLong()).atZone(zone).toInstant().toEpochMilli()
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

private const val STOCK_BALANCES = """
        SELECT Plan.id AS planId,
            COALESCE((SELECT SUM(quantity) FROM StockBox WHERE planId = Plan.id), 0) -
            COALESCE((SELECT SUM(stockQuantity) FROM Dose WHERE planId = Plan.id AND state = 'taken'), 0) AS balance
        FROM Plan WHERE stockUnit IS NOT NULL
    """

@Dao
interface DoseDao {
    @Query("""
        SELECT Dose.*, Plan.usageNote FROM Dose JOIN Plan ON Dose.planId = Plan.id
        WHERE Plan.profileId = :profileId AND Plan.archived = 0 AND Dose.state = 'pending'
        AND (Dose.day = :day OR (Dose.day < :day AND Dose.snooze IS NOT NULL))
    """)
    suspend fun widgetDoses(profileId: Long, day: Long): List<WidgetDose>
    @Query("""
        SELECT * FROM Appointment WHERE profileId = :profileId AND status = 'scheduled' AND day >= :day
        ORDER BY day, minute, id
    """)
    suspend fun widgetAppointments(profileId: Long, day: Long): List<Appointment>
    @Query("SELECT * FROM Appointment ORDER BY day, minute, id")
    fun observeAppointments(): Flow<List<Appointment>>
    @Query("SELECT * FROM Appointment WHERE status = 'scheduled' AND reminderMask != sentMask")
    suspend fun pendingAppointments(): List<Appointment>
    @Query("SELECT * FROM Appointment WHERE id = :id") suspend fun appointment(id: Long): Appointment?
    @Insert suspend fun insertAppointment(appointment: Appointment)
    @Update suspend fun updateAppointment(appointment: Appointment)
    @Query("SELECT * FROM FamilyProfile ORDER BY name COLLATE NOCASE") fun observeProfiles(): Flow<List<FamilyProfile>>
    @Query("SELECT * FROM FamilyProfile WHERE id = :id") suspend fun profile(id: Long): FamilyProfile?
    @Insert suspend fun insertProfile(profile: FamilyProfile): Long
    @Query("INSERT OR REPLACE INTO FamilyProfile (id, name) VALUES (:id, :name)")
    suspend fun setProfileName(id: Long, name: String)
    @Query("SELECT * FROM Plan ORDER BY name COLLATE NOCASE") fun observePlans(): Flow<List<Plan>>
    @Query(STOCK_BALANCES)
    fun observeStock(): Flow<List<StockBalance>>
    @Query(STOCK_BALANCES + " AND Plan.id = :planId")
    suspend fun stockBalance(planId: Long): StockBalance?
    @Query("SELECT * FROM Dose WHERE day BETWEEN :day AND :day + 1 OR state != 'pending' OR snooze IS NOT NULL ORDER BY day DESC, minute")
    fun observeDoses(day: Long): Flow<List<Dose>>
    @Query("SELECT * FROM Plan WHERE active = 1 AND manualTracking = 0 AND archived = 0")
    suspend fun activePlans(): List<Plan>
    @Query("SELECT * FROM Plan WHERE active = 1 AND archived = 0")
    suspend fun alertPlans(): List<Plan>
    @Query(STOCK_BALANCES)
    suspend fun stockBalances(): List<StockBalance>
    @Query("SELECT Plan.id FROM Plan JOIN (" + STOCK_BALANCES + ") stock ON stock.planId = Plan.id " +
        "WHERE COALESCE(Plan.continuousUse, Plan.reportStart IS NOT NULL) = 0 AND stock.balance <= 0")
    suspend fun depletedTemporaryIds(): List<Long>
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

@Database(entities = [Plan::class, Dose::class, StockBox::class, FamilyProfile::class, Appointment::class],
    version = 9, exportSchema = false)
abstract class DoseDatabase : RoomDatabase() {
    abstract fun dao(): DoseDao
}

class DoseStore private constructor(private val context: Context) {
    private val db = Room.databaseBuilder(context, DoseDatabase::class.java, "medicine.db")
        .addMigrations(stockMigration, reportMigration, reportPdfMigration, usageMigration, familyMigration,
            archiveMigration, appointmentMigration, continuousUseMigration).build()
    val dao = db.dao()
    private val lock = Mutex()

    suspend fun addProfile(name: String): Long = dao.insertProfile(FamilyProfile(name = name.trim()))

    suspend fun renameProfile(id: Long, name: String) = lock.withLock {
        val updated = name.trim()
        if (updated.isEmpty() || (id != 0L && dao.profile(id) == null)) return@withLock
        dao.setProfileName(id, updated)
        MedicineWidget.updateAll(context, dao, System.currentTimeMillis(), ZoneId.systemDefault())
    }

    suspend fun saveAppointment(appointment: Appointment) = lock.withLock {
        val previous = dao.appointment(appointment.id)
        if (appointment.id != 0L && previous == null) return@withLock
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val rescheduled = previous == null || previous.day != appointment.day ||
            previous.minute != appointment.minute || previous.status != appointment.status
        val changedMask = (previous?.reminderMask ?: 0) xor appointment.reminderMask
        var sentMask = if (rescheduled) 0 else checkNotNull(previous).sentMask and appointment.reminderMask
        for ((flag, minutes) in appointmentReminders) {
            if (appointment.reminderMask and flag != 0 && (rescheduled || changedMask and flag != 0) &&
                appointment.startsAt(zone) - minutes * 60_000L < now) sentMask = sentMask or flag
        }
        val current = appointment.copy(sentMask = sentMask)
        if (previous == null) dao.insertAppointment(current) else {
            dao.updateAppointment(current)
            Reminders.dismissAppointment(context, appointment.id)
        }
        reconcile(now, zone)
    }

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
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val modeChanged = previous != null && previous.times.startsWith("-") != plan.times.startsWith("-")
        val todayDay = today.toEpochDay()
        val obsolete = db.withTransaction {
            val effectiveFrom = if (modeChanged) today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                else maxOf(now, previous?.effectiveFrom ?: now)
            val current = plan.copy(generatedThrough = null, effectiveFrom = effectiveFrom,
                archived = previous?.archived ?: false,
                stockCheckedAt = if (initialStock != null || (plan.manualTracking && previous?.manualTracking != true))
                    now else previous?.stockCheckedAt)
            val planId = if (previous == null) dao.insertPlan(current) else plan.id
            if (initialStock != null && previous?.stockUnit == null) {
                dao.insertBox(StockBox(planId = planId, quantity = initialStock, openedAt = now))
            }
            if (previous == null) {
                emptyList()
            } else {
                val pending = dao.pending().filter { it.planId == plan.id }
                val future = pending.filter {
                    plan.manualTracking || (it.snooze == null && if (modeChanged && plan.active) it.day > todayDay
                    else it.scheduled(zone) >= now || (!it.hasFixedTime && it.day == todayDay)
                    )
                }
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
        db.withTransaction {
            val plan = dao.plan(planId)
            if (plan?.stockUnit != null && quantity > 0) {
                val now = System.currentTimeMillis()
                dao.insertBox(StockBox(planId = planId, quantity = quantity, openedAt = now))
                dao.updatePlan(plan.copy(stockCheckedAt = now))
            }
        }
        reconcile(System.currentTimeMillis(), ZoneId.systemDefault())
    }

    suspend fun correctStock(planId: Long, quantity: Long) = lock.withLock {
        if (quantity < 0) return@withLock
        db.withTransaction {
            val current = dao.stockBalance(planId)?.balance ?: return@withTransaction
            val plan = dao.plan(planId) ?: return@withTransaction
            val now = System.currentTimeMillis()
            val difference = quantity - current
            if (difference != 0L) {
                dao.insertBox(StockBox(planId = planId, quantity = difference,
                    openedAt = now, isCorrection = true))
            }
            dao.updatePlan(plan.copy(stockCheckedAt = now))
        }
        reconcile(System.currentTimeMillis(), ZoneId.systemDefault())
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

    suspend fun setArchived(planId: Long, archived: Boolean) = lock.withLock {
        val now = System.currentTimeMillis()
        val pending = db.withTransaction {
            val plan = dao.plan(planId) ?: return@withTransaction emptyList()
            if (plan.archived == archived) return@withTransaction emptyList()
            val doses = if (archived) dao.pending().filter { it.planId == planId } else emptyList()
            if (doses.isNotEmpty()) dao.deleteDoses(doses)
            dao.updatePlan(plan.copy(archived = archived, generatedThrough = null, effectiveFrom = now))
            doses
        }
        pending.forEach { Reminders.dismiss(context, it.id) }
        reconcile(now, ZoneId.systemDefault())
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

    suspend fun act(id: Long, revision: Int, action: String, correction: Boolean = false): Dose? = lock.withLock {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val dose = dao.dose(id)
        if (dose?.state == PENDING && dose.planId in dao.depletedTemporaryIds()) return@withLock null
        val before = if (dose != null && dose.revision == revision &&
            ((dose.state == PENDING && now >= dose.scheduled(zone) && now < dose.expires(zone)) ||
                (correction && dose.state != PENDING && action != SNOOZE))) {
            val updated = when (action) {
                TAKEN, SKIPPED -> dose.copy(state = action, snooze = null, recordedAt = now)
                SNOOZE -> if (dose.hasFixedTime) {
                    dose.copy(snooze = now + 15 * 60 * 1000, notified = false)
                } else return@withLock null
                UNDO -> if (correction) {
                    val plan = dao.plan(dose.planId)
                    val canReopen = now < dose.expires(zone) && plan != null && !plan.manualTracking && !plan.archived
                    dose.copy(state = if (canReopen) PENDING else MISSED, recordedAt = null)
                } else return@withLock null
                else -> return@withLock null
            }
            dao.updateDose(updated.copy(revision = dose.revision + 1))
            Reminders.dismiss(context, id)
            dose
        } else null
        reconcile(now, zone)
        before
    }

    suspend fun undoRecentDose(previous: Dose) = lock.withLock {
        val current = dao.dose(previous.id) ?: return@withLock
        val plan = dao.plan(current.planId) ?: return@withLock
        if (previous.state != PENDING || (current.state != TAKEN && current.state != SKIPPED) ||
            current.revision != previous.revision + 1 || plan.archived || plan.manualTracking) {
            return@withLock
        }
        dao.updateDose(current.copy(state = PENDING, snooze = previous.snooze,
            recordedAt = previous.recordedAt, notified = previous.notified, revision = current.revision + 1))
        reconcile(System.currentTimeMillis(), ZoneId.systemDefault())
    }

    suspend fun refresh() = lock.withLock {
        reconcile(System.currentTimeMillis(), ZoneId.systemDefault())
    }

    suspend fun exportBackup(uri: Uri) = lock.withLock { LocalBackup.write(context, db, uri) }

    suspend fun restoreBackup(uri: Uri) = lock.withLock {
        LocalBackup.restore(context, db, uri)
        context.getSystemService(android.app.NotificationManager::class.java).cancelAll()
        FollowUpAlerts.clearDeliveryState(context)
        MedicineWidget.resetProfiles(context)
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
                val minutes = plan.doseSlots()
                val firstEffectiveDay = Instant.ofEpochMilli(plan.effectiveFrom).atZone(zone).toLocalDate().toEpochDay()
                for (day in first..last) {
                    val weekday = LocalDate.ofEpochDay(day).dayOfWeek.value - 1
                    if (plan.days and (1 shl weekday) == 0) continue
                    val doses = minutes.map { Dose(planId = plan.id, day = day, minute = it,
                        name = plan.name, amount = plan.amount, stockQuantity = plan.doseQuantity) }
                    dao.insertDoses(doses.filter {
                        // Include the current minute when a program is saved.
                        if (it.hasFixedTime) it.scheduled(zone) >= plan.effectiveFrom / 60_000 * 60_000
                        else it.day >= firstEffectiveDay
                    })
                }
                dao.updatePlan(plan.copy(generatedThrough = last))
            }
        }
        var next = LocalDate.ofEpochDay(today + 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val depleted = dao.depletedTemporaryIds().toSet()
        val expiredWithoutStock = mutableListOf<Dose>()
        for (dose in dao.pending()) {
            val expires = dose.expires(zone)
            if (dose.planId in depleted) {
                if (dose.notified) Reminders.dismiss(context, dose.id)
                if (now >= expires) expiredWithoutStock.add(dose)
                else if (dose.notified) dao.updateDose(dose.copy(notified = false, revision = dose.revision + 1))
                continue
            }
            if (now >= expires) {
                dao.updateDose(dose.copy(state = MISSED, revision = dose.revision + 1))
                Reminders.dismiss(context, dose.id)
                continue
            }
            next = minOf(next, expires)
            if (dose.notified || !dose.hasFixedTime) continue
            val reminder = dose.reminder(zone)
            if (reminder <= now) {
                val profileName = dao.plan(dose.planId)?.profileId?.let { dao.profile(it)?.name }
                if (Reminders.show(context, dose, profileName)) dao.updateDose(dose.copy(notified = true))
            } else {
                next = minOf(next, reminder)
            }
        }
        if (expiredWithoutStock.isNotEmpty()) dao.deleteDoses(expiredWithoutStock)
        for (appointment in dao.pendingAppointments()) {
            val starts = appointment.startsAt(zone)
            if (starts <= now) continue
            var due = 0
            for ((flag, minutes) in appointmentReminders) {
                if (appointment.reminderMask and flag == 0 || appointment.sentMask and flag != 0) continue
                val reminder = starts - minutes * 60_000L
                if (reminder <= now) due = due or flag else next = minOf(next, reminder)
            }
            if (due != 0) {
                val owner = dao.profile(appointment.profileId)?.name ?: DEFAULT_PROFILE_NAME
                if (Reminders.showAppointment(context, appointment, owner)) {
                    dao.updateAppointment(appointment.copy(sentMask = appointment.sentMask or due))
                }
            }
        }
        Reminders.schedule(context, next)
        FollowUpAlerts.check(context, dao, now, zone)
        MedicineWidget.updateAll(context, dao, now, zone)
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

private val usageMigration = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Plan ADD COLUMN usageNote TEXT")
        db.execSQL("ALTER TABLE StockBox ADD COLUMN isCorrection INTEGER NOT NULL DEFAULT 0")
    }
}

private val familyMigration = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE FamilyProfile (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL)")
        db.execSQL("ALTER TABLE Plan ADD COLUMN profileId INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Plan ADD COLUMN manualTracking INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Plan ADD COLUMN stockCheckedAt INTEGER")
    }
}

private val archiveMigration = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Plan ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
    }
}

private val appointmentMigration = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE Appointment (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, profileId INTEGER NOT NULL,
                day INTEGER NOT NULL, minute INTEGER NOT NULL, hospital TEXT NOT NULL,
                department TEXT NOT NULL, doctor TEXT NOT NULL, note TEXT NOT NULL,
                status TEXT NOT NULL, reminderMask INTEGER NOT NULL, sentMask INTEGER NOT NULL
            )
        """.trimIndent())
    }
}

private val continuousUseMigration = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Plan ADD COLUMN continuousUse INTEGER")
    }
}
