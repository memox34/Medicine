package com.medicine.takip

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.util.UUID

internal object DoseSound {
    private const val PREFS = "dose_sound_settings"
    private const val ALARM = "dose_alarm_"
    private const val SILENT = "dose_silent"
    const val SYSTEM_MODE = "system"
    const val ALARM_MODE = "alarm"
    const val SILENT_MODE = "silent"

    private fun preferences(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context) = preferences(context).getString("mode", SYSTEM_MODE) ?: SYSTEM_MODE
    fun tone(context: Context): Uri = preferences(context).getString("tone", null)?.let(Uri::parse)
        ?: Settings.System.DEFAULT_ALARM_ALERT_URI

    fun save(context: Context, mode: String, tone: Uri = tone(context)) {
        preferences(context).edit().putString("mode", mode).putString("tone", tone.toString()).apply()
    }

    fun isAlarmChannel(channelId: String) = channelId.startsWith(ALARM)

    fun channel(context: Context, manager: NotificationManager, original: String): String = when (mode(context)) {
        ALARM_MODE -> {
            val tone = tone(context)
            val id = ALARM + UUID.nameUUIDFromBytes(tone.toString().toByteArray(Charsets.UTF_8))
            if (manager.getNotificationChannel(id) == null) {
                manager.createNotificationChannel(NotificationChannel(id, "İlaç alarm sesi", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(tone, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                })
            }
            id
        }
        SILENT_MODE -> {
            if (manager.getNotificationChannel(SILENT) == null) {
                manager.createNotificationChannel(NotificationChannel(SILENT, "Sessiz ilaç hatırlatmaları",
                    NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                })
            }
            SILENT
        }
        else -> original
    }
}

@Composable
internal fun DoseSoundSettings(close: () -> Unit, saved: () -> Unit) {
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(DoseSound.mode(context)) }
    var toneText by rememberSaveable { mutableStateOf(DoseSound.tone(context).toString()) }
    var missingPicker by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = if (Build.VERSION.SDK_INT >= 33) {
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            if (uri != null) {
                toneText = uri.toString()
                mode = DoseSound.ALARM_MODE
                missingPicker = false
            }
        }
    }
    val title = remember(toneText) {
        val ringtone = RingtoneManager.getRingtone(context, Uri.parse(toneText))
        runCatching { ringtone?.getTitle(context) }.getOrNull() ?: "Varsayılan alarm sesi"
    }
    AlertDialog(onDismissRequest = close, title = { Text("İlaç bildirim sesi") },
        text = {
            Column {
                val options = listOf(DoseSound.ALARM_MODE to "Alarm sesi kullan",
                    DoseSound.SILENT_MODE to "Sessize al", DoseSound.SYSTEM_MODE to "Sistem bildirimi")
                options.forEach { (value, label) ->
                    FilterChip(selected = mode == value, onClick = { mode = value }, label = { Text(label) })
                }
                Text("Seçili ses · $title")
                TextButton(onClick = {
                    val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(toneText))
                    try { picker.launch(intent) } catch (_: ActivityNotFoundException) { missingPicker = true }
                }) { Text("Ses seç") }
                if (missingPicker) Text("Bu telefonda ses seçici açılamadı.")
                Text("Alarm sesi, telefonun alarm ses düzeyine ve Rahatsız Etmeyin ayarına bağlıdır.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { DoseSound.save(context, mode, Uri.parse(toneText)); saved() }) { Text("Kaydet") } },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } })
}
