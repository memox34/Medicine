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
    val context = androidx.compose.ui.platform.LocalContext.current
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
                message = context.getString(R.string.backup_could_not_complete_check_the_file)
            } finally {
                busy = false
            }
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) run({ store.exportBackup(uri) }, context.getString(R.string.backup_file_saved))
    }
    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        restoreUri = uri?.toString()
    }

    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text(context.getString(R.string.back_up_and_restore)) },
        text = {
            Column {
                Text(context.getString(R.string.back_up_profiles_medicines_dose_history_stock))
                Text(context.getString(R.string.keep_your_report_pdfs_separately_you_can))
                TextButton(enabled = !busy, onClick = {
                    create.launch("ilac-takibim-${LocalDate.now()}.json")
                }) { Text(context.getString(R.string.create_backup)) }
                TextButton(enabled = !busy, onClick = { select.launch(arrayOf("application/json", "text/plain")) }) {
                    Text(context.getString(R.string.restore_from_backup))
                }
                if (busy) LinearProgressIndicator()
                message?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text(context.getString(R.string.close)) } })

    restoreUri?.let { uri ->
        AlertDialog(onDismissRequest = { restoreUri = null }, title = { Text(context.getString(R.string.restore_backup)) },
            text = { Text(context.getString(R.string.the_selected_backup_will_replace_the_records)) },
            confirmButton = {
                TextButton(onClick = {
                    restoreUri = null
                    run({
                        store.restoreBackup(Uri.parse(uri))
                        restored()
                    }, context.getString(R.string.records_restored_you_can_select_the_widget))
                }) { Text(context.getString(R.string.restore), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { restoreUri = null }) { Text(context.getString(R.string.cancel)) } })
    }
}
