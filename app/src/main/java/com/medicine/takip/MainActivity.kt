package com.medicine.takip

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.time.*
import java.time.format.DateTimeFormatter

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private val weekdays = listOf(R.string.mon, R.string.tue, R.string.wed, R.string.thu, R.string.fri, R.string.sat, R.string.sun)
private const val ALL_DAYS = 0b1111111
private const val PDF_TYPE = "application/pdf"
private val reportPeriods = listOf(6 to R.string.label_6_months, 12 to R.string.label_1_year, 24 to R.string.label_2_years)
private val navigationItems = listOf(
    R.string.today to R.drawable.ic_nav_today,
    R.string.medicines to R.drawable.ic_nav_medicines,
    R.string.history to R.drawable.ic_nav_history,
    R.string.visits to R.drawable.ic_nav_calendar
)
private fun timeLabel(context: Context, minute: Int) = if (minute < 0) context.getString(R.string.no_fixed_time_dose, -minute)
    else LocalTime.of(minute / 60, minute % 60).format(clockFormat)
private fun dateLabel(context: Context, day: Long) = LocalDate.ofEpochDay(day).localizedDate(context)

class MainActivity : ComponentActivity() {
    private val store by lazy { DoseStore.get(this) }
    private var notifications by mutableStateOf(false)
    private var appointmentNotifications by mutableStateOf(false)
    private var shortcut by mutableStateOf<Pair<Long, Int>?>(null)
    private var exact by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readShortcut(intent)
        setContent {
            MedicineTheme {
                Tracker(store, notifications, appointmentNotifications, exact, shortcut,
                    { shortcut = null }, ::enableNotifications, ::enableAppointmentNotifications, ::enableExact,
                    ::refresh)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readShortcut(intent)
    }

    private fun readShortcut(intent: Intent) {
        for ((key, tab) in listOf(APPOINTMENT_PROFILE to 3, WIDGET_DOSE_PROFILE to 0)) {
            if (intent.hasExtra(key)) {
                shortcut = intent.getLongExtra(key, 0L) to tab
                intent.removeExtra(key)
                return
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        notifications = Reminders.enabled(this)
        appointmentNotifications = Reminders.appointmentsEnabled(this)
        exact = Reminders.exact(this)
        lifecycleScope.launch { store.refresh() }
    }

    private fun enableNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (Build.VERSION.SDK_INT >= 33 && !getPreferences(MODE_PRIVATE).getBoolean("asked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply()
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun enableExact() {
        if (Build.VERSION.SDK_INT >= 31) {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }

    private fun enableAppointmentNotifications() {
        if (!Reminders.prepare(this).areNotificationsEnabled()) {
            enableNotifications()
        } else {
            startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, APPOINTMENT_CHANNEL))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tracker(
    store: DoseStore, notifications: Boolean, appointmentNotifications: Boolean, exact: Boolean,
    shortcut: Pair<Long, Int>?, consumeShortcut: () -> Unit,
    enableNotifications: () -> Unit, enableAppointmentNotifications: () -> Unit, enableExact: () -> Unit,
    onDoseSoundChanged: () -> Unit
) {
    val context = LocalContext.current
    var doseSoundMode by remember { mutableStateOf(DoseSound.mode(context)) }
    var doseSoundDialog by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showingArchive by rememberSaveable { mutableStateOf(false) }
    var medicineSearch by rememberSaveable { mutableStateOf("") }
    var backupDialog by rememberSaveable { mutableStateOf(false) }
    var privacyDialog by rememberSaveable { mutableStateOf(false) }
    var followUpDialog by rememberSaveable { mutableStateOf(false) }
    var importCalendar by rememberSaveable { mutableStateOf(false) }
    var importedAppointment by remember { mutableStateOf<Appointment?>(null) }
    var showFamilyAlerts by rememberSaveable { mutableStateOf(false) }
    var profileId by rememberSaveable { mutableLongStateOf(0L) }
    var showingSettings by rememberSaveable { mutableStateOf(false) }
    var showProfiles by remember { mutableStateOf(false) }
    var profileNameEditorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var appointmentEditorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var shareAppointmentId by rememberSaveable { mutableStateOf<Long?>(null) }
    var correction by remember { mutableStateOf<Dose?>(null) }
    var boxPlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var stockCorrectionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var archivePlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deletePlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pdfError by rememberSaveable { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
    val savedProfiles by remember { store.dao.observeProfiles() }.collectAsState(emptyList())
    val profiles = remember(savedProfiles, context) { savedProfiles.withPersonalProfile(context) }
    val allAppointments by remember { store.dao.observeAppointments() }.collectAsState(emptyList())
    val appointments = remember(allAppointments, profileId) { allAppointments.filter { it.profileId == profileId } }
    val allPlans by remember { store.dao.observePlans() }.collectAsState(emptyList())
    val plans = remember(allPlans, profileId) { allPlans.filter { it.profileId == profileId } }
    val usageNotes = remember(plans) { plans.associate { it.id to it.usageNote } }
    val stock by remember { store.dao.observeStock() }.collectAsState(emptyList())
    val allDoses by remember(today) { store.dao.observeDoses(today) }.collectAsState(emptyList())
    val doses = remember(allDoses, plans) {
        val visibleIds = plans.map { it.id }.toSet()
        allDoses.filter { it.planId in visibleIds }
    }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val zone = ZoneId.systemDefault()
    val balancesByPlan = remember(stock) { stock.associate { it.planId to it.balance } }
    val depleted = remember(plans, balancesByPlan) {
        plans.filter { !it.isContinuous() && balancesByPlan[it.id]?.let { balance -> balance <= 0 } == true }
            .map { it.id }.toSet()
    }
    val lowStockPlans = remember(plans, balancesByPlan, doses, today, zone) {
        val pending = doses.filter { it.state == PENDING && it.day <= today + 1 }.groupBy { it.planId }
        plans.filter { plan ->
            val balance = balancesByPlan[plan.id] ?: return@filter false
            if (!plan.active || plan.archived) return@filter false
            val forecast = forecastStock(plan, balance, pending[plan.id].orEmpty(), today, zone)
            val boundary = forecast?.firstShort ?: forecast?.lastCovered
            balance <= 0 || boundary?.let { it.day <= today + 3 } == true
        }.map { it.id }.toSet()
    }
    val todayDoses = remember(doses, today, zone, depleted) {
        doses.filter {
            it.planId !in depleted && (it.day == today || (it.state == PENDING && it.snooze != null && it.day < today))
        }
            .sortedWith(compareBy<Dose> { it.state != PENDING }
                .thenBy { if (it.hasFixedTime) it.reminder(zone) else it.expires(zone) }
                .thenByDescending { if (it.hasFixedTime) 0 else it.minute })
    }

    fun recordDose(dose: Dose, action: String) {
        scope.launch {
            val previous = store.act(dose.id, dose.revision, action) ?: return@launch
            snackbar.currentSnackbarData?.dismiss()
            val message = if (action == TAKEN) context.getString(R.string.marked_as_taken, dose.name) else context.getString(R.string.marked_as_skipped, dose.name)
            if (snackbar.showSnackbar(message, actionLabel = context.getString(R.string.undo), duration = SnackbarDuration.Long) ==
                SnackbarResult.ActionPerformed) store.undoRecentDose(previous)
        }
    }
    LaunchedEffect(shortcut) {
        if (shortcut != null) {
            editorId = null
            appointmentEditorId = null
            importedAppointment = null
            shareAppointmentId = null
            profileId = shortcut.first
            showingSettings = false
            tab = shortcut.second
            consumeShortcut()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            val previous = now
            now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            if (Instant.ofEpochMilli(previous).atZone(zone).toLocalDate() !=
                Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) store.refresh()
            delay(1000)
        }
    }

    val trackerListState = rememberLazyListState()
    BackHandler(enabled = showingSettings) { showingSettings = false }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!showingSettings) NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                navigationItems.forEachIndexed { index, (label, icon) ->
                    NavigationBarItem(selected = tab == index, onClick = { tab = index },
                        icon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp)) },
                        label = { Text(context.getString(label), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) })
                }
            }
        }
    ) { padding ->
        if (showingSettings) {
            TrackerSettings(
                modifier = Modifier.padding(padding),
                onBack = { showingSettings = false },
                onSound = { doseSoundDialog = true },
                onAlerts = { followUpDialog = true },
                onBackup = { backupDialog = true },
                onPrivacy = { privacyDialog = true }
            )
            return@Scaffold
        }
        LazyColumn(state = trackerListState, modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (tab == 1 && showingArchive) context.getString(R.string.archive) else listOf(context.getString(R.string.today), context.getString(R.string.my_medicines), context.getString(R.string.history), context.getString(R.string.appointments))[tab],
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    if (tab == 3) {
                        TextButton(onClick = { importedAppointment = null; appointmentEditorId = 0L },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                            Text(context.getString(R.string.add), maxLines = 1)
                        }
                    }
                    Box {
                        val activeName = profiles.firstOrNull { it.id == profileId }?.name
                        TextButton(onClick = { showProfiles = true },
                            contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Icon(painterResource(R.drawable.ic_profile), contentDescription = context.getString(R.string.profile_140),
                                modifier = Modifier.size(20.dp))
                            if (activeName != null) {
                                Spacer(Modifier.width(4.dp))
                                Text(activeName, Modifier.widthIn(max = 112.dp), maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                        DropdownMenu(expanded = showProfiles, onDismissRequest = { showProfiles = false }) {
                            profiles.forEach { profile ->
                                DropdownMenuItem(text = { Text(profile.name) },
                                    leadingIcon = { RadioButton(selected = profile.id == profileId, onClick = null) },
                                    onClick = {
                                        profileId = profile.id
                                        medicineSearch = ""
                                        showProfiles = false
                                        showingArchive = false
                                        if (tab != 3) tab = 1
                                    })
                            }
                            DropdownMenuItem(text = { Text(context.getString(R.string.add_family_member)) }, onClick = {
                                showProfiles = false
                                profileNameEditorId = -1L
                            })
                            DropdownMenuItem(text = { Text(context.getString(R.string.edit_profile_name)) }, onClick = {
                                showProfiles = false
                                profileNameEditorId = profileId
                            })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(context.getString(R.string.settings_title)) }, onClick = {
                                showProfiles = false
                                showingSettings = true
                            })
                        }
                    }
                }
                if (tab == 0) {
                    val pendingCount = todayDoses.count { it.state == PENDING && now < it.expires(zone) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(LocalDate.ofEpochDay(today).localizedDate(context, R.string.today_pattern), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        Text(if (pendingCount == 0) context.getString(R.string.no_pending_doses) else context.getString(R.string.pending_doses, pendingCount),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        TextButton(contentPadding = PaddingValues(horizontal = 4.dp), onClick = {
                            val next = if (doseSoundMode == DoseSound.SILENT_MODE) DoseSound.ALARM_MODE else DoseSound.SILENT_MODE
                            DoseSound.save(context, next)
                            doseSoundMode = next
                            onDoseSoundChanged()
                        }) {
                            Text(if (doseSoundMode == DoseSound.SILENT_MODE) context.getString(R.string.unmute) else context.getString(R.string.mute),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            when (tab) {
                0 -> {
                    if (!notifications || !exact) item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                if (!notifications) {
                                    Text(context.getString(R.string.reminder_notifications_are_off))
                                    TextButton(onClick = enableNotifications) { Text(context.getString(R.string.enable_notifications)) }
                                }
                                if (!exact) {
                                    Text(context.getString(R.string.exact_alarms_are_disabled_reminders_may_be))
                                    TextButton(onClick = enableExact) { Text(context.getString(R.string.allow_exact_alarms)) }
                                }
                            }
                        }
                    }
                    if (todayDoses.isEmpty()) item {
                        EmptyCard(context.getString(R.string.no_doses_scheduled_for_today))
                        TextButton(onClick = { editorId = 0L }) { Text(context.getString(R.string.add_medicine)) }
                    }
                    items(todayDoses, key = { it.id }) { dose ->
                        val lowStock = dose.planId in lowStockPlans
                        if (dose.state == TAKEN) {
                            OutlinedCard(Modifier.fillMaxWidth(), colors = doseCardColors(lowStock)) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(dose.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(context.getString(R.string.taken), style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary, maxLines = 1)
                                }
                            }
                        } else {
                            DoseCard(dose, showDate = dose.day != today, usageNote = usageNotes[dose.planId], lowStock = lowStock) {
                                if (dose.state == PENDING && now >= dose.scheduled(zone) && now < dose.expires(zone)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { recordDose(dose, TAKEN) }) { Text(context.getString(R.string.take)) }
                                        if (dose.hasFixedTime) {
                                            TextButton(onClick = { scope.launch { store.act(dose.id, dose.revision, SNOOZE) } }) { Text(context.getString(R.string.snooze_15_min)) }
                                        }
                                        TextButton(onClick = { recordDose(dose, SKIPPED) }) { Text(context.getString(R.string.skip)) }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    item {
                        TabRow(selectedTabIndex = if (showingArchive) 1 else 0) {
                            Tab(selected = !showingArchive, onClick = { showingArchive = false },
                                text = { Text(context.getString(R.string.active_medicines)) })
                            Tab(selected = showingArchive, onClick = { showingArchive = true },
                                text = { Text(context.getString(R.string.archive)) })
                        }
                        if (!showingArchive) {
                            Button(onClick = { editorId = 0L }) { Text(context.getString(R.string.add_medicine)) }
                        }
                    }
                    item {
                        OutlinedTextField(medicineSearch, { medicineSearch = it }, Modifier.fillMaxWidth(),
                            label = { Text(if (showingArchive) context.getString(R.string.search_archive) else context.getString(R.string.search_medicines)) },
                            singleLine = true, trailingIcon = if (medicineSearch.isNotEmpty()) {
                                { TextButton(onClick = { medicineSearch = "" }) { Text(context.getString(R.string.clear)) } }
                            } else null)
                    }
                    val visiblePlans = plans.filter {
                        it.archived == showingArchive && it.name.contains(medicineSearch.trim(), ignoreCase = true)
                    }
                    if (visiblePlans.isEmpty()) item {
                        EmptyCard(when {
                            medicineSearch.isNotBlank() -> context.getString(R.string.no_medicines_match_your_search)
                            showingArchive -> context.getString(R.string.no_archived_medicines)
                            else -> context.getString(R.string.no_medicine_schedules_yet)
                        })
                    }
                    val pendingByPlan = doses.filter {
                        it.state == PENDING && it.day <= today + 1 && now < it.expires(zone)
                    }.groupBy { it.planId }
                    val balances = stock.associate { it.planId to it.balance }
                    if (profiles.size > 1 && !showingArchive) item {
                        val pendingAcrossProfiles = allDoses.filter {
                            it.state == PENDING && it.day <= today + 1 && now < it.expires(zone)
                        }.groupBy { it.planId }
                        fun dayStart(day: Long) = LocalDate.ofEpochDay(day).atStartOfDay(zone).toInstant().toEpochMilli()
                        val alerts = buildList {
                            for (plan in allPlans) {
                                if (plan.archived) continue
                                val owner = profiles.firstOrNull { it.id == plan.profileId }?.name ?: continue
                                val reportDay = plan.reportEnd()?.toEpochDay()
                                if (reportDay != null && reportDay <= today + 30) {
                                    val status = if (reportDay < today) context.getString(R.string.report_expired, dateLabel(context, reportDay))
                                        else context.getString(R.string.report_expires, dateLabel(context, reportDay))
                                    add(dayStart(reportDay) to "$owner · ${plan.name} · $status")
                                }
                                val balance = balances[plan.id] ?: continue
                                val shortage = forecastStock(plan, balance, pendingAcrossProfiles[plan.id].orEmpty(),
                                    today, zone)?.firstShort
                                if (balance <= 0 || shortage != null && shortage.day <= today + 7) {
                                    val status = if (balance <= 0) context.getString(R.string.out_of_stock)
                                        else context.getString(R.string.estimated_first_day_without_enough_stock, dateLabel(context, checkNotNull(shortage).day))
                                    val day = if (balance <= 0) today else checkNotNull(shortage).day
                                    add(dayStart(day) to "$owner · ${plan.name} · $status")
                                }
                            }
                            for (appointment in allAppointments) {
                                val owner = profiles.firstOrNull { it.id == appointment.profileId }?.name ?: continue
                                val time = appointment.startsAt(zone)
                                if (appointment.status == APPOINTMENT_SCHEDULED && time >= now && appointment.day <= today + 30) {
                                    add(time to context.getString(R.string.appointment, owner, appointment.label(context), appointment.hospital))
                                }
                            }
                        }.sortedBy { it.first }
                        if (alerts.isNotEmpty()) OutlinedCard(Modifier.fillMaxWidth()) {
                            Column {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) { showFamilyAlerts = !showFamilyAlerts }
                                    .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(context.getString(R.string.family_overview_alerts, alerts.size), Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall)
                                    Icon(painterResource(if (showFamilyAlerts) R.drawable.ic_card_collapse else R.drawable.ic_card_expand),
                                        contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                if (showFamilyAlerts) {
                                    Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        alerts.forEach { (_, label) -> Text(label, style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                        }
                    }
                    items(visiblePlans, key = { it.id }) { plan ->
                        var expanded by rememberSaveable(plan.id) { mutableStateOf(false) }
                        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                                        .clickable(role = Role.Button, onClickLabel = if (expanded) context.getString(R.string.collapse_details) else context.getString(R.string.expand_details)) {
                                            expanded = !expanded
                                        }, verticalAlignment = Alignment.CenterVertically) {
                                        Text(plan.name, Modifier.weight(1f, fill = false),
                                            style = MaterialTheme.typography.titleMedium)
                                        Icon(painterResource(if (expanded) R.drawable.ic_card_collapse else R.drawable.ic_card_expand),
                                            contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    if (plan.archived) {
                                        CardAction(R.drawable.ic_card_restore, context.getString(R.string.unarchive)) {
                                            scope.launch { store.setArchived(plan.id, false) }
                                        }
                                    } else {
                                        CardAction(R.drawable.ic_card_edit, context.getString(R.string.edit)) { editorId = plan.id }
                                        CardAction(if (plan.active) R.drawable.ic_card_pause else R.drawable.ic_card_play,
                                            if (plan.active) context.getString(R.string.pause) else context.getString(R.string.resume)) {
                                            scope.launch { store.save(plan.copy(active = !plan.active)) }
                                        }
                                        CardAction(R.drawable.ic_card_archive, context.getString(R.string.archive_175)) {
                                            archivePlanId = plan.id
                                        }
                                    }
                                    CardAction(R.drawable.ic_card_delete, context.getString(R.string.delete), MaterialTheme.colorScheme.error) {
                                        deletePlanId = plan.id
                                    }
                                }
                                val days = if (plan.days == ALL_DAYS) context.getString(R.string.every_day) else weekdays.filterIndexed { index, _ ->
                                    plan.days and (1 shl index) != 0
                                }.joinToString(", ") { context.getString(it) }
                                val slots = plan.doseSlots()
                                val timing = if (plan.manualTracking) context.getString(R.string.report_and_stock)
                                    else if (slots.first() < 0) context.getString(R.string.no_fixed_time_daily_doses, slots.size)
                                    else slots.joinToString(" / ") { timeLabel(context, it) }
                                Text(listOf(plan.amount, days, timing).filter(String::isNotBlank).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall)
                                if (expanded) {
                                    plan.usageNote?.let { Text(context.getString(R.string.usage_note, it), style = MaterialTheme.typography.bodySmall) }
                                    Text(plan.end?.let { "\${dateLabel(context, plan.start)} – \${dateLabel(context, it)}" }
                                        ?: context.getString(R.string.started_on, dateLabel(context, plan.start)),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                if (!plan.active && !plan.archived) Text(context.getString(R.string.paused), color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall)
                                if (!plan.archived && plan.end?.let { it < today } == true) {
                                    Text(context.getString(R.string.treatment_period_ended), color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                                plan.reportEnd()?.let { end ->
                                    val remaining = end.toEpochDay() - today
                                    val status = when {
                                        remaining < 0 -> context.getString(R.string.report_expired_186)
                                        remaining == 0L -> context.getString(R.string.report_expires_today)
                                        remaining <= 30 -> context.getString(R.string.days_until_report_expires, remaining)
                                        else -> context.getString(R.string.has_a_report)
                                    }
                                    Text("$status · ${end.localizedDate(context)}",
                                        color = if (remaining <= 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.bodySmall)
                                    if (expanded) plan.reportPdfUri?.let { uri ->
                                        TextButton(onClick = {
                                            scope.launch { pdfError = openReportPdf(context, Uri.parse(uri)) }
                                        }) { Text(context.getString(R.string.open_report_pdf)) }
                                    }
                                }
                                val unit = plan.stockUnit
                                val balance = balances[plan.id]
                                if (unit != null && balance != null) {
                                    val pending = pendingByPlan[plan.id].orEmpty()
                                    val forecast = remember(plan, balance, pending, today, zone) {
                                        if (plan.archived) null else forecastStock(plan, balance, pending, today, zone)
                                    }
                                    val balanceLabel = if (plan.manualTracking) context.getString(R.string.last_recorded_quantity) else context.getString(R.string.remaining)
                                    Text("$balanceLabel · ${quantityLabel(balance.coerceAtLeast(0))} ${stockUnitLabel(context, unit)}" +
                                        if (balance < 0) context.getString(R.string.short_by, quantityLabel(-balance), stockUnitLabel(context, unit)) else "",
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                                    if (expanded) {
                                        if (plan.manualTracking) plan.stockCheckedAt?.let {
                                            val day = Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toEpochDay()
                                            Text(context.getString(R.string.stock_recorded, dateLabel(context, day)))
                                        }
                                        forecast?.lastCovered?.let {
                                            Text(if (plan.manualTracking) context.getString(R.string.last_covered_day, dateLabel(context, it.day))
                                                else context.getString(R.string.last_covered_dose, dateLabel(context, it.day), timeLabel(context, it.minute)))
                                        }
                                        forecast?.firstShort?.let {
                                            Text(if (plan.manualTracking) context.getString(R.string.short_day, dateLabel(context, it.day))
                                                else context.getString(R.string.short_dose, dateLabel(context, it.day), timeLabel(context, it.minute)))
                                        }
                                        if (forecast != null && forecast.lastCovered == null && forecast.firstShort == null) {
                                            Text(context.getString(R.string.stock_will_last_through_the_end_of))
                                        }
                                        if (!plan.archived) FlowRow {
                                            TextButton(onClick = { boxPlanId = plan.id }) { Text(context.getString(R.string.start_a_new_pack)) }
                                            TextButton(onClick = { stockCorrectionId = plan.id }) { Text(context.getString(R.string.correct_remaining_stock)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    val history = doses.filter { it.state != PENDING }
                    if (history.isEmpty()) item { EmptyCard(context.getString(R.string.no_completed_dose_records_yet)) }
                    items(history, key = { it.id }) { dose ->
                        DoseCard(dose, showDate = true) {
                            TextButton(onClick = { correction = dose }) { Text(context.getString(R.string.correct_record)) }
                        }
                    }
                }
                3 -> appointmentItems(
                    context,
                    appointments, now, appointmentNotifications, exact,
                    edit = { appointmentEditorId = it.id },
                    share = { shareAppointmentId = it.id },
                    importCalendar = { importCalendar = true },
                    enableNotifications = enableAppointmentNotifications, enableExact = enableExact
                )
            }
        }
    }
    if (doseSoundDialog) DoseSoundSettings(close = { doseSoundDialog = false }) {
        doseSoundDialog = false
        doseSoundMode = DoseSound.mode(context)
        onDoseSoundChanged()
    }
    if (followUpDialog) FollowUpSettings(close = { followUpDialog = false }) {
        followUpDialog = false
        scope.launch { store.refresh() }
    }
    if (backupDialog) BackupDialog(store, close = { backupDialog = false }) {
        profileId = 0L
        medicineSearch = ""
    }
    if (importCalendar) CalendarImportDialog(profiles, profileId, close = { importCalendar = false }) { draft ->
        importCalendar = false
        profileId = draft.profileId
        importedAppointment = draft
        appointmentEditorId = 0L
    }
    if (privacyDialog) AlertDialog(
        onDismissRequest = { privacyDialog = false },
        title = { Text(context.getString(R.string.privacy_title)) },
        text = { Text(context.getString(R.string.privacy_body), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { privacyDialog = false }) { Text(context.getString(R.string.close)) } }
    )
    profileNameEditorId?.let { id ->
        val creating = id == -1L
        val currentProfile = profiles.firstOrNull { it.id == id }
        var name by rememberSaveable(id) { mutableStateOf(currentProfile?.name.orEmpty()) }
        val cleanName = name.trim()
        AlertDialog(onDismissRequest = { profileNameEditorId = null },
            title = { Text(if (creating) context.getString(R.string.add_family_member) else context.getString(R.string.edit_profile_name)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(context.getString(R.string.profile_name)) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = cleanName.isNotEmpty() && profiles.none {
                        it.id != id && it.name.equals(cleanName, ignoreCase = true)
                    },
                    onClick = {
                        profileNameEditorId = null
                        scope.launch {
                            if (creating) {
                                profileId = store.addProfile(cleanName)
                                if (tab != 3) tab = 1
                            } else store.renameProfile(id, cleanName)
                        }
                    }) { Text(if (creating) context.getString(R.string.add_profile) else context.getString(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { profileNameEditorId = null }) { Text(context.getString(R.string.cancel)) } })
    }
    val editingAppointment = appointments.firstOrNull { it.id == appointmentEditorId }
    val owner = profiles.firstOrNull { it.id == profileId }
    appointments.firstOrNull { it.id == shareAppointmentId }?.let { appointment ->
        AppointmentShareDialog(appointment, owner?.name) { shareAppointmentId = null }
    }
    if (owner != null && (appointmentEditorId == 0L || editingAppointment != null)) {
        AppointmentEditor(editingAppointment, owner, importedAppointment,
            close = { appointmentEditorId = null; importedAppointment = null }) { appointment ->
            if (appointmentEditorId != null) {
                appointmentEditorId = null
                importedAppointment = null
                scope.launch { store.saveAppointment(appointment) }
            }
        }
    }
    val editing = plans.firstOrNull { it.id == editorId }
    if (editorId == 0L || editing != null) {
        PlanEditor(editing, profileId, close = { editorId = null }) { plan, initialStock, persistPdf ->
            store.save(plan, initialStock, persistPdf).also { saved ->
                if (saved) editorId = null
            }
        }
    }
    pdfError?.let { message ->
        AlertDialog(onDismissRequest = { pdfError = null }, title = { Text(context.getString(R.string.could_not_open_report_pdf)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { pdfError = null }) { Text(context.getString(R.string.ok)) } })
    }
    plans.firstOrNull { it.id == boxPlanId }?.let { plan ->
        OpenBoxDialog(plan, close = { boxPlanId = null }) { quantity ->
            boxPlanId = null
            scope.launch { store.openBox(plan.id, quantity) }
        }
    }
    plans.firstOrNull { it.id == stockCorrectionId }?.let { plan ->
        val balance = stock.firstOrNull { it.planId == plan.id }?.balance
        if (balance != null) {
            OpenBoxDialog(plan, balance, close = { stockCorrectionId = null }) { quantity ->
                stockCorrectionId = null
                scope.launch { store.correctStock(plan.id, quantity) }
            }
        }
    }
    plans.firstOrNull { it.id == archivePlanId && !it.archived }?.let { plan ->
        AlertDialog(
            onDismissRequest = { archivePlanId = null },
            title = { Text(context.getString(R.string.archive_medicine)) },
            text = {
                Text(context.getString(R.string.will_be_removed_from_my_medicines_and, plan.name) +
                    context.getString(R.string.dose_history_stock_and_report_details_will))
            },
            confirmButton = {
                TextButton(onClick = {
                    archivePlanId = null
                    scope.launch { store.setArchived(plan.id, true) }
                }) { Text(context.getString(R.string.move_to_archive)) }
            },
            dismissButton = {
                TextButton(onClick = { archivePlanId = null }) { Text(context.getString(R.string.cancel)) }
            }
        )
    }
    plans.firstOrNull { it.id == deletePlanId }?.let { plan ->
        AlertDialog(
            onDismissRequest = { deletePlanId = null },
            title = { Text(context.getString(R.string.permanently_delete_medicine)) },
            text = {
                Text(context.getString(R.string.and_its_dose_history_stock_and_report, plan.name) +
                    context.getString(R.string.reminders_will_stop_this_action_is_permanent))
            },
            confirmButton = {
                TextButton(onClick = {
                    deletePlanId = null
                    scope.launch { store.delete(plan.id) }
                }) { Text(context.getString(R.string.delete_permanently), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletePlanId = null }) { Text(context.getString(R.string.cancel)) }
            }
        )
    }
    correction?.let { dose ->
        AlertDialog(onDismissRequest = { correction = null }, title = { Text(context.getString(R.string.correct_dose_record)) },
            text = {
                Column {
                    Text("${dose.name} · ${dateLabel(context, dose.day)} · ${timeLabel(context, dose.minute)}")
                    if (dose.recordedAt != null) TextButton(onClick = {
                        correction = null
                        scope.launch { store.act(dose.id, dose.revision, UNDO, correction = true) }
                    }) { Text(context.getString(R.string.undo_dose_status)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    correction = null
                    scope.launch { store.act(dose.id, dose.revision, TAKEN, correction = true) }
                }) { Text(context.getString(R.string.take)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    correction = null
                    scope.launch { store.act(dose.id, dose.revision, SKIPPED, correction = true) }
                }) { Text(context.getString(R.string.i_skipped_it)) }
            })
    }
}

@Composable
private fun EmptyCard(message: String) {
    OutlinedCard(Modifier.fillMaxWidth()) { Text(message, Modifier.padding(16.dp)) }
}

@Composable
private fun CardAction(@DrawableRes icon: Int, label: String, tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(icon), label, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun DoseCard(dose: Dose, showDate: Boolean, usageNote: String? = null, lowStock: Boolean = false,
    actions: @Composable () -> Unit) {
    val context = LocalContext.current
    OutlinedCard(Modifier.fillMaxWidth(), colors = doseCardColors(lowStock)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val date = if (showDate) "${dateLabel(context, dose.day)} · " else ""
            val status = when (dose.state) {
                TAKEN -> context.getString(R.string.taken)
                SKIPPED -> context.getString(R.string.skipped)
                MISSED -> context.getString(R.string.unanswered)
                else -> dose.snooze?.let { context.getString(R.string.snoozed, localTimeLabel(it)) } ?: context.getString(R.string.pending)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(dose.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("$date${timeLabel(context, dose.minute)} · ${dose.amount}" +
                (dose.recordedAt?.let { context.getString(R.string.recorded_at, localTimeLabel(it)) } ?: ""),
                style = MaterialTheme.typography.bodySmall)
            usageNote?.let { Text(context.getString(R.string.usage_note, it), style = MaterialTheme.typography.bodySmall) }
            if (lowStock) Text(context.getString(R.string.stock_running_low), style = MaterialTheme.typography.labelSmall)
            actions()
        }
    }
}

@Composable
private fun doseCardColors(lowStock: Boolean): CardColors {
    if (!lowStock) return CardDefaults.outlinedCardColors()
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    return CardDefaults.outlinedCardColors(
        containerColor = if (dark) Color(0xFF413317) else Color(0xFFFFF1CD),
        contentColor = if (dark) Color(0xFFFFE6AA) else Color(0xFF453400)
    )
}

private fun localTimeLabel(millis: Long): String = Instant.ofEpochMilli(millis)
    .atZone(ZoneId.systemDefault()).format(clockFormat)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanEditor(plan: Plan?, profileId: Long, close: () -> Unit, save: suspend (Plan, Long?, Boolean) -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(plan?.name.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf(plan?.amount.orEmpty()) }
    var manualTracking by rememberSaveable { mutableStateOf(plan?.manualTracking ?: (profileId != 0L)) }
    var stockUnit by rememberSaveable { mutableStateOf(plan?.stockUnit) }
    var boxText by rememberSaveable { mutableStateOf(plan?.boxQuantity?.let(::quantityLabel).orEmpty()) }
    var initialText by rememberSaveable { mutableStateOf("") }
    var doseText by rememberSaveable { mutableStateOf(plan?.doseQuantity?.let(::quantityLabel).orEmpty()) }
    var unitMenu by remember { mutableStateOf(false) }
    var days by rememberSaveable { mutableIntStateOf(plan?.days ?: ALL_DAYS) }
    val existingFlexible = plan?.times?.startsWith("-") == true
    var flexible by rememberSaveable { mutableStateOf(existingFlexible) }
    var flexibleCount by rememberSaveable {
        mutableStateOf(if (existingFlexible) plan?.doseSlots()?.size.toString() else "1")
    }
    var usageNote by rememberSaveable { mutableStateOf(plan?.usageNote.orEmpty()) }
    var times by rememberSaveable { mutableStateOf(if (existingFlexible) "" else plan?.times.orEmpty()) }
    var start by rememberSaveable { mutableLongStateOf(plan?.start ?: LocalDate.now().toEpochDay()) }
    var end by rememberSaveable { mutableStateOf(plan?.end) }
    var reported by rememberSaveable { mutableStateOf(plan?.reportStart != null) }
    var continuousUse by rememberSaveable { mutableStateOf(plan?.continuousUse) }
    var reportStart by rememberSaveable { mutableStateOf(plan?.reportStart) }
    var reportMonths by rememberSaveable { mutableStateOf(plan?.reportMonths) }
    var reportPdfUri by rememberSaveable { mutableStateOf(plan?.reportPdfUri) }
    var pdfPicked by rememberSaveable { mutableStateOf(false) }
    var pdfError by rememberSaveable { mutableStateOf<String?>(null) }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme == "content") {
            reportPdfUri = uri.toString()
            pdfPicked = true
            pdfError = null
        }
    }
    var saving by remember { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val minutes = times.split(",").mapNotNull(String::toIntOrNull).distinct().sorted()
    val dailyCount = if (flexible) flexibleCount.toIntOrNull()?.takeIf { it in 1..24 } ?: 0 else minutes.size
    val unit = stockUnit
    val box = unit?.let { parseQuantity(boxText, it) }?.takeIf { it > 0 }
    val doseQuantity = unit?.let { parseQuantity(doseText, it) }?.takeIf { it > 0 }
    val enablingStock = unit != null && plan?.stockUnit == null
    val initial = if (enablingStock && unit != null) {
        if (initialText.isBlank()) box else parseQuantity(initialText, unit)
    } else null
    val reportEnd = reportStart?.let { day ->
        reportMonths?.let { months -> LocalDate.ofEpochDay(day).plusMonths(months.toLong()) }
    }
    val error = when {
        name.isBlank() -> context.getString(R.string.enter_the_medicine_name)
        !manualTracking && unit == null && amount.isBlank() -> context.getString(R.string.enter_the_amount_per_dose)
        unit != null && box == null -> context.getString(R.string.enter_a_valid_pack_quantity)
        unit != null && doseQuantity == null && (!manualTracking || doseText.isNotBlank()) ->
            if (manualTracking) context.getString(R.string.enter_a_valid_daily_total) else context.getString(R.string.enter_the_amount_taken_each_time)
        enablingStock && (initial == null || box == null || initial > box) ->
            context.getString(R.string.the_amount_on_hand_must_be_between)
        days == 0 -> context.getString(R.string.select_every_day_or_at_least_one)
        !manualTracking && flexible && dailyCount == 0 -> context.getString(R.string.enter_between_1_and_24_doses_per)
        !manualTracking && !flexible && minutes.isEmpty() -> context.getString(R.string.add_at_least_one_reminder_time)
        end?.let { it < start } == true -> context.getString(R.string.the_end_date_cannot_be_before_the)
        reported && reportStart == null -> context.getString(R.string.select_the_report_start_date)
        reported && reportMonths == null -> context.getString(R.string.select_the_report_duration)
        else -> null
    }

    fun selectDate(day: Long, picked: (Long) -> Unit) {
        val date = LocalDate.ofEpochDay(day)
        DatePickerDialog(context, { _, year, month, dayOfMonth ->
            picked(LocalDate.of(year, month + 1, dayOfMonth).toEpochDay())
        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }

    AlertDialog(onDismissRequest = { if (!saving) close() },
        title = { Text(if (plan == null) context.getString(R.string.add_medicine) else context.getString(R.string.edit_schedule)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(context.getString(R.string.medicine_name)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = manualTracking, role = Role.Checkbox, onValueChange = { manualTracking = it })) {
                    Checkbox(checked = manualTracking, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(context.getString(R.string.track_reports_and_stock_only))
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = reported, role = Role.Checkbox, onValueChange = { reported = it }
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(checked = reported, onCheckedChange = null)
                    Text(context.getString(R.string.has_a_report))
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(continuousUse ?: reported, role = Role.Checkbox, onValueChange = { continuousUse = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = continuousUse ?: reported, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(context.getString(R.string.long_term_medicine))
                }
                if (reported) {
                    TextButton(onClick = {
                        selectDate(reportStart ?: LocalDate.now().toEpochDay()) { reportStart = it }
                    }) {
                        Text(reportStart?.let { context.getString(R.string.report_starts, dateLabel(context, it)) } ?: context.getString(R.string.select_report_start_date))
                    }
                    Text(context.getString(R.string.report_duration))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        reportPeriods.forEach { (months, label) ->
                            FilterChip(selected = reportMonths == months,
                                onClick = { reportMonths = months }, label = { Text(context.getString(label)) })
                        }
                    }
                    reportEnd?.let { Text(context.getString(R.string.report_expires_250, it.localizedDate(context))) }
                    FlowRow {
                        TextButton(onClick = {
                            try {
                                pickPdf.launch(arrayOf(PDF_TYPE))
                            } catch (_: ActivityNotFoundException) {
                                pdfError = context.getString(R.string.the_android_file_picker_could_not_open)
                            }
                        }) { Text(if (reportPdfUri == null) context.getString(R.string.choose_report_pdf) else context.getString(R.string.replace_report_pdf)) }
                        if (reportPdfUri != null) TextButton(onClick = {
                            reportPdfUri = null
                            pdfPicked = false
                            pdfError = null
                        }) { Text(context.getString(R.string.remove_pdf_link)) }
                    }
                }
                if (plan?.stockUnit == null) {
                    Box {
                        TextButton(onClick = { unitMenu = true }) {
                            Text(unit?.let { context.getString(R.string.stock_tracking, stockUnitLabel(context, it)) } ?: context.getString(R.string.enable_stock_tracking))
                        }
                        DropdownMenu(expanded = unitMenu, onDismissRequest = { unitMenu = false }) {
                            stockUnits.forEach { choice ->
                                DropdownMenuItem(text = { Text(stockUnitLabel(context, choice)) }, onClick = {
                                    stockUnit = choice
                                    unitMenu = false
                                })
                            }
                            if (unit != null) DropdownMenuItem(text = { Text(context.getString(R.string.disable_stock_tracking)) }, onClick = {
                                stockUnit = null
                                unitMenu = false
                            })
                        }
                    }
                }
                if (unit == null && !manualTracking) {
                    OutlinedTextField(amount, { amount = it }, label = { Text(context.getString(R.string.dose_e_g_1_tablet)) }, singleLine = true)
                } else if (unit != null) {
                    QuantityField(boxText, { boxText = it }, context.getString(R.string.pack_quantity, stockUnitLabel(context, unit)), unit)
                    if (enablingStock) {
                        QuantityField(initialText, { initialText = it }, context.getString(R.string.amount_on_hand, stockUnitLabel(context, unit)), unit,
                            placeholder = context.getString(R.string.leave_blank_for_a_full_pack))
                    }
                    val doseLabel = if (manualTracking) context.getString(R.string.daily_total, stockUnitLabel(context, unit)) else context.getString(R.string.per_dose, stockUnitLabel(context, unit))
                    QuantityField(doseText, { doseText = it }, doseLabel, unit)
                    if (manualTracking) {
                        Text(context.getString(R.string.enter_the_total_amount_taken_on_each),
                            style = MaterialTheme.typography.bodySmall)
                    } else if (doseQuantity != null && dailyCount > 0) {
                        Text(context.getString(R.string.total_per_use_day, quantityLabel(doseQuantity * dailyCount), stockUnitLabel(context, unit)))
                    }
                }
                Text(context.getString(R.string.days_of_use))
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = days == ALL_DAYS,
                        role = Role.Checkbox,
                        onValueChange = { days = if (it) ALL_DAYS else 0 }
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(checked = days == ALL_DAYS, onCheckedChange = null)
                    Text(context.getString(R.string.every_day))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    weekdays.forEachIndexed { index, day ->
                        val bit = 1 shl index
                        FilterChip(selected = days and bit != 0, onClick = { days = days xor bit }, label = { Text(context.getString(day)) })
                    }
                }
                OutlinedTextField(usageNote, { usageNote = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(context.getString(R.string.usage_note_optional)) },
                    placeholder = { Text(context.getString(R.string.e_g_with_food_or_before_bed)) }, maxLines = 3)
                if (!manualTracking) Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = flexible, role = Role.Checkbox, onValueChange = { flexible = it })) {
                    Checkbox(checked = flexible, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(context.getString(R.string.track_without_fixed_times))
                }
                if (!manualTracking && plan != null && !plan.manualTracking && existingFlexible != flexible) {
                    Text(context.getString(R.string.the_new_schedule_starts_tomorrow), style = MaterialTheme.typography.bodySmall)
                }
                if (!manualTracking && flexible) {
                    OutlinedTextField(flexibleCount, { flexibleCount = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text(context.getString(R.string.doses_per_day)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text(context.getString(R.string.doses_appear_in_today_timed_notifications_are),
                        style = MaterialTheme.typography.bodySmall)
                } else if (!manualTracking) {
                    Text(context.getString(R.string.reminder_times))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        minutes.forEach { minute ->
                            OutlinedButton(onClick = { times = minutes.minus(minute).joinToString(",") }) {
                                Text("${timeLabel(context, minute)} ×")
                            }
                        }
                    }
                    TextButton(onClick = {
                        TimePickerDialog(context, { _, hour, minute ->
                            times = (minutes + (hour * 60 + minute)).distinct().sorted().joinToString(",")
                        }, 8, 0, true).show()
                    }) { Text(context.getString(R.string.add_time)) }
                }
                TextButton(onClick = { selectDate(start) { start = it } }) { Text(context.getString(R.string.start, dateLabel(context, start))) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { selectDate(end ?: start) { end = it } }) {
                        Text(end?.let { context.getString(R.string.end, dateLabel(context, it)) } ?: context.getString(R.string.add_end_date))
                    }
                    if (end != null) TextButton(onClick = { end = null }) { Text(context.getString(R.string.remove)) }
                }
                if (end?.let { it < start } == true) {
                    Text(context.getString(R.string.the_end_date_cannot_be_before_the), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (submitted && error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (reported) pdfError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled = !saving, onClick = {
                    submitted = true
                    if (error == null) {
                        saving = true
                        val doseLabel = if (unit != null && doseQuantity != null) {
                            "${quantityLabel(doseQuantity)} $unit" + if (manualTracking) context.getString(R.string.per_use_day) else ""
                        } else if (manualTracking) "" else amount.trim()
                        val slots = when {
                            manualTracking -> listOf(-1)
                            flexible -> (1..dailyCount).map { -it }
                            else -> minutes
                        }
                        val updated = Plan(plan?.id ?: 0L, name.trim(), doseLabel, days,
                            slots.joinToString(","), start, end, plan?.active ?: true,
                            stockUnit = unit, boxQuantity = box, doseQuantity = doseQuantity,
                            reportStart = reportStart.takeIf { reported },
                            reportMonths = reportMonths.takeIf { reported },
                            reportPdfUri = reportPdfUri.takeIf { reported },
                            usageNote = usageNote.trim().ifEmpty { null },
                            profileId = profileId, manualTracking = manualTracking, continuousUse = continuousUse)
                        scope.launch {
                            if (!save(updated, initial, reported && pdfPicked)) {
                                saving = false
                                pdfError = context.getString(R.string.could_not_save_pdf_access_select_the)
                            }
                        }
                    }
                }) { Text(context.getString(R.string.save)) }
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = close) { Text(context.getString(R.string.cancel)) } }
    )
}

private suspend fun openReportPdf(context: Context, uri: Uri): String? {
    val unavailable = context.getString(R.string.the_file_is_unavailable_edit_the_medicine)
    try {
        val readable = withContext(Dispatchers.IO) {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }
        if (!readable) return unavailable
        context.startActivity(Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, PDF_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        return null
    } catch (_: FileNotFoundException) {
        return unavailable
    } catch (_: SecurityException) {
        return unavailable
    } catch (_: ActivityNotFoundException) {
        return context.getString(R.string.no_pdf_viewer_was_found_on_this)
    }
}

@Composable
private fun QuantityField(
    value: String, change: (String) -> Unit, label: String, unit: String, placeholder: String? = null
) {
    OutlinedTextField(value, change, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true,
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        keyboardOptions = KeyboardOptions(keyboardType = if (unit == "mL") KeyboardType.Decimal else KeyboardType.Number))
}

@Composable
private fun OpenBoxDialog(plan: Plan, balance: Long? = null, close: () -> Unit, open: (Long) -> Unit) {
    val context = LocalContext.current
    val unit = checkNotNull(plan.stockUnit)
    val correcting = balance != null
    var text by rememberSaveable(plan.id, correcting) {
        mutableStateOf((balance?.coerceAtLeast(0) ?: plan.boxQuantity)?.let(::quantityLabel).orEmpty())
    }
    val quantity = parseQuantity(text, unit)?.takeIf { correcting || it > 0 }
    val title = if (correcting) context.getString(R.string.correct_remaining_stock) else context.getString(R.string.start_a_new_pack)
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plan.name)
                val label = if (correcting) context.getString(R.string.amount_currently_on_hand, stockUnitLabel(context, unit)) else context.getString(R.string.amount_to_add, stockUnitLabel(context, unit))
                QuantityField(text, { text = it }, label, unit)
            }
        },
        confirmButton = {
            TextButton(enabled = quantity != null, onClick = { quantity?.let(open) }) {
                Text(if (correcting) context.getString(R.string.save_quantity) else context.getString(R.string.add_to_stock))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(context.getString(R.string.cancel)) } })
}
