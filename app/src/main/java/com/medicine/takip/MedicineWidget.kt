package com.medicine.takip

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.room.Embedded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val WIDGET_DOSE_PROFILE = "com.medicine.takip.WIDGET_DOSE_PROFILE"
private const val WIDGET_PREFS = "medicine_widget_profiles"
private const val REFRESH_WIDGET = "com.medicine.takip.REFRESH_WIDGET"
private val rowIds = intArrayOf(R.id.widget_dose_1, R.id.widget_dose_2, R.id.widget_dose_3)
private val widgetClock = DateTimeFormatter.ofPattern("HH:mm")

data class WidgetDose(@Embedded val dose: Dose, val usageNote: String?)

class MedicineWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == REFRESH_WIDGET) refresh(context) else super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        refresh(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val settings = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE).edit()
        appWidgetIds.forEach { settings.remove(it.toString()) }
        settings.apply()
    }

    private fun refresh(context: Context) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                updateAll(appContext, DoseStore.get(appContext).dao, System.currentTimeMillis(), ZoneId.systemDefault())
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        internal fun resetProfiles(context: Context) {
            context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
            val manager = AppWidgetManager.getInstance(context)
            for (id in manager.getAppWidgetIds(ComponentName(context, MedicineWidget::class.java))) {
                val view = RemoteViews(context.packageName, R.layout.medicine_widget)
                val configure = Intent(context, WidgetConfigurationActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                view.setTextViewText(R.id.widget_header, context.getString(R.string.choose_widget_profile))
                view.setOnClickPendingIntent(R.id.widget_header, PendingIntent.getActivity(context, id, configure,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                manager.updateAppWidget(id, view)
            }
        }

        internal fun configure(context: Context, id: Int, profile: FamilyProfile) {
            context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(id.toString(), profile.id).apply()
            AppWidgetManager.getInstance(context).updateAppWidget(id,
                render(context, id, profile.id, profile.name, listOf(context.getString(R.string.loading_doses)), context.getString(R.string.loading_appointment)))
        }

        internal fun requestUpdate(context: Context) {
            context.sendBroadcast(Intent(context, MedicineWidget::class.java).setAction(REFRESH_WIDGET))
        }

        internal suspend fun updateAll(context: Context, dao: DoseDao, now: Long, zone: ZoneId) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MedicineWidget::class.java))
            if (ids.isEmpty()) return
            val settings = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
            val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
            val widgetsByProfile = ids.filter { settings.contains(it.toString()) }
                .groupBy { settings.getLong(it.toString(), 0L) }
            val depleted = dao.depletedTemporaryIds().toSet()
            for ((profileId, widgets) in widgetsByProfile) {
                val profileName = dao.profile(profileId)?.name ?: context.getString(R.string.me)
                val doses = dao.widgetDoses(profileId, day).filter { it.dose.planId !in depleted && now < it.dose.expires(zone) }
                    .sortedWith(compareBy<WidgetDose> {
                        if (it.dose.hasFixedTime) it.dose.reminder(zone) else it.dose.expires(zone)
                    }.thenByDescending { it.dose.minute })
                    .take(rowIds.size)
                val appointment = dao.widgetAppointments(profileId, day).firstOrNull { it.startsAt(zone) >= now }
                val lines = doses.map { (dose, note) ->
                    if (dose.hasFixedTime) {
                        val time = Instant.ofEpochMilli(dose.reminder(zone)).atZone(zone).format(widgetClock)
                        "$time · ${dose.name}"
                    } else {
                        "${dose.name} · ${note ?: context.getString(R.string.flexible_label)}"
                    }
                }.ifEmpty { listOf(context.getString(R.string.no_pending_doses)) }
                val nextAppointment = appointment?.let {
                    context.getString(R.string.appointment_n, it.label(context), it.hospital)
                } ?: context.getString(R.string.no_upcoming_appointment)
                for (id in widgets) {
                    val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                    val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
                    val textHeight = height / fontScale
                    val rowCount = when {
                        height <= 0 || textHeight >= 145 -> 3
                        textHeight >= 120 -> 2
                        else -> 1
                    }
                    val appointmentLabel = if (rowCount == 1) nextAppointment.substringBefore('\n') else nextAppointment
                    manager.updateAppWidget(id,
                        render(context, id, profileId, profileName, lines.take(rowCount), appointmentLabel))
                }
            }
        }

        private fun render(
            context: Context, id: Int, profileId: Long, profileName: String, doses: List<String>, appointment: String
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.medicine_widget)
            val today = open(context, id, profileId, WIDGET_DOSE_PROFILE)
            views.setTextViewText(R.id.widget_header, context.getString(R.string.today_296, profileName))
            views.setOnClickPendingIntent(R.id.widget_header, today)
            for ((index, rowId) in rowIds.withIndex()) {
                views.setViewVisibility(rowId, if (index < doses.size) View.VISIBLE else View.GONE)
                views.setTextViewText(rowId, doses.getOrNull(index).orEmpty())
                views.setOnClickPendingIntent(rowId, today)
            }
            views.setTextViewText(R.id.widget_appointment, appointment)
            views.setOnClickPendingIntent(R.id.widget_appointment, open(context, id, profileId, APPOINTMENT_PROFILE))
            return views
        }

        private fun open(context: Context, widgetId: Int, profileId: Long, section: String): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setData(Uri.parse("medicine://widget/$widgetId/$section"))
                .putExtra(section, profileId)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}

class WidgetConfigurationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(Activity.RESULT_CANCELED, result)
        val manager = AppWidgetManager.getInstance(this)
        if (manager.getAppWidgetInfo(id)?.provider != ComponentName(this, MedicineWidget::class.java)) {
            finish()
            return
        }
        val store = DoseStore.get(this)
        setContent {
            val context = this@WidgetConfigurationActivity
            MedicineTheme {
                Surface(Modifier.fillMaxSize()) {
                    val profiles by remember { store.dao.observeProfiles() }.collectAsState(emptyList())
                    var saving by remember { mutableStateOf(false) }
                    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                        contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Text(context.getString(R.string.widget_profile), style = MaterialTheme.typography.headlineSmall)
                            Text(context.getString(R.string.choose_the_person_to_show_on_your))
                        }
                        items(profiles.withPersonalProfile(this@WidgetConfigurationActivity), key = { it.id }) { profile ->
                            OutlinedButton(enabled = !saving, modifier = Modifier.fillMaxWidth(), onClick = {
                                if (!saving) {
                                    saving = true
                                    val appContext = applicationContext
                                    MedicineWidget.configure(appContext, id, profile)
                                    setResult(Activity.RESULT_OK, result)
                                    finish()
                                    MedicineWidget.requestUpdate(appContext)
                                }
                            }) { Text(profile.name) }
                        }
                        item { TextButton(enabled = !saving, onClick = { finish() }) { Text(context.getString(R.string.cancel)) } }
                    }
                }
            }
        }
    }
}
