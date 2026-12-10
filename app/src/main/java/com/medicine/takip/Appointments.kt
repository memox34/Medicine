package com.medicine.takip

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val APPOINTMENT_SCHEDULED = "scheduled"
private const val APPOINTMENT_COMPLETED = "completed"
private const val APPOINTMENT_CANCELED = "canceled"
private const val DAY_BEFORE = 1
private const val TWO_HOURS_BEFORE = 2
internal val appointmentReminders = listOf(DAY_BEFORE to 1440, TWO_HOURS_BEFORE to 120)
private val reminderLabels = listOf(DAY_BEFORE to "1 gün önce", TWO_HOURS_BEFORE to "2 saat önce")
private val statusLabels = listOf(APPOINTMENT_SCHEDULED to "Planlandı",
    APPOINTMENT_COMPLETED to "Tamamlandı", APPOINTMENT_CANCELED to "İptal edildi")
private val appointmentDateFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("tr"))
private val appointmentTimeFormat = DateTimeFormatter.ofPattern("HH:mm")

@Entity
data class Appointment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val day: Long,
    val minute: Int,
    val hospital: String,
    val department: String,
    val doctor: String,
    val note: String,
    val status: String = APPOINTMENT_SCHEDULED,
    val reminderMask: Int = DAY_BEFORE or TWO_HOURS_BEFORE,
    val sentMask: Int = 0
) {
    fun startsAt(zone: ZoneId): Long = LocalDate.ofEpochDay(day).atStartOfDay()
        .plusMinutes(minute.toLong()).atZone(zone).toInstant().toEpochMilli()

    fun label(): String = "${appointmentDate(day)} · ${appointmentTime(minute)}"

    fun shareText(profileName: String?, includeNote: Boolean): String = buildList {
        add("Doktor randevusu")
        profileName?.let { add("Profil: $it") }
        add("Tarih ve saat: ${label()}")
        add("Hastane / klinik: $hospital")
        add("Bölüm: $department")
        if (doctor.isNotBlank()) add("Doktor: $doctor")
        if (status != APPOINTMENT_SCHEDULED) {
            statusLabels.firstOrNull { it.first == status }?.let { add("Durum: ${it.second}") }
        }
        if (includeNote && note.isNotBlank()) add("Not: $note")
    }.joinToString("\n")
}

private fun appointmentDate(day: Long) = LocalDate.ofEpochDay(day).format(appointmentDateFormat)
private fun appointmentTime(minute: Int) = LocalTime.of(minute / 60, minute % 60).format(appointmentTimeFormat)

internal fun LazyListScope.appointmentItems(
    appointments: List<Appointment>,
    now: Long,
    notifications: Boolean,
    exact: Boolean,
    edit: (Appointment) -> Unit,
    share: (Appointment) -> Unit,
    importCalendar: () -> Unit,
    enableNotifications: () -> Unit,
    enableExact: () -> Unit
) {
    item { TextButton(onClick = importCalendar) { Text("Takvimden al") } }
    if (!notifications || !exact) item {
        if (!notifications) {
            Text("Randevu bildirimleri kapalı.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = enableNotifications) { Text("Randevu bildirimlerini aç") }
        }
        if (!exact) {
            Text("Hatırlatma bildirimi gecikebilir.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = enableExact) { Text("Kesin alarm iznini aç") }
        }
    }
    val zone = ZoneId.systemDefault()
    val (upcoming, past) = appointments.partition { it.status == APPOINTMENT_SCHEDULED && it.startsAt(zone) >= now }
    item { Text("Yaklaşan", style = MaterialTheme.typography.titleMedium) }
    if (upcoming.isEmpty()) item { Text("Yaklaşan randevu yok.", style = MaterialTheme.typography.bodySmall) }
    items(upcoming, key = { "appointment-${it.id}" }) { appointment ->
        AppointmentCard(appointment, false, { edit(appointment) }, { share(appointment) })
    }
    if (past.isNotEmpty()) {
        item { Text("Geçmiş ve iptal edilenler", style = MaterialTheme.typography.titleMedium) }
        items(past.asReversed(), key = { "appointment-${it.id}" }) { appointment ->
            AppointmentCard(appointment, true, { edit(appointment) }, { share(appointment) })
        }
    }
}

@Composable
private fun AppointmentCard(appointment: Appointment, past: Boolean, edit: () -> Unit, share: () -> Unit) {
    val context = LocalContext.current
    var calendarUnavailable by remember { mutableStateOf(false) }
    OutlinedCard(onClick = edit, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(appointment.label(), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = share) { Text("Paylaş") }
            }
            Text(appointment.hospital, style = MaterialTheme.typography.titleMedium)
            Text(listOf(appointment.department, appointment.doctor).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            if (appointment.note.isNotBlank()) {
                Text(appointment.note, style = MaterialTheme.typography.bodySmall)
            }
            if (past) {
                val label = if (appointment.status == APPOINTMENT_SCHEDULED) "Randevu zamanı geçti"
                    else statusLabels.first { it.first == appointment.status }.second
                Text(label, style = MaterialTheme.typography.labelSmall)
            } else {
                val reminders = reminderLabels.filter { appointment.reminderMask and it.first != 0 }
                if (reminders.isNotEmpty()) {
                    Text(reminders.joinToString(" · ") { it.second }, style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = { calendarUnavailable = !openCalendarInsert(context, appointment) }) {
                    Text("Takvime ekle")
                }
                if (calendarUnavailable) Text("Telefonda takvim uygulaması bulunamadı.")
            }
        }
    }
}

@Composable
internal fun AppointmentShareDialog(appointment: Appointment, profileName: String?, close: () -> Unit) {
    val context = LocalContext.current
    var includeProfile by rememberSaveable(appointment.id) { mutableStateOf(false) }
    var includeNote by rememberSaveable(appointment.id) { mutableStateOf(false) }
    var unavailable by rememberSaveable(appointment.id) { mutableStateOf(false) }
    val message = appointment.shareText(profileName.takeIf { includeProfile }, includeNote)
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Randevuyu paylaş") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if (profileName != null) ShareOption("Profil adını ekle", includeProfile) { includeProfile = it }
                if (appointment.note.isNotBlank()) ShareOption("Randevu notunu ekle", includeNote) { includeNote = it }
                if (unavailable) Text("Android paylaşım menüsü açılamadı.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Doktor randevusu")
                    .putExtra(Intent.EXTRA_TEXT, message)
                try {
                    context.startActivity(Intent.createChooser(send, "Randevuyu paylaş"))
                    close()
                } catch (_: ActivityNotFoundException) {
                    unavailable = true
                }
            }) { Text("Paylaşım menüsünü aç") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } }
    )
}

@Composable
private fun ShareOption(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppointmentEditor(
    appointment: Appointment?, profile: FamilyProfile, imported: Appointment? = null,
    close: () -> Unit, save: (Appointment) -> Unit
) {
    val context = LocalContext.current
    val seed = appointment ?: imported
    var day by rememberSaveable { mutableLongStateOf(seed?.day ?: LocalDate.now().plusDays(1).toEpochDay()) }
    var minute by rememberSaveable { mutableIntStateOf(seed?.minute ?: 9 * 60) }
    var hospital by rememberSaveable { mutableStateOf(seed?.hospital.orEmpty()) }
    var department by rememberSaveable { mutableStateOf(seed?.department.orEmpty()) }
    var doctor by rememberSaveable { mutableStateOf(seed?.doctor.orEmpty()) }
    var note by rememberSaveable { mutableStateOf(seed?.note.orEmpty()) }
    var status by rememberSaveable { mutableStateOf(appointment?.status ?: APPOINTMENT_SCHEDULED) }
    var mask by rememberSaveable { mutableIntStateOf(appointment?.reminderMask ?: (DAY_BEFORE or TWO_HOURS_BEFORE)) }
    val draft = Appointment(appointment?.id ?: 0L, profile.id, day, minute, hospital.trim(), department.trim(),
        doctor.trim(), note.trim(), status, mask)
    val now = System.currentTimeMillis()
    val startsAt = draft.startsAt(ZoneId.systemDefault())
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (appointment == null) "Randevu ekle" else "Randevuyu düzenle") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Profil · ${profile.name}", style = MaterialTheme.typography.labelLarge)
                if (imported != null) Text("Takvimden gelen bilgileri kontrol et.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        val date = LocalDate.ofEpochDay(day)
                        DatePickerDialog(context, { _, year, month, monthDay ->
                            day = LocalDate.of(year, month + 1, monthDay).toEpochDay()
                        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
                    }) { Text(appointmentDate(day)) }
                    TextButton(onClick = {
                        TimePickerDialog(context, { _, hour, minutes ->
                            minute = hour * 60 + minutes
                        }, minute / 60, minute % 60, true).show()
                    }) { Text(appointmentTime(minute)) }
                }
                OutlinedTextField(hospital, { hospital = it }, label = { Text("Hastane / klinik") }, singleLine = true)
                OutlinedTextField(department, { department = it }, label = { Text("Bölüm") }, singleLine = true)
                OutlinedTextField(doctor, { doctor = it }, label = { Text("Doktor (isteğe bağlı)") }, singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text("Not (isteğe bağlı)") }, maxLines = 3)
                if (appointment != null) {
                    Text("Randevu durumu", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        statusLabels.forEach { (value, label) ->
                            FilterChip(selected = status == value, onClick = { status = value }, label = { Text(label) })
                        }
                    }
                }
                if (status == APPOINTMENT_SCHEDULED) {
                    Text("Hatırlatmalar", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        reminderLabels.forEach { (flag, label) ->
                            FilterChip(selected = mask and flag != 0, onClick = { mask = mask xor flag }, label = { Text(label) })
                        }
                    }
                    if (appointmentReminders.any { (flag, offset) ->
                            mask and flag != 0 && startsAt - offset * 60_000L < now
                        }) {
                        Text("Saati geçmiş hatırlatmalar atlanır.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = draft.hospital.isNotBlank() && draft.department.isNotBlank(),
                onClick = { save(draft) }) { Text("Kaydet") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } }
    )
}
