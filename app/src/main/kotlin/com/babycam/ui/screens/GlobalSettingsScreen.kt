/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.babycam.core.data.backup.ImportMode
import com.babycam.ui.components.GuardTopAppBar
import com.babycam.ui.components.InfoIconButton
import com.babycam.ui.components.InfoTooltipBottomSheet
import com.babycam.ui.components.InfoTooltipContent
import com.babycam.ui.components.LabelWithInfo
import com.babycam.ui.components.launchSystemSettingsTarget
import com.babycam.ui.viewmodels.AndroidSetupSystemInspector
import com.babycam.ui.viewmodels.GlobalSettingsUiState
import com.babycam.ui.viewmodels.SetupExternalTarget

@Composable
fun GlobalSettingsScreen(
    uiState: GlobalSettingsUiState,
    onBack: () -> Unit,
    onNavigateChecklist: () -> Unit,
    onNavigateCameras: () -> Unit,
    onNavigateSchedules: () -> Unit,
    onNavigateAlertLog: () -> Unit,
    onRefreshTimeout: () -> Unit,
    onExternalSettingsLaunch: () -> Unit,
    onMonitoringChanged: (Boolean) -> Unit,
    onDefaultSplitAudioChanged: (String?) -> Unit,
    onDebounceChanged: (Int) -> Unit,
    onTapoPackageChanged: (String) -> Unit,
    onHoldWakeLockChanged: (Boolean) -> Unit,
    onLogGroupedTapoChanged: (Boolean) -> Unit,
    onIncludePasswordsChanged: (Boolean) -> Unit,
    onToggleAdvanced: () -> Unit,
    onRequestExportPassphraseDialog: (Boolean) -> Unit,
    onUpdateExportPassphrase: (String) -> Unit,
    onExportToUri: (ContentResolver, Uri) -> Unit,
    onImportUri: (ContentResolver, Uri) -> Unit,
    onUpdateImportPassphrase: (String) -> Unit,
    onSubmitImportPassphrase: () -> Unit,
    onApplyImport: (ImportMode) -> Unit,
    onDismissImportDialogs: () -> Unit,
    onDismissStatusMessage: () -> Unit
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var activeTooltip by remember { mutableStateOf<InfoTooltipContent?>(null) }
    var showAudioMenu by remember { mutableStateOf(false) }
    var showTapoPkgDialog by remember { mutableStateOf(false) }
    var pendingExportAfterPassphrase by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onRefreshTimeout()
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onDismissStatusMessage()
        }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            onExportToUri(context.contentResolver, uri)
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportUri(context.contentResolver, uri)
        }
    }

    InfoTooltipBottomSheet(
        tooltip = activeTooltip,
        onDismiss = { activeTooltip = null }
    )

    if (uiState.showExportPassphraseDialog) {
        AlertDialog(
            onDismissRequest = {
                pendingExportAfterPassphrase = false
                onRequestExportPassphraseDialog(false)
            },
            title = { Text("Encrypt Backup Passwords") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter a passphrase to encrypt your camera passwords inside the local JSON backup (PBKDF2 + AES-GCM).")
                    OutlinedTextField(
                        value = uiState.exportPassphrase,
                        onValueChange = onUpdateExportPassphrase,
                        label = { Text("Passphrase") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRequestExportPassphraseDialog(false)
                        if (pendingExportAfterPassphrase) {
                            pendingExportAfterPassphrase = false
                            createDocumentLauncher.launch("babycam-backup.json")
                        }
                    },
                    enabled = uiState.exportPassphrase.isNotEmpty()
                ) {
                    Text("Choose File")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingExportAfterPassphrase = false
                        onRequestExportPassphraseDialog(false)
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (uiState.needsImportPassphrase) {
        AlertDialog(
            onDismissRequest = onDismissImportDialogs,
            title = { Text("Backup Passphrase Required") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This backup includes encrypted camera passwords. Enter the passphrase used when exporting.")
                    OutlinedTextField(
                        value = uiState.importPassphrase,
                        onValueChange = onUpdateImportPassphrase,
                        label = { Text("Passphrase") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    uiState.importPassphraseError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Button(onClick = onSubmitImportPassphrase) {
                    Text("Decrypt")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissImportDialogs) {
                    Text("Cancel")
                }
            }
        )
    }

    uiState.importPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = onDismissImportDialogs,
            title = { Text("Import Backup Preview") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Cameras: ${preview.cameras.size}")
                    Text("Schedules: ${preview.schedules.size}")
                    Text(
                        text = if (preview.isEncrypted) {
                            "Credentials: Encrypted passwords included"
                        } else {
                            "Credentials: Redacted (existing passwords kept on Merge)"
                        }
                    )
                    if (preview.mergeCollisions.isNotEmpty()) {
                        Text(
                            text = "${preview.mergeCollisions.size} matching host:port camera(s) will update existing entries on Merge.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onApplyImport(ImportMode.MERGE) }) {
                        Text("Merge")
                    }
                    Button(onClick = { onApplyImport(ImportMode.REPLACE) }) {
                        Text("Replace")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissImportDialogs) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showTapoPkgDialog) {
        var pkgDraft by remember(uiState.preferences.tapoPackageName) {
            mutableStateOf(uiState.preferences.tapoPackageName)
        }
        AlertDialog(
            onDismissRequest = { showTapoPkgDialog = false },
            title = { Text("Tapo App Package ID") },
            text = {
                OutlinedTextField(
                    value = pkgDraft,
                    onValueChange = { pkgDraft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onTapoPackageChanged(pkgDraft)
                        showTapoPkgDialog = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTapoPkgDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            GuardTopAppBar(
                title = "Settings",
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
                .testTag("global_settings_screen")
        ) {
            // Quick shortcuts row
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = onNavigateChecklist,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Text("Checklist", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = onNavigateCameras,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Text("Cameras", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = onNavigateSchedules,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Text("Schedules", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton(
                onClick = onNavigateAlertLog,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("View Recent Alert Log")
            }

            // Monitoring card
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
                    Text("Monitoring", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LabelWithInfo(
                            label = "Monitor for alerts",
                            onInfoClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Monitor for alerts",
                                    description = "Keeps BabyCam listening in the background for scheduled Tapo baby-cry notifications and ONVIF motion events."
                                )
                            }
                        )
                        Switch(
                            checked = uiState.preferences.monitoringEnabled,
                            onCheckedChange = onMonitoringChanged,
                            modifier = Modifier.testTag("monitoring_enabled_switch")
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LabelWithInfo(
                            label = "Screen turn-off timer",
                            onInfoClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Screen turn-off timer",
                                    description = "Controlled by Android Display Settings. When an alert wakes your phone, Android turns the screen off automatically after this idle time."
                                )
                            }
                        )
                        OutlinedButton(
                            onClick = {
                                onExternalSettingsLaunch()
                                launchDisplaySettings(context)
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text("${uiState.screenTimeoutLabel} →", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LabelWithInfo(
                            label = "Default Split View audio",
                            onInfoClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Default Split View audio",
                                    description = "Chooses which camera's audio plays first when you open Split View manually. Only one room plays audio at a time."
                                )
                            }
                        )
                        val selectedAudioCamName = uiState.cameras
                            .firstOrNull { it.id == uiState.preferences.defaultSplitAutoAudioCameraId }
                            ?.displayName ?: "First active"
                        Column {
                            OutlinedButton(
                                onClick = { showAudioMenu = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                            ) {
                                Text(selectedAudioCamName, style = MaterialTheme.typography.labelMedium)
                            }
                            DropdownMenu(
                                expanded = showAudioMenu,
                                onDismissRequest = { showAudioMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("First active camera") },
                                    onClick = {
                                        onDefaultSplitAudioChanged(null)
                                        showAudioMenu = false
                                    }
                                )
                                uiState.cameras.forEach { cam ->
                                    DropdownMenuItem(
                                        text = { Text(cam.displayName) },
                                        onClick = {
                                            onDefaultSplitAudioChanged(cam.id)
                                            showAudioMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Text(
                        "Screen brightness, speaker volume, and sleep timer follow your phone's Android settings. Alerts never play an extra chime—only live room audio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Local Backup & Restore Card
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LabelWithInfo(
                            label = "Backup & Restore",
                            onInfoClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Local JSON Backup",
                                    description = "Saves your cameras, schedules, and settings to a local JSON file. Camera names, LAN IPs, usernames, and RTSP paths are readable in the file; passwords are omitted unless encrypted with a passphrase."
                                )
                            }
                        )
                        Text("Local file", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = uiState.includeEncryptedPasswords,
                                onCheckedChange = onIncludePasswordsChanged
                            )
                            Text("Include camera passwords", style = MaterialTheme.typography.bodySmall)
                        }
                        InfoIconButton(
                            contentDescription = "Include camera passwords info",
                            onClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Encrypted Backup Passwords",
                                    description = "When unchecked, passwords are redacted from the backup file. When checked, you'll choose a passphrase to encrypt passwords with AES-GCM."
                                )
                            }
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (uiState.includeEncryptedPasswords) {
                                    pendingExportAfterPassphrase = true
                                    onRequestExportPassphraseDialog(true)
                                } else {
                                    createDocumentLauncher.launch("babycam-backup.json")
                                }
                            },
                            enabled = !uiState.isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Export Backup")
                        }
                        OutlinedButton(
                            onClick = { openDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            enabled = !uiState.isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Import Backup")
                        }
                    }
                }
            }

            // Collapsible Advanced Section
            OutlinedCard(
                onClick = onToggleAdvanced,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_advanced_toggle")
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Advanced", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Icon(
                            imageVector = if (uiState.advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null
                        )
                    }

                    AnimatedVisibility(visible = uiState.advancedExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HorizontalDivider()
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                LabelWithInfo(
                                    label = "Repeat-alert cooldown",
                                    onInfoClick = {
                                        activeTooltip = InfoTooltipContent(
                                            title = "Repeat-alert cooldown",
                                            description = "Minimum seconds between consecutive alerts from the same camera & trigger type (1 to 60 seconds)."
                                        )
                                    }
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = { onDebounceChanged(uiState.preferences.triggerDebounceSeconds - 1) },
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) { Text("-") }
                                    Text(
                                        text = "${uiState.preferences.triggerDebounceSeconds}s",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    TextButton(
                                        onClick = { onDebounceChanged(uiState.preferences.triggerDebounceSeconds + 1) },
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) { Text("+") }
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                LabelWithInfo(
                                    label = "Tapo app ID",
                                    onInfoClick = {
                                        activeTooltip = InfoTooltipContent(
                                            title = "Tapo Package ID",
                                            description = "Android package name of your Tapo app (normally com.tplink.iot)."
                                        )
                                    }
                                )
                                TextButton(onClick = { showTapoPkgDialog = true }) {
                                    Text(
                                        text = uiState.preferences.tapoPackageName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                LabelWithInfo(
                                    label = "Keep phone awake in background",
                                    onInfoClick = {
                                        activeTooltip = InfoTooltipContent(
                                            title = "Background CPU Wake Lock",
                                            description = "Normally off for Cry-only monitoring (automatically held when ONVIF motion schedules are active). Turn on only if your router delays Wi-Fi notifications."
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = uiState.preferences.holdCpuWakeLockWhileMonitoring,
                                    onCheckedChange = onHoldWakeLockChanged
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                LabelWithInfo(
                                    label = "Log grouped Tapo notifications",
                                    onInfoClick = {
                                        activeTooltip = InfoTooltipContent(
                                            title = "Log Grouped Tapo Summaries",
                                            description = "Diagnostic option that records Tapo summary notifications in the Alert Log without triggering screen wakeups."
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = uiState.preferences.logIgnoredTapoSummaries,
                                    onCheckedChange = onLogGroupedTapoChanged
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun launchDisplaySettings(context: Context) {
    launchSystemSettingsTarget(
        context,
        AndroidSetupSystemInspector.buildIntent(context, SetupExternalTarget.DISPLAY_SETTINGS)
    )
}
