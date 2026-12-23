package com.medicine.takip

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun TrackerSettings(
    modifier: Modifier,
    onBack: () -> Unit,
    onSound: () -> Unit,
    onAlerts: () -> Unit,
    onBackup: () -> Unit,
    onPrivacy: () -> Unit
) {
    val context = LocalContext.current
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.settings_back)) }
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            item { SettingsHeading(R.string.settings_notifications) }
            item { SettingsAction(R.string.medicine_notification_sound, onSound) }
            item { SettingsAction(R.string.stock_and_report_alerts, onAlerts) }
            item { HorizontalDivider() }
            item { SettingsAction(R.string.back_up_and_restore, onBackup) }
            item { HorizontalDivider() }
            item { SettingsHeading(R.string.settings_language_appearance) }
            if (Build.VERSION.SDK_INT >= 33) {
                item {
                    SettingsAction(R.string.app_language) {
                        context.startActivity(Intent(
                            Settings.ACTION_APP_LOCALE_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        ))
                    }
                }
            } else {
                item { ListItem(headlineContent = { Text(stringResource(R.string.settings_system_language)) }) }
            }
            item { ListItem(headlineContent = { Text(stringResource(R.string.settings_system_theme)) }) }
            item { HorizontalDivider() }
            item { SettingsAction(R.string.privacy_title, onPrivacy) }
        }
    }
}

@Composable
private fun SettingsHeading(label: Int) {
    Text(
        stringResource(label),
        Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall
    )
}

@Composable
private fun SettingsAction(label: Int, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        modifier = Modifier.clickable(onClick = onClick)
    )
}
