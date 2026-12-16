package com.medicine.takip

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
internal fun BackupDialog(store: DoseStore, close: () -> Unit, restored: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var restoreUri by rememberSaveable { mutableStateOf<String?>(null) }

    fun run(action: suspend () -> Unit, success: String) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
                message = success
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Yedekleme işlemi tamamlanamadı. Dosyayı ve erişim iznini kontrol et."
            } finally {
                busy = false
            }
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) run({ store.exportBackup(uri) }, "Yedek dosyası kaydedildi.")
    }
    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        restoreUri = uri?.toString()
    }

    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Yedekle ve geri yükle") },
        text = {
            Column {
                Text("Profiller, ilaçlar, doz geçmişi, stoklar, rapor bilgileri ve randevular yedeklenir.")
                Text("Rapor PDF’lerini ayrı sakla. Geri yükledikten sonra ilaç kartına yeniden bağlayabilirsin.")
                TextButton(enabled = !busy, onClick = {
                    create.launch("ilac-takibim-${LocalDate.now()}.json")
                }) { Text("Yedek oluştur") }
                TextButton(enabled = !busy, onClick = { select.launch(arrayOf("application/json", "text/plain")) }) {
                    Text("Yedekten geri yükle")
                }
                if (busy) LinearProgressIndicator()
                message?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("Kapat") } })

    restoreUri?.let { uri ->
        AlertDialog(onDismissRequest = { restoreUri = null }, title = { Text("Yedek geri yüklensin mi?") },
            text = { Text("Seçilen yedek bu cihazdaki mevcut kayıtların yerine geçecek.") },
            confirmButton = {
                TextButton(onClick = {
                    restoreUri = null
                    run({
                        store.restoreBackup(Uri.parse(uri))
                        restored()
                    }, "Kayıtlar geri yüklendi. Widget profilini ana ekrandan yeniden seçebilirsin.")
                }) { Text("Geri yükle", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { restoreUri = null }) { Text("Vazgeç") } })
    }
}
