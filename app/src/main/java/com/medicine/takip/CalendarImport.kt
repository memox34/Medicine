package com.medicine.takip

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

private data class CalendarEntry(val title: String, val start: Long, val location: String, val description: String) {
    fun draft(profile: Long): Appointment {
        val date = Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault())
        fun field(vararg labels: String): String = description.lineSequence().mapNotNull { line ->
            val key = line.substringBefore(':').trim()
            line.substringAfter(':', "").trim().takeIf { it.isNotEmpty() && labels.any { label -> label.equals(key, true) } }
        }.firstOrNull().orEmpty()
        return Appointment(profileId = profile, day = date.toLocalDate().toEpochDay(),
            minute = date.hour * 60 + date.minute, hospital = field("Hastane", "Sağlık tesisi").ifBlank { location },
            department = field("Bölüm", "Klinik", "Poliklinik"), doctor = field("Doktor", "Hekim"),
            note = title)
    }
}

private fun readEntries(context: Context): List<CalendarEntry> {
    val now = System.currentTimeMillis()
    val window = CalendarContract.Instances.CONTENT_URI.buildUpon()
    ContentUris.appendId(window, now)
    ContentUris.appendId(window, now + 90L * 86_400_000)
    val fields = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
        CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION)
    return context.contentResolver.query(window.build(), fields,
        "${CalendarContract.Instances.BEGIN} >= ? AND ${CalendarContract.Instances.ALL_DAY} = 0",
        arrayOf(now.toString()), "${CalendarContract.Instances.BEGIN} ASC")?.use { cursor ->
        buildList {
            while (size < 200 && cursor.moveToNext()) {
                add(CalendarEntry(cursor.getString(0).orEmpty(), cursor.getLong(1),
                    cursor.getString(2).orEmpty(), cursor.getString(3).orEmpty()))
            }
        }
    }.orEmpty()
}

@Composable
internal fun CalendarImportDialog(
    profiles: List<FamilyProfile>, selectedProfile: Long, close: () -> Unit, choose: (Appointment) -> Unit
) {
    val context = LocalContext.current
    var permitted by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }
    var entries by remember { mutableStateOf<List<CalendarEntry>?>(null) }
    var error by remember { mutableStateOf(false) }
    var profileId by rememberSaveable { mutableLongStateOf(selectedProfile) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(permitted) {
        if (permitted) {
            try { entries = withContext(Dispatchers.IO) { readEntries(context) } }
            catch (_: SecurityException) { error = true }
            catch (_: IllegalArgumentException) { error = true }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("Takvimden al") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!permitted) {
                    Text("Yaklaşan etkinlikleri listelemek için takvim erişimini aç.")
                    TextButton(onClick = { permission.launch(Manifest.permission.READ_CALENDAR) }) { Text("Takvim erişimine izin ver") }
                } else if (error) Text("Telefondaki takvim okunamadı.")
                else {
                    Box {
                        TextButton(onClick = { menu = true }) {
                            Text("Profil · ${profiles.firstOrNull { it.id == profileId }?.name.orEmpty()} ▾")
                        }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            profiles.forEach { profile ->
                                DropdownMenuItem(text = { Text(profile.name) }, onClick = {
                                    profileId = profile.id
                                    menu = false
                                })
                            }
                        }
                    }
                    val loaded = entries
                    if (loaded == null) Text("Takvim yükleniyor…")
                    else if (loaded.isEmpty()) Text("Önümüzdeki 90 gün için saatli etkinlik bulunamadı.")
                    else LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(loaded) { entry ->
                            val draft = entry.draft(profileId)
                            TextButton(modifier = Modifier.fillMaxWidth(), onClick = { choose(draft) }) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(entry.title.ifBlank { "Takvim etkinliği" })
                                    Text(draft.label(), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Kapat") } })
}

internal fun openCalendarInsert(context: Context, appointment: Appointment): Boolean {
    val start = appointment.startsAt(ZoneId.systemDefault())
    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 30 * 60_000L)
        .putExtra(CalendarContract.Events.TITLE, "Doktor randevusu · ${appointment.department}")
        .putExtra(CalendarContract.Events.EVENT_LOCATION, appointment.hospital)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) { false }
}
