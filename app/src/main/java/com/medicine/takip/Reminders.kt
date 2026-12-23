package com.medicine.takip

import android.annotation.SuppressLint
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.*

private const val CHANNEL = "dose_reminders"
const val APPOINTMENT_CHANNEL = "appointment_reminders"
const val APPOINTMENT_PROFILE = "com.medicine.takip.APPOINTMENT_PROFILE"

object Reminders {
    fun prepare(context: Context): NotificationManager {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.medicine_reminders),
            NotificationManager.IMPORTANCE_HIGH))
        manager.createNotificationChannel(NotificationChannel(APPOINTMENT_CHANNEL, context.getString(R.string.appointment_reminders),
            NotificationManager.IMPORTANCE_HIGH))
        return manager
    }

    fun enabled(context: Context): Boolean {
        val manager = prepare(context)
        val channel = DoseSound.channel(context, manager, CHANNEL)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(channel).importance != NotificationManager.IMPORTANCE_NONE
    }

    fun appointmentsEnabled(context: Context): Boolean {
        val manager = prepare(context)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(APPOINTMENT_CHANNEL).importance != NotificationManager.IMPORTANCE_NONE
    }

    fun exact(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    @SuppressLint("ScheduleExactAlarm")
    fun schedule(context: Context, time: Long) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(context, 0,
            Intent(context, ReminderReceiver::class.java).setAction("com.medicine.takip.ALARM"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (exact(context)) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent)
                return
            } catch (_: SecurityException) {
                // The permission can change between the check and scheduling.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent)
    }

    @SuppressLint("MissingPermission")
    fun show(context: Context, dose: Dose, profileName: String? = null): Boolean {
        if (!enabled(context)) return false
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val manager = prepare(context)
        val channel = DoseSound.channel(context, manager, CHANNEL)
        val notification = Notification.Builder(context, channel)
            .setCategory(if (DoseSound.isAlarmChannel(channel)) Notification.CATEGORY_ALARM else Notification.CATEGORY_REMINDER)
            .setSmallIcon(R.drawable.ic_dose)
            .setContentTitle(profileName?.let { "$it · ${dose.name}" } ?: dose.name)
            .setContentText(dose.amount)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
        for ((action, label) in listOf(TAKEN to context.getString(R.string.take), SNOOZE to context.getString(R.string.snooze_15_min), SKIPPED to context.getString(R.string.skip))) {
            val intent = Intent(context, ReminderReceiver::class.java)
                .setAction("com.medicine.takip.DOSE_ACTION")
                .setData(Uri.parse("medicine://dose/${dose.id}/${dose.revision}/$action"))
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            notification.addAction(Notification.Action.Builder(null, label, pending).build())
        }
        manager.notify("dose-${dose.id}", 1, notification.build())
        return true
    }

    fun dismiss(context: Context, id: Long) {
        context.getSystemService(NotificationManager::class.java).cancel("dose-$id", 1)
    }

    @SuppressLint("MissingPermission")
    fun showAppointment(context: Context, appointment: Appointment, owner: String): Boolean {
        if (!appointmentsEnabled(context)) return false
        val open = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java)
                .setData(Uri.parse("medicine://appointment/${appointment.id}"))
                .putExtra(APPOINTMENT_PROFILE, appointment.profileId)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, APPOINTMENT_CHANNEL)
            .setSmallIcon(R.drawable.ic_dose)
            .setContentTitle(context.getString(R.string.appointment_reminder, owner))
            .setContentText("${appointment.label(context)} · ${appointment.hospital}")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        prepare(context).notify("appointment-${appointment.id}", 1, notification)
        return true
    }

    fun dismissAppointment(context: Context, id: Long) {
        context.getSystemService(NotificationManager::class.java).cancel("appointment-$id", 1)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = DoseStore.get(context)
                if (intent.action == "com.medicine.takip.DOSE_ACTION") {
                    val parts = intent.data?.pathSegments.orEmpty()
                    val id = parts.getOrNull(0)?.toLongOrNull() ?: return@launch
                    val revision = parts.getOrNull(1)?.toIntOrNull() ?: return@launch
                    val action = parts.getOrNull(2) ?: return@launch
                    store.act(id, revision, action)
                } else store.refresh()
            } finally {
                result.finish()
            }
        }
    }
}
