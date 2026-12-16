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
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Stok ve rapor uyarıları",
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
            val owner = dao.profile(plan.profileId)?.name ?: DEFAULT_PROFILE_NAME
            val reportDay = plan.reportEnd()?.toEpochDay()
            val reportKey = "report_${plan.id}"
            val reportRemaining = reportDay?.minus(today)
            if (reports && enabled && reportDay != null && reportRemaining != null && reportRemaining in 0L..15L &&
                prefs.getLong(reportKey, Long.MIN_VALUE) != reportDay) {
                notify(reportKey, "$owner · Rapor bitişi",
                    if (reportRemaining == 0L) "${plan.name} raporu bugün bitiyor"
                    else "${plan.name} raporunun bitimine $reportRemaining gün kaldı")
                prefs.edit().putLong(reportKey, reportDay).apply()
            }
            val balance = balances[plan.id] ?: continue
            val key = "stock_${plan.id}"
            val shortage = forecastStock(plan, balance, pending[plan.id].orEmpty(), today, zone)?.firstShort
            val low = balance <= 0 || (shortage != null && shortage.day <= today + 7)
            if (!low) {
                if (prefs.contains(key)) prefs.edit().remove(key).apply()
            } else if (enabled && !prefs.getBoolean(key, false)) {
                notify(key, "$owner · Stok uyarısı",
                    if (balance <= 0) "${plan.name} için kayıtlı stok kalmadı"
                    else "${plan.name} stoku önümüzdeki 7 gün içinde yetersiz kalabilir")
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
    AlertDialog(onDismissRequest = close, title = { Text("Stok ve rapor uyarıları") },
        text = {
            Column {
                FilterChip(selected = stock, onClick = { stock = !stock }, label = { Text("Stok · 7 gün kala") })
                FilterChip(selected = reports, onClick = { reports = !reports }, label = { Text("Rapor · 15 gün kala") })
                Text("Uyarılar telefonun bildirim ayarına bağlıdır.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                prefs.edit().putBoolean(STOCK, stock).putBoolean(REPORT, reports).apply()
                changed()
            }) { Text("Kaydet") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } })
}
