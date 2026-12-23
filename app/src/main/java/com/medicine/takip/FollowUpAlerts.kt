package com.medicine.takip

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.ZoneId

private const val FOLLOW_UP_PREFS = "follow_up_reminders"
private const val CHANNEL = "follow_up_alerts"
private const val STOCK = "stock_enabled"
private const val REPORT = "report_enabled"

internal object FollowUpAlerts {
    fun clearDeliveryState(context: Context) {
        val prefs = context.getSharedPreferences(FOLLOW_UP_PREFS, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        prefs.all.keys.filter { it != STOCK && it != REPORT }.forEach { edit.remove(it) }
        edit.apply()
    }

    @SuppressLint("MissingPermission")
    suspend fun check(context: Context, dao: DoseDao, now: Long, zone: ZoneId) {
        val prefs = context.getSharedPreferences(FOLLOW_UP_PREFS, Context.MODE_PRIVATE)
        val stock = prefs.getBoolean(STOCK, false)
        val reports = prefs.getBoolean(REPORT, false)
        if (!stock && !reports) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.stock_and_report_alerts),
            NotificationManager.IMPORTANCE_DEFAULT))
        val enabled = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL).importance != NotificationManager.IMPORTANCE_NONE
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        val balances = if (stock) dao.stockBalances().associate { it.planId to it.balance } else emptyMap()
        val pending = if (stock) dao.pending().filter { it.day <= today + 1 && now < it.expires(zone) }
            .groupBy { it.planId } else emptyMap()

        fun notify(tag: String, title: String, message: String) {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            manager.notify(tag, 1, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_dose)
                .setContentTitle(title).setContentText(message).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(open).setAutoCancel(true).build())
        }

        for (plan in dao.alertPlans()) {
            val owner = dao.profile(plan.profileId)?.name ?: context.getString(R.string.me)
            val reportDay = plan.reportEnd()?.toEpochDay()
            val reportKey = "report_${plan.id}"
            val reportRemaining = reportDay?.minus(today)
            if (reports && enabled && reportDay != null && reportRemaining != null && reportRemaining in 0L..15L &&
                prefs.getLong(reportKey, Long.MIN_VALUE) != reportDay) {
                notify(reportKey, context.getString(R.string.report_expiry, owner),
                    if (reportRemaining == 0L) context.getString(R.string.the_report_for_expires_today, plan.name)
                    else context.getString(R.string.the_report_for_expires_in_days, plan.name, reportRemaining))
                prefs.edit().putLong(reportKey, reportDay).apply()
            }
            val balance = balances[plan.id] ?: continue
            val key = "stock_${plan.id}"
            val shortage = forecastStock(plan, balance, pending[plan.id].orEmpty(), today, zone)?.firstShort
            val low = balance <= 0 || (shortage != null && shortage.day <= today + 7)
            if (!low) {
                if (prefs.contains(key)) prefs.edit().remove(key).apply()
            } else if (enabled && !prefs.getBoolean(key, false)) {
                notify(key, context.getString(R.string.stock_alert, owner),
                    if (balance <= 0) context.getString(R.string.no_stock_is_recorded_for, plan.name)
                    else context.getString(R.string.stock_for_may_run_low_within_7, plan.name))
                prefs.edit().putBoolean(key, true).apply()
            }
        }
    }
}

@Composable
internal fun FollowUpSettings(close: () -> Unit, changed: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(FOLLOW_UP_PREFS, Context.MODE_PRIVATE) }
    var stock by remember { mutableStateOf(prefs.getBoolean(STOCK, false)) }
    var reports by remember { mutableStateOf(prefs.getBoolean(REPORT, false)) }
    AlertDialog(onDismissRequest = close, title = { Text(context.getString(R.string.stock_and_report_alerts)) },
        text = {
            Column {
                FilterChip(selected = stock, onClick = { stock = !stock }, label = { Text(context.getString(R.string.stock_7_days_before)) })
                FilterChip(selected = reports, onClick = { reports = !reports }, label = { Text(context.getString(R.string.report_15_days_before)) })
                Text(context.getString(R.string.alerts_follow_your_phone_s_notification_settings))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                prefs.edit().putBoolean(STOCK, stock).putBoolean(REPORT, reports).apply()
                changed()
            }) { Text(context.getString(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(context.getString(R.string.cancel)) } })
}
