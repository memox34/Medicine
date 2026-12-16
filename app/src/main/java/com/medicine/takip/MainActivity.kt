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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import java.util.Locale

private val calendarFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("tr"))
private val headerFormat = DateTimeFormatter.ofPattern("d MMMM, EEEE", Locale.forLanguageTag("tr"))
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private val weekdays = listOf("Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz")
private const val ALL_DAYS = 0b1111111
private const val PDF_TYPE = "application/pdf"
private val reportPeriods = listOf(6 to "6 ay", 12 to "1 yıl", 24 to "2 yıl")
private val navigationItems = listOf(
    "Bugün" to R.drawable.ic_nav_today,
    "İlaçlar" to R.drawable.ic_nav_medicines,
    "Geçmiş" to R.drawable.ic_nav_history,
    "Randevu" to R.drawable.ic_nav_calendar
)
private fun timeLabel(minute: Int) = if (minute < 0) "Saat bağımsız · ${-minute}. kullanım"
    else LocalTime.of(minute / 60, minute % 60).format(clockFormat)
private fun dateLabel(day: Long) = LocalDate.ofEpochDay(day).format(calendarFormat)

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
    var followUpDialog by rememberSaveable { mutableStateOf(false) }
    var importCalendar by rememberSaveable { mutableStateOf(false) }
    var importedAppointment by remember { mutableStateOf<Appointment?>(null) }
    var showFamilyAlerts by rememberSaveable { mutableStateOf(false) }
    var profileId by rememberSaveable { mutableLongStateOf(0L) }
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
    val profiles = remember(savedProfiles) { savedProfiles.withPersonalProfile() }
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
            val message = if (action == TAKEN) "${dose.name} alındı" else "${dose.name} atlandı"
            if (snackbar.showSnackbar(message, actionLabel = "Geri al", duration = SnackbarDuration.Long) ==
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

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                navigationItems.forEachIndexed { index, (label, icon) ->
                    NavigationBarItem(selected = tab == index, onClick = { tab = index },
                        icon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp)) },
                        label = { Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) })
                }
            }
        }
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (tab == 1 && showingArchive) "Arşiv" else listOf("Bugün", "İlaçlarım", "Geçmiş", "Randevular")[tab],
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    if (tab == 3) {
                        TextButton(onClick = { importedAppointment = null; appointmentEditorId = 0L },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                            Text("+ Ekle", maxLines = 1)
                        }
                    }
                    Box {
                        val activeName = profiles.firstOrNull { it.id == profileId }?.name
                        TextButton(onClick = { showProfiles = true },
                            contentPadding = PaddingValues(horizontal = 6.dp)) {
                            Icon(painterResource(R.drawable.ic_profile), contentDescription = "Profil",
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
                            DropdownMenuItem(text = { Text("Aile bireyi ekle") }, onClick = {
                                showProfiles = false
                                profileNameEditorId = -1L
                            })
                            DropdownMenuItem(text = { Text("Profil adını düzenle") }, onClick = {
                                showProfiles = false
                                profileNameEditorId = profileId
                            })
                            DropdownMenuItem(text = { Text("Stok ve rapor uyarıları") }, onClick = {
                                showProfiles = false
                                followUpDialog = true
                            })
                            DropdownMenuItem(text = { Text("İlaç bildirim sesi") }, onClick = {
                                showProfiles = false
                                doseSoundDialog = true
                            })
                            DropdownMenuItem(text = { Text("Yedekle ve geri yükle") }, onClick = {
                                showProfiles = false
                                backupDialog = true
                            })
                        }
                    }
                }
                if (tab == 0) {
                    val pendingCount = todayDoses.count { it.state == PENDING && now < it.expires(zone) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(LocalDate.ofEpochDay(today).format(headerFormat), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        Text(if (pendingCount == 0) "Bekleyen doz yok" else "$pendingCount doz bekliyor",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        TextButton(contentPadding = PaddingValues(horizontal = 4.dp), onClick = {
                            val next = if (doseSoundMode == DoseSound.SILENT_MODE) DoseSound.ALARM_MODE else DoseSound.SILENT_MODE
                            DoseSound.save(context, next)
                            doseSoundMode = next
                            onDoseSoundChanged()
                        }) {
                            Text(if (doseSoundMode == DoseSound.SILENT_MODE) "Sesi aç" else "Sessize al",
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
                                    Text("Hatırlatma bildirimleri kapalı.")
                                    TextButton(onClick = enableNotifications) { Text("Bildirimleri aç") }
                                }
                                if (!exact) {
                                    Text("Kesin alarm izni kapalı. Hatırlatmalar gecikebilir.")
                                    TextButton(onClick = enableExact) { Text("Kesin alarm iznini aç") }
                                }
                            }
                        }
                    }
                    if (todayDoses.isEmpty()) item {
                        EmptyCard("Bugün için planlanmış doz yok.")
                        TextButton(onClick = { editorId = 0L }) { Text("İlaç ekle") }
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
                                    Text("Alındı", style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary, maxLines = 1)
                                }
                            }
                        } else {
                            DoseCard(dose, showDate = dose.day != today, usageNote = usageNotes[dose.planId], lowStock = lowStock) {
                                if (dose.state == PENDING && now >= dose.scheduled(zone) && now < dose.expires(zone)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { recordDose(dose, TAKEN) }) { Text("Aldım") }
                                        if (dose.hasFixedTime) {
                                            TextButton(onClick = { scope.launch { store.act(dose.id, dose.revision, SNOOZE) } }) { Text("15 dk ertele") }
                                        }
                                        TextButton(onClick = { recordDose(dose, SKIPPED) }) { Text("Atla") }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!showingArchive) Button(onClick = { editorId = 0L }) { Text("İlaç ekle") }
                            TextButton(onClick = { showingArchive = !showingArchive }) {
                                Text(if (showingArchive) "İlaçlarıma dön" else "Arşiv")
                            }
                        }
                    }
                    item {
                        OutlinedTextField(medicineSearch, { medicineSearch = it }, Modifier.fillMaxWidth(),
                            label = { Text(if (showingArchive) "Arşivde ara" else "İlaç ara") },
                            singleLine = true, trailingIcon = if (medicineSearch.isNotEmpty()) {
                                { TextButton(onClick = { medicineSearch = "" }) { Text("Temizle") } }
                            } else null)
                    }
                    val visiblePlans = plans.filter {
                        it.archived == showingArchive && it.name.contains(medicineSearch.trim(), ignoreCase = true)
                    }
                    if (visiblePlans.isEmpty()) item {
                        EmptyCard(when {
                            medicineSearch.isNotBlank() -> "Aramaya uygun ilaç bulunamadı."
                            showingArchive -> "Arşivde ilaç yok."
                            else -> "Henüz ilaç programı eklenmedi."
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
                                    val status = if (reportDay < today) "rapor süresi doldu (${dateLabel(reportDay)})"
                                        else "rapor bitişi ${dateLabel(reportDay)}"
                                    add(dayStart(reportDay) to "$owner · ${plan.name} · $status")
                                }
                                val balance = balances[plan.id] ?: continue
                                val shortage = forecastStock(plan, balance, pendingAcrossProfiles[plan.id].orEmpty(),
                                    today, zone)?.firstShort
                                if (balance <= 0 || shortage != null && shortage.day <= today + 7) {
                                    val status = if (balance <= 0) "stok yok"
                                        else "tahmini ilk yetersiz gün ${dateLabel(checkNotNull(shortage).day)}"
                                    val day = if (balance <= 0) today else checkNotNull(shortage).day
                                    add(dayStart(day) to "$owner · ${plan.name} · $status")
                                }
                            }
                            for (appointment in allAppointments) {
                                val owner = profiles.firstOrNull { it.id == appointment.profileId }?.name ?: continue
                                val time = appointment.startsAt(zone)
                                if (appointment.status == APPOINTMENT_SCHEDULED && time >= now && appointment.day <= today + 30) {
                                    add(time to "$owner · Randevu · ${appointment.label()} · ${appointment.hospital}")
                                }
                            }
                        }.sortedBy { it.first }
                        if (alerts.isNotEmpty()) OutlinedCard(Modifier.fillMaxWidth()) {
                            Column {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .clickable(role = Role.Button) { showFamilyAlerts = !showFamilyAlerts }
                                    .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Aile özeti · ${alerts.size} uyarı", Modifier.weight(1f),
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
                                        .clickable(role = Role.Button, onClickLabel = if (expanded) "Ayrıntıları daralt" else "Ayrıntıları aç") {
                                            expanded = !expanded
                                        }, verticalAlignment = Alignment.CenterVertically) {
                                        Text(plan.name, Modifier.weight(1f, fill = false),
                                            style = MaterialTheme.typography.titleMedium)
                                        Icon(painterResource(if (expanded) R.drawable.ic_card_collapse else R.drawable.ic_card_expand),
                                            contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    if (plan.archived) {
                                        CardAction(R.drawable.ic_card_restore, "Arşivden çıkar") {
                                            scope.launch { store.setArchived(plan.id, false) }
                                        }
                                    } else {
                                        CardAction(R.drawable.ic_card_edit, "Düzenle") { editorId = plan.id }
                                        CardAction(if (plan.active) R.drawable.ic_card_pause else R.drawable.ic_card_play,
                                            if (plan.active) "Duraklat" else "Devam et") {
                                            scope.launch { store.save(plan.copy(active = !plan.active)) }
                                        }
                                        CardAction(R.drawable.ic_card_archive, "Arşivle") {
                                            archivePlanId = plan.id
                                        }
                                    }
                                    CardAction(R.drawable.ic_card_delete, "Sil", MaterialTheme.colorScheme.error) {
                                        deletePlanId = plan.id
                                    }
                                }
                                val days = if (plan.days == ALL_DAYS) "Her gün" else weekdays.filterIndexed { index, _ ->
                                    plan.days and (1 shl index) != 0
                                }.joinToString(", ")
                                val slots = plan.doseSlots()
                                val timing = if (plan.manualTracking) "Rapor ve stok"
                                    else if (slots.first() < 0) "Saat bağımsız · günde ${slots.size} kullanım"
                                    else slots.joinToString(" / ") { timeLabel(it) }
                                Text(listOf(plan.amount, days, timing).filter(String::isNotBlank).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall)
                                if (expanded) {
                                    plan.usageNote?.let { Text("Kullanım notu · $it", style = MaterialTheme.typography.bodySmall) }
                                    Text(dateLabel(plan.start) + (plan.end?.let { " – " + dateLabel(it) } ?: " itibarıyla"),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                if (!plan.active && !plan.archived) Text("Duraklatıldı", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall)
                                if (!plan.archived && plan.end?.let { it < today } == true) {
                                    Text("Kullanım süresi bitti", color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                                plan.reportEnd()?.let { end ->
                                    val remaining = end.toEpochDay() - today
                                    val status = when {
                                        remaining < 0 -> "Raporun süresi doldu"
                                        remaining == 0L -> "Rapor bugün bitiyor"
                                        remaining <= 30 -> "Rapor bitimine $remaining gün kaldı"
                                        else -> "Raporlu"
                                    }
                                    Text("$status · ${end.format(calendarFormat)}",
                                        color = if (remaining <= 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.bodySmall)
                                    if (expanded) plan.reportPdfUri?.let { uri ->
                                        TextButton(onClick = {
                                            scope.launch { pdfError = openReportPdf(context, Uri.parse(uri)) }
                                        }) { Text("Rapor PDF’sini aç") }
                                    }
                                }
                                val unit = plan.stockUnit
                                val balance = balances[plan.id]
                                if (unit != null && balance != null) {
                                    val pending = pendingByPlan[plan.id].orEmpty()
                                    val forecast = remember(plan, balance, pending, today, zone) {
                                        if (plan.archived) null else forecastStock(plan, balance, pending, today, zone)
                                    }
                                    val balanceLabel = if (plan.manualTracking) "Son kayıtlı miktar" else "Kalan"
                                    Text("$balanceLabel · ${quantityLabel(balance.coerceAtLeast(0))} $unit" +
                                        if (balance < 0) " · Açık ${quantityLabel(-balance)} $unit" else "",
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                                    if (expanded) {
                                        if (plan.manualTracking) plan.stockCheckedAt?.let {
                                            val day = Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toEpochDay()
                                            Text("Stok kaydı · ${dateLabel(day)}")
                                        }
                                        forecast?.lastCovered?.let {
                                            Text("Son tam ${if (plan.manualTracking) "gün" else "doz"} (tahmini) · " +
                                                dateLabel(it.day) + if (plan.manualTracking) "" else ", ${timeLabel(it.minute)}")
                                        }
                                        forecast?.firstShort?.let {
                                            Text("İlk yetersiz ${if (plan.manualTracking) "gün" else "doz"} (tahmini) · " +
                                                dateLabel(it.day) + if (plan.manualTracking) "" else ", ${timeLabel(it.minute)}")
                                        }
                                        if (forecast != null && forecast.lastCovered == null && forecast.firstShort == null) {
                                            Text("Stok programın sonuna kadar yeterli.")
                                        }
                                        if (!plan.archived) FlowRow {
                                            TextButton(onClick = { boxPlanId = plan.id }) { Text("Yeni kutuya başla") }
                                            TextButton(onClick = { stockCorrectionId = plan.id }) { Text("Kalan miktarı düzelt") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    val history = doses.filter { it.state != PENDING }
                    if (history.isEmpty()) item { EmptyCard("Henüz tamamlanmış doz kaydı yok.") }
                    items(history, key = { it.id }) { dose ->
                        DoseCard(dose, showDate = true) {
                            TextButton(onClick = { correction = dose }) { Text("Kaydı düzelt") }
                        }
                    }
                }
                3 -> appointmentItems(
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
    profileNameEditorId?.let { id ->
        val creating = id == -1L
        val currentProfile = profiles.firstOrNull { it.id == id }
        var name by rememberSaveable(id) { mutableStateOf(currentProfile?.name.orEmpty()) }
        val cleanName = name.trim()
        AlertDialog(onDismissRequest = { profileNameEditorId = null },
            title = { Text(if (creating) "Aile bireyi ekle" else "Profil adını düzenle") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Profil adı") }, singleLine = true) },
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
                    }) { Text(if (creating) "Profili ekle" else "Kaydet") }
            },
            dismissButton = { TextButton(onClick = { profileNameEditorId = null }) { Text("Vazgeç") } })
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
        AlertDialog(onDismissRequest = { pdfError = null }, title = { Text("Rapor PDF’si açılamadı") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { pdfError = null }) { Text("Tamam") } })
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
            title = { Text("İlaç arşivlensin mi?") },
            text = {
                Text("“${plan.name}” İlaçlarım listesinden kaldırılacak ve hatırlatmaları duracak. " +
                    "Doz geçmişi, kutu ve rapor bilgileri korunacak. İlacı Arşiv’den geri getirebilirsin.")
            },
            confirmButton = {
                TextButton(onClick = {
                    archivePlanId = null
                    scope.launch { store.setArchived(plan.id, true) }
                }) { Text("Arşive taşı") }
            },
            dismissButton = {
                TextButton(onClick = { archivePlanId = null }) { Text("Vazgeç") }
            }
        )
    }
    plans.firstOrNull { it.id == deletePlanId }?.let { plan ->
        AlertDialog(
            onDismissRequest = { deletePlanId = null },
            title = { Text("İlaç kalıcı olarak silinsin mi?") },
            text = {
                Text("“${plan.name}” ile birlikte doz geçmişi, kutu ve rapor bilgileri silinecek. " +
                    "Hatırlatmalar iptal edilecek. Bu işlem geri alınamaz.")
            },
            confirmButton = {
                TextButton(onClick = {
                    deletePlanId = null
                    scope.launch { store.delete(plan.id) }
                }) { Text("Kalıcı olarak sil", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletePlanId = null }) { Text("Vazgeç") }
            }
        )
    }
    correction?.let { dose ->
        AlertDialog(onDismissRequest = { correction = null }, title = { Text("Doz kaydını düzelt") },
            text = {
                Column {
                    Text("${dose.name} · ${dateLabel(dose.day)} · ${timeLabel(dose.minute)}")
                    if (dose.recordedAt != null) TextButton(onClick = {
                        correction = null
                        scope.launch { store.act(dose.id, dose.revision, UNDO, correction = true) }
                    }) { Text("İşaretlemeyi geri al") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    correction = null
                    scope.launch { store.act(dose.id, dose.revision, TAKEN, correction = true) }
                }) { Text("Aldım") }
            },
            dismissButton = {
                TextButton(onClick = {
                    correction = null
                    scope.launch { store.act(dose.id, dose.revision, SKIPPED, correction = true) }
                }) { Text("Atladım") }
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
    OutlinedCard(Modifier.fillMaxWidth(), colors = doseCardColors(lowStock)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val date = if (showDate) "${dateLabel(dose.day)} · " else ""
            val status = when (dose.state) {
                TAKEN -> "Alındı"
                SKIPPED -> "Atlandı"
                MISSED -> "Yanıtsız"
                else -> dose.snooze?.let { "Ertelendi · ${localTimeLabel(it)}" } ?: "Bekliyor"
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(dose.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("$date${timeLabel(dose.minute)} · ${dose.amount}" +
                (dose.recordedAt?.let { " · Kayıt ${localTimeLabel(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall)
            usageNote?.let { Text("Kullanım notu · $it", style = MaterialTheme.typography.bodySmall) }
            if (lowStock) Text("Stok azalıyor", style = MaterialTheme.typography.labelSmall)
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
        name.isBlank() -> "İlaç adını gir."
        !manualTracking && unit == null && amount.isBlank() -> "Her kullanım için dozu gir."
        unit != null && box == null -> "Kutudaki miktarı geçerli bir sayı olarak gir."
        unit != null && doseQuantity == null && (!manualTracking || doseText.isNotBlank()) ->
            if (manualTracking) "Günlük toplam dozu geçerli bir sayı olarak gir." else "Her kullanımda alınan miktarı gir."
        enablingStock && (initial == null || box == null || initial > box) ->
            "Eldeki miktar sıfır ile kutudaki miktar arasında olmalı."
        days == 0 -> "Her gün kutusunu işaretle veya en az bir gün seç."
        !manualTracking && flexible && dailyCount == 0 -> "Günlük kullanım sayısını 1 ile 24 arasında gir."
        !manualTracking && !flexible && minutes.isEmpty() -> "En az bir hatırlatma saati ekle."
        end?.let { it < start } == true -> "Bitiş tarihi başlangıçtan önce olamaz."
        reported && reportStart == null -> "Rapor başlangıç tarihini seç."
        reported && reportMonths == null -> "Rapor süresini seç."
        else -> null
    }

    fun selectDate(day: Long, picked: (Long) -> Unit) {
        val date = LocalDate.ofEpochDay(day)
        DatePickerDialog(context, { _, year, month, dayOfMonth ->
            picked(LocalDate.of(year, month + 1, dayOfMonth).toEpochDay())
        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }

    AlertDialog(onDismissRequest = { if (!saving) close() },
        title = { Text(if (plan == null) "İlaç ekle" else "Programı düzenle") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("İlaç adı") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = manualTracking, role = Role.Checkbox, onValueChange = { manualTracking = it })) {
                    Checkbox(checked = manualTracking, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Sadece rapor ve stok takibi")
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = reported, role = Role.Checkbox, onValueChange = { reported = it }
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(checked = reported, onCheckedChange = null)
                    Text("Raporlu")
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(continuousUse ?: reported, role = Role.Checkbox, onValueChange = { continuousUse = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = continuousUse ?: reported, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Sürekli kullanılan ilaç")
                }
                if (reported) {
                    TextButton(onClick = {
                        selectDate(reportStart ?: LocalDate.now().toEpochDay()) { reportStart = it }
                    }) {
                        Text(reportStart?.let { "Rapor başlangıcı · ${dateLabel(it)}" } ?: "Rapor başlangıcını seç")
                    }
                    Text("Rapor süresi")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        reportPeriods.forEach { (months, label) ->
                            FilterChip(selected = reportMonths == months,
                                onClick = { reportMonths = months }, label = { Text(label) })
                        }
                    }
                    reportEnd?.let { Text("Rapor bitişi · ${it.format(calendarFormat)}") }
                    FlowRow {
                        TextButton(onClick = {
                            try {
                                pickPdf.launch(arrayOf(PDF_TYPE))
                            } catch (_: ActivityNotFoundException) {
                                pdfError = "Bu telefonda Android dosya seçicisi açılamadı."
                            }
                        }) { Text(if (reportPdfUri == null) "Rapor PDF’si seç" else "Rapor PDF’sini değiştir") }
                        if (reportPdfUri != null) TextButton(onClick = {
                            reportPdfUri = null
                            pdfPicked = false
                            pdfError = null
                        }) { Text("PDF bağlantısını kaldır") }
                    }
                }
                if (plan?.stockUnit == null) {
                    Box {
                        TextButton(onClick = { unitMenu = true }) {
                            Text(unit?.let { "Kutu takibi · $it" } ?: "Kutu takibi ekle")
                        }
                        DropdownMenu(expanded = unitMenu, onDismissRequest = { unitMenu = false }) {
                            stockUnits.forEach { choice ->
                                DropdownMenuItem(text = { Text(choice) }, onClick = {
                                    stockUnit = choice
                                    unitMenu = false
                                })
                            }
                            if (unit != null) DropdownMenuItem(text = { Text("Kutu takibini kaldır") }, onClick = {
                                stockUnit = null
                                unitMenu = false
                            })
                        }
                    }
                }
                if (unit == null && !manualTracking) {
                    OutlinedTextField(amount, { amount = it }, label = { Text("Doz (ör. 1 tablet)") }, singleLine = true)
                } else if (unit != null) {
                    QuantityField(boxText, { boxText = it }, "Kutudaki miktar ($unit)", unit)
                    if (enablingStock) {
                        QuantityField(initialText, { initialText = it }, "Eldeki miktar ($unit)", unit,
                            placeholder = "Boş bırakırsan tam kutu")
                    }
                    val doseLabel = if (manualTracking) "Günlük toplam doz ($unit)" else "Her kullanımda ($unit)"
                    QuantityField(doseText, { doseText = it }, doseLabel, unit)
                    if (manualTracking) {
                        Text("Bitiş tahmini için kullanım günlerindeki toplam miktarı gir.",
                            style = MaterialTheme.typography.bodySmall)
                    } else if (doseQuantity != null && dailyCount > 0) {
                        Text("Kullanım günü toplamı · ${quantityLabel(doseQuantity * dailyCount)} $unit")
                    }
                }
                Text("Kullanım günleri")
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
                    Text("Her gün")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    weekdays.forEachIndexed { index, day ->
                        val bit = 1 shl index
                        FilterChip(selected = days and bit != 0, onClick = { days = days xor bit }, label = { Text(day) })
                    }
                }
                OutlinedTextField(usageNote, { usageNote = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Kullanım notu (isteğe bağlı)") },
                    placeholder = { Text("Ör. tok karnına veya yatmadan önce") }, maxLines = 3)
                if (!manualTracking) Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = flexible, role = Role.Checkbox, onValueChange = { flexible = it })) {
                    Checkbox(checked = flexible, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Saat bağımsız takip")
                }
                if (!manualTracking && plan != null && !plan.manualTracking && existingFlexible != flexible) {
                    Text("Yeni saat düzeni yarından itibaren geçerli olur.", style = MaterialTheme.typography.bodySmall)
                }
                if (!manualTracking && flexible) {
                    OutlinedTextField(flexibleCount, { flexibleCount = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Günlük kullanım sayısı") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("Dozlar Bugün ekranında görünür. Saatli bildirim gönderilmez.",
                        style = MaterialTheme.typography.bodySmall)
                } else if (!manualTracking) {
                    Text("Hatırlatma saatleri")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        minutes.forEach { minute ->
                            OutlinedButton(onClick = { times = minutes.minus(minute).joinToString(",") }) {
                                Text("${timeLabel(minute)} ×")
                            }
                        }
                    }
                    TextButton(onClick = {
                        TimePickerDialog(context, { _, hour, minute ->
                            times = (minutes + (hour * 60 + minute)).distinct().sorted().joinToString(",")
                        }, 8, 0, true).show()
                    }) { Text("Saat ekle") }
                }
                TextButton(onClick = { selectDate(start) { start = it } }) { Text("Başlangıç · ${dateLabel(start)}") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { selectDate(end ?: start) { end = it } }) {
                        Text(end?.let { "Bitiş · ${dateLabel(it)}" } ?: "Bitiş tarihi ekle")
                    }
                    if (end != null) TextButton(onClick = { end = null }) { Text("Kaldır") }
                }
                if (end?.let { it < start } == true) {
                    Text("Bitiş tarihi başlangıçtan önce olamaz.", color = MaterialTheme.colorScheme.error)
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
                            "${quantityLabel(doseQuantity)} $unit" + if (manualTracking) " / kullanım günü" else ""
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
                                pdfError = "PDF erişimi kaydedilemedi. Dosyayı yeniden seç veya bağlantıyı kaldır."
                            }
                        }
                    }
                }) { Text("Kaydet") }
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = close) { Text("Vazgeç") } }
    )
}

private suspend fun openReportPdf(context: Context, uri: Uri): String? {
    val unavailable = "Dosyaya erişilemiyor. İlaç kaydını düzenleyip PDF’yi yeniden seç."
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
        return "Telefonda PDF açabilen bir uygulama bulunamadı."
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
    val unit = checkNotNull(plan.stockUnit)
    val correcting = balance != null
    var text by rememberSaveable(plan.id, correcting) {
        mutableStateOf((balance?.coerceAtLeast(0) ?: plan.boxQuantity)?.let(::quantityLabel).orEmpty())
    }
    val quantity = parseQuantity(text, unit)?.takeIf { correcting || it > 0 }
    val title = if (correcting) "Kalan miktarı düzelt" else "Yeni kutuya başla"
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plan.name)
                val label = if (correcting) "Şu an elindeki miktar ($unit)" else "Stoğa eklenecek miktar ($unit)"
                QuantityField(text, { text = it }, label, unit)
            }
        },
        confirmButton = {
            TextButton(enabled = quantity != null, onClick = { quantity?.let(open) }) {
                Text(if (correcting) "Miktarı kaydet" else "Stoğa ekle")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } })
}
