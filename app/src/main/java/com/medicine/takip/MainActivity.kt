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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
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

private val teal = Color(0xFF156754)
private val calendarFormat = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("tr"))
private val headerFormat = DateTimeFormatter.ofPattern("d MMMM, EEEE", Locale.forLanguageTag("tr"))
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private val weekdays = listOf("Pzt", "Sal", "Çar", "Per", "Cum", "Cmt", "Paz")
private const val ALL_DAYS = 0b1111111
private const val PDF_TYPE = "application/pdf"
private val reportPeriods = listOf(6 to "6 ay", 12 to "1 yıl", 24 to "2 yıl")
private fun timeLabel(minute: Int) = LocalTime.of(minute / 60, minute % 60).format(clockFormat)
private fun dateLabel(day: Long) = LocalDate.ofEpochDay(day).format(calendarFormat)

class MainActivity : ComponentActivity() {
    private val store by lazy { DoseStore.get(this) }
    private var notifications by mutableStateOf(false)
    private var exact by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = teal, background = Color(0xFFF3F7F5), surface = Color.White,
                secondaryContainer = Color(0xFFD9EEE5), onSecondaryContainer = Color(0xFF12493D)
            )) {
                Tracker(store, notifications, exact, ::enableNotifications, ::enableExact)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        notifications = Reminders.enabled(this)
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tracker(
    store: DoseStore, notifications: Boolean, exact: Boolean,
    enableNotifications: () -> Unit, enableExact: () -> Unit
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var editorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var correction by remember { mutableStateOf<Dose?>(null) }
    var boxPlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deletePlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pdfError by rememberSaveable { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
    val plans by remember { store.dao.observePlans() }.collectAsState(emptyList())
    val stock by remember { store.dao.observeStock() }.collectAsState(emptyList())
    val doses by remember(today) { store.dao.observeDoses(today) }.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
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
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                listOf("Bugün" to "◷", "İlaçlar" to "+", "Geçmiş" to "✓").forEachIndexed { index, item ->
                    NavigationBarItem(selected = tab == index, onClick = { tab = index },
                        icon = { Text(item.second, style = MaterialTheme.typography.titleLarge) },
                        label = { Text(item.first) })
                }
            }
        }
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("İlaç Takibim", color = teal, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                Text(listOf("Bugün", "İlaçlarım", "Geçmiş")[tab], style = MaterialTheme.typography.headlineLarge)
                if (tab == 0) Text(LocalDate.ofEpochDay(today).format(headerFormat))
            }
            when (tab) {
                0 -> {
                    if (!notifications || !exact) item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                            Column(Modifier.padding(16.dp)) {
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
                    val zone = ZoneId.systemDefault()
                    val upcoming = doses.filter {
                        it.day == today || (it.state == PENDING && it.snooze != null && it.day < today)
                    }.sortedWith(compareBy({ it.day }, { it.minute }))
                    if (upcoming.isEmpty()) item {
                        EmptyCard("Bugün için planlanmış doz yok.")
                        TextButton(onClick = { editorId = 0L }) { Text("İlaç ekle") }
                    }
                    items(upcoming, key = { it.id }) { dose ->
                        DoseCard(dose, showDate = dose.day != today) {
                            if (dose.state == PENDING && now >= dose.scheduled(zone) && now < dose.expires(zone)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Button(onClick = { scope.launch { store.act(dose.id, dose.revision, TAKEN) } }) { Text("Aldım") }
                                    TextButton(onClick = { scope.launch { store.act(dose.id, dose.revision, SNOOZE) } }) { Text("15 dk ertele") }
                                    TextButton(onClick = { scope.launch { store.act(dose.id, dose.revision, SKIPPED) } }) { Text("Atla") }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    item { Button(onClick = { editorId = 0L }) { Text("İlaç ekle") } }
                    if (plans.isEmpty()) item { EmptyCard("Henüz ilaç programı eklenmedi.") }
                    val zone = ZoneId.systemDefault()
                    val pendingByPlan = doses.filter {
                        it.state == PENDING && it.day <= today + 1 && now < it.expires(zone)
                    }.groupBy { it.planId }
                    val balances = stock.associate { it.planId to it.balance }
                    items(plans, key = { it.id }) { plan ->
                        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(plan.name, style = MaterialTheme.typography.titleLarge)
                                Text(plan.amount)
                                val days = if (plan.days == ALL_DAYS) "Her gün" else weekdays.filterIndexed { index, _ ->
                                    plan.days and (1 shl index) != 0
                                }.joinToString(", ")
                                Text(days + " · " + plan.times.split(",").joinToString(" / ") { timeLabel(it.toInt()) })
                                Text(dateLabel(plan.start) + (plan.end?.let { " – " + dateLabel(it) } ?: " itibarıyla"))
                                if (!plan.active) Text("Duraklatıldı", color = teal)
                                plan.reportEnd()?.let { end ->
                                    val remaining = end.toEpochDay() - today
                                    val status = when {
                                        remaining < 0 -> "Raporun süresi doldu"
                                        remaining == 0L -> "Rapor bugün bitiyor"
                                        remaining <= 30 -> "Rapor bitimine $remaining gün kaldı"
                                        else -> "Raporlu"
                                    }
                                    Text(status, color = if (remaining <= 30) MaterialTheme.colorScheme.error else teal)
                                    Text("Rapor bitişi · ${end.format(calendarFormat)}")
                                    plan.reportPdfUri?.let { uri ->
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
                                        forecastStock(plan, balance, pending, today, zone)
                                    }
                                    Text("Kalan · ${quantityLabel(balance.coerceAtLeast(0))} $unit", color = teal)
                                    if (balance < 0) Text("Stok açığı · ${quantityLabel(-balance)} $unit")
                                    forecast?.lastCovered?.let {
                                        Text("Son tam doz (tahmini) · ${dateLabel(it.day)}, ${timeLabel(it.minute)}")
                                    }
                                    forecast?.firstShort?.let {
                                        Text("İlk yetersiz doz (tahmini) · ${dateLabel(it.day)}, ${timeLabel(it.minute)}")
                                    }
                                    if (forecast != null && forecast.lastCovered == null && forecast.firstShort == null) {
                                        Text("Stok programın sonuna kadar yeterli.")
                                    }
                                    TextButton(onClick = { boxPlanId = plan.id }) { Text("Yeni kutuya başla") }
                                }
                                FlowRow {
                                    TextButton(onClick = { editorId = plan.id }) { Text("Düzenle") }
                                    TextButton(onClick = { scope.launch { store.save(plan.copy(active = !plan.active)) } }) {
                                        Text(if (plan.active) "Duraklat" else "Devam et")
                                    }
                                    TextButton(onClick = { deletePlanId = plan.id }) {
                                        Text("Sil", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    val history = doses.filter { it.state != PENDING }
                    if (history.isEmpty()) item { EmptyCard("Henüz tamamlanmış doz kaydı yok.") }
                    items(history, key = { it.id }) { dose ->
                        DoseCard(dose, showDate = true) {
                            TextButton(onClick = { correction = dose }) { Text("Kaydı düzelt") }
                        }
                    }
                }
            }
        }
    }
    val editing = plans.firstOrNull { it.id == editorId }
    if (editorId == 0L || editing != null) {
        PlanEditor(editing, close = { editorId = null }) { plan, initialStock, persistPdf ->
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
    plans.firstOrNull { it.id == deletePlanId }?.let { plan ->
        AlertDialog(
            onDismissRequest = { deletePlanId = null },
            title = { Text("İlaç silinsin mi?") },
            text = { Text("“${plan.name}” ile birlikte doz geçmişi ve kutu kayıtları silinecek. Bu işlem geri alınamaz.") },
            confirmButton = {
                TextButton(onClick = {
                    deletePlanId = null
                    scope.launch { store.delete(plan.id) }
                }) { Text("İlacı sil", color = MaterialTheme.colorScheme.error) }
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
private fun DoseCard(dose: Dose, showDate: Boolean, actions: @Composable () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            val date = if (showDate) "${dateLabel(dose.day)} · " else ""
            Text(date + timeLabel(dose.minute), style = MaterialTheme.typography.labelLarge, color = teal)
            Text(dose.name, style = MaterialTheme.typography.titleLarge)
            Text(dose.amount)
            val status = when (dose.state) {
                TAKEN -> "Alındı"
                SKIPPED -> "Atlandı"
                MISSED -> "Yanıtsız"
                else -> dose.snooze?.let { "Ertelendi · ${localTimeLabel(it)}" } ?: "Bekliyor"
            }
            Text(status + (dose.recordedAt?.let { " · Kayıt ${localTimeLabel(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall)
            actions()
        }
    }
}

private fun localTimeLabel(millis: Long): String = Instant.ofEpochMilli(millis)
    .atZone(ZoneId.systemDefault()).format(clockFormat)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanEditor(plan: Plan?, close: () -> Unit, save: suspend (Plan, Long?, Boolean) -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(plan?.name.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf(plan?.amount.orEmpty()) }
    var stockUnit by rememberSaveable { mutableStateOf(plan?.stockUnit) }
    var boxText by rememberSaveable { mutableStateOf(plan?.boxQuantity?.let(::quantityLabel).orEmpty()) }
    var initialText by rememberSaveable { mutableStateOf("") }
    var doseText by rememberSaveable { mutableStateOf(plan?.doseQuantity?.let(::quantityLabel).orEmpty()) }
    var unitMenu by remember { mutableStateOf(false) }
    var days by rememberSaveable { mutableIntStateOf(plan?.days ?: ALL_DAYS) }
    var times by rememberSaveable { mutableStateOf(plan?.times.orEmpty()) }
    var start by rememberSaveable { mutableLongStateOf(plan?.start ?: LocalDate.now().toEpochDay()) }
    var end by rememberSaveable { mutableStateOf(plan?.end) }
    var reported by rememberSaveable { mutableStateOf(plan?.reportStart != null) }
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
        unit == null && amount.isBlank() -> "Her kullanım için dozu gir."
        unit != null && box == null -> "Kutudaki miktarı geçerli bir sayı olarak gir."
        unit != null && doseQuantity == null -> "Her kullanımda alınan miktarı gir."
        enablingStock && (initial == null || box == null || initial > box) ->
            "Eldeki miktar sıfır ile kutudaki miktar arasında olmalı."
        days == 0 -> "Her gün kutusunu işaretle veya en az bir gün seç."
        minutes.isEmpty() -> "En az bir hatırlatma saati ekle."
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
                if (unit == null) {
                    OutlinedTextField(amount, { amount = it }, label = { Text("Doz (ör. 1 tablet)") }, singleLine = true)
                } else {
                    QuantityField(boxText, { boxText = it }, "Kutudaki miktar ($unit)", unit)
                    if (enablingStock) {
                        QuantityField(initialText, { initialText = it }, "Eldeki miktar ($unit)", unit,
                            placeholder = "Boş bırakırsan tam kutu")
                    }
                    QuantityField(doseText, { doseText = it }, "Her kullanımda ($unit)", unit)
                    if (doseQuantity != null && minutes.isNotEmpty()) {
                        Text("Kullanım günü toplamı · ${quantityLabel(doseQuantity * minutes.size)} $unit")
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
                            "${quantityLabel(doseQuantity)} $unit"
                        } else amount.trim()
                        val updated = Plan(plan?.id ?: 0L, name.trim(), doseLabel, days,
                            minutes.joinToString(","), start, end, plan?.active ?: true,
                            stockUnit = unit, boxQuantity = box, doseQuantity = doseQuantity,
                            reportStart = reportStart.takeIf { reported },
                            reportMonths = reportMonths.takeIf { reported },
                            reportPdfUri = reportPdfUri.takeIf { reported })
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
private fun OpenBoxDialog(plan: Plan, close: () -> Unit, open: (Long) -> Unit) {
    val unit = checkNotNull(plan.stockUnit)
    var text by rememberSaveable(plan.id) { mutableStateOf(plan.boxQuantity?.let(::quantityLabel).orEmpty()) }
    val quantity = parseQuantity(text, unit)?.takeIf { it > 0 }
    AlertDialog(onDismissRequest = close, title = { Text("Yeni kutuya başla") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plan.name)
                QuantityField(text, { text = it }, "Stoğa eklenecek miktar ($unit)", unit)
            }
        },
        confirmButton = {
            TextButton(enabled = quantity != null, onClick = { quantity?.let(open) }) { Text("Stoğa ekle") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } })
}
