package com.medicine.takip

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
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

internal const val APPOINTMENT_SCHEDULED = "scheduled"
private const val APPOINTMENT_COMPLETED = "completed"
private const val APPOINTMENT_CANCELED = "canceled"
private const val DAY_BEFORE = 1
private const val TWO_HOURS_BEFORE = 2
internal val appointmentReminders = listOf(DAY_BEFORE to 1440, TWO_HOURS_BEFORE to 120)
private val reminderLabels = listOf(DAY_BEFORE to R.string.label_1_day_before, TWO_HOURS_BEFORE to R.string.label_2_hours_before)
private val statusLabels = listOf(APPOINTMENT_SCHEDULED to R.string.scheduled,
    APPOINTMENT_COMPLETED to R.string.completed, APPOINTMENT_CANCELED to R.string.canceled)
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

    fun label(context: Context): String = "${appointmentDate(context, day)} · ${appointmentTime(minute)}"

    fun shareText(context: Context, profileName: String?, includeNote: Boolean): String = buildList {
        add(context.getString(R.string.doctor_appointment))
        profileName?.let { add(context.getString(R.string.profile, it)) }
        add(context.getString(R.string.date_and_time, label(context)))
        add(context.getString(R.string.hospital_or_clinic, hospital))
        add(context.getString(R.string.department, department))
        if (doctor.isNotBlank()) add(context.getString(R.string.doctor, doctor))
        if (status != APPOINTMENT_SCHEDULED) {
            statusLabels.firstOrNull { it.first == status }?.let { add(context.getString(R.string.status, context.getString(it.second))) }
        }
        if (includeNote && note.isNotBlank()) add(context.getString(R.string.note, note))
    }.joinToString("\n")
}

private fun appointmentDate(context: Context, day: Long) = LocalDate.ofEpochDay(day).localizedDate(context)
private fun appointmentTime(minute: Int) = LocalTime.of(minute / 60, minute % 60).format(appointmentTimeFormat)

internal fun LazyListScope.appointmentItems(
    context: Context,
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
    item { TextButton(onClick = importCalendar) { Text(context.getString(R.string.import_from_calendar)) } }
    if (!notifications || !exact) item {
        if (!notifications) {
            Text(context.getString(R.string.appointment_notifications_are_off), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = enableNotifications) { Text(context.getString(R.string.enable_appointment_notifications)) }
        }
        if (!exact) {
            Text(context.getString(R.string.reminder_notifications_may_be_delayed), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = enableExact) { Text(context.getString(R.string.allow_exact_alarms)) }
        }
    }
    val zone = ZoneId.systemDefault()
    val (upcoming, past) = appointments.partition { it.status == APPOINTMENT_SCHEDULED && it.startsAt(zone) >= now }
    item { Text(context.getString(R.string.upcoming), style = MaterialTheme.typography.titleMedium) }
    if (upcoming.isEmpty()) item { Text(context.getString(R.string.no_upcoming_appointments), style = MaterialTheme.typography.bodySmall) }
    items(upcoming, key = { "appointment-${it.id}" }) { appointment ->
        AppointmentCard(appointment, false, { edit(appointment) }, { share(appointment) })
    }
    if (past.isNotEmpty()) {
        item { Text(context.getString(R.string.past_and_canceled), style = MaterialTheme.typography.titleMedium) }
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
                Text(appointment.label(context), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = share) { Text(context.getString(R.string.share)) }
            }
            Text(appointment.hospital, style = MaterialTheme.typography.titleMedium)
            Text(listOf(appointment.department, appointment.doctor).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            if (appointment.note.isNotBlank()) {
                Text(appointment.note, style = MaterialTheme.typography.bodySmall)
            }
            if (past) {
                val label = if (appointment.status == APPOINTMENT_SCHEDULED) context.getString(R.string.appointment_time_has_passed)
                    else context.getString(statusLabels.first { it.first == appointment.status }.second)
                Text(label, style = MaterialTheme.typography.labelSmall)
            } else {
                val reminders = reminderLabels.filter { appointment.reminderMask and it.first != 0 }
                if (reminders.isNotEmpty()) {
                    Text(reminders.joinToString(" · ") { context.getString(it.second) }, style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = { calendarUnavailable = !openCalendarInsert(context, appointment) }) {
                    Text(context.getString(R.string.add_to_calendar))
                }
                if (calendarUnavailable) Text(context.getString(R.string.no_calendar_app_was_found_on_this))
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
    val message = appointment.shareText(context, profileName.takeIf { includeProfile }, includeNote)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(context.getString(R.string.share_appointment)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if (profileName != null) ShareOption(context.getString(R.string.include_profile_name), includeProfile) { includeProfile = it }
                if (appointment.note.isNotBlank()) ShareOption(context.getString(R.string.include_appointment_note), includeNote) { includeNote = it }
                if (unavailable) Text(context.getString(R.string.the_android_share_menu_could_not_open), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.doctor_appointment))
                    .putExtra(Intent.EXTRA_TEXT, message)
                try {
                    context.startActivity(Intent.createChooser(send, context.getString(R.string.share_appointment)))
                    close()
                } catch (_: ActivityNotFoundException) {
                    unavailable = true
                }
            }) { Text(context.getString(R.string.open_share_menu)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(context.getString(R.string.cancel)) } }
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
        title = { Text(if (appointment == null) context.getString(R.string.add_appointment) else context.getString(R.string.edit_appointment)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(context.getString(R.string.profile_37, profile.name), style = MaterialTheme.typography.labelLarge)
                if (imported != null) Text(context.getString(R.string.review_the_information_imported_from_your_calendar), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        val date = LocalDate.ofEpochDay(day)
                        DatePickerDialog(context, { _, year, month, monthDay ->
                            day = LocalDate.of(year, month + 1, monthDay).toEpochDay()
                        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
                    }) { Text(appointmentDate(context, day)) }
                    TextButton(onClick = {
                        TimePickerDialog(context, { _, hour, minutes ->
                            minute = hour * 60 + minutes
                        }, minute / 60, minute % 60, true).show()
                    }) { Text(appointmentTime(minute)) }
                }
                OutlinedTextField(hospital, { hospital = it }, label = { Text(context.getString(R.string.hospital_or_clinic_39)) }, singleLine = true)
                OutlinedTextField(department, { department = it }, label = { Text(context.getString(R.string.department_40)) }, singleLine = true)
                OutlinedTextField(doctor, { doctor = it }, label = { Text(context.getString(R.string.doctor_optional)) }, singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text(context.getString(R.string.note_optional)) }, maxLines = 3)
                if (appointment != null) {
                    Text(context.getString(R.string.appointment_status), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        statusLabels.forEach { (value, label) ->
                            FilterChip(selected = status == value, onClick = { status = value }, label = { Text(context.getString(label)) })
                        }
                    }
                }
                if (status == APPOINTMENT_SCHEDULED) {
                    Text(context.getString(R.string.reminders), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        reminderLabels.forEach { (flag, label) ->
                            FilterChip(selected = mask and flag != 0, onClick = { mask = mask xor flag }, label = { Text(context.getString(label)) })
                        }
                    }
                    if (appointmentReminders.any { (flag, offset) ->
                            mask and flag != 0 && startsAt - offset * 60_000L < now
                        }) {
                        Text(context.getString(R.string.reminders_whose_time_has_passed_are_skipped), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = draft.hospital.isNotBlank() && draft.department.isNotBlank(),
                onClick = { save(draft) }) { Text(context.getString(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(context.getString(R.string.cancel)) } }
    )
}
