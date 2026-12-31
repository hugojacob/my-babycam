/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.babycam.ui.components.GuardTopAppBar
import com.babycam.ui.components.InfoIconButton
import com.babycam.ui.components.InfoTooltipBottomSheet
import com.babycam.ui.components.InfoTooltipContent
import com.babycam.ui.components.LabelWithInfo
import com.babycam.ui.components.launchSystemSettingsTarget
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen
import com.babycam.ui.viewmodels.AndroidSetupSystemInspector
import com.babycam.ui.viewmodels.SetupChecklistRowId
import com.babycam.ui.viewmodels.SetupChecklistUiState
import com.babycam.ui.viewmodels.SetupExternalTarget

@Composable
fun SetupChecklistScreen(
    uiState: SetupChecklistUiState,
    hasCameras: Boolean,
    onBack: () -> Unit,
    onRefreshChecks: () -> Unit,
    onExternalSettingsClick: () -> Unit,
    onDismissPixel3Tip: () -> Unit,
    onNavigateCameras: () -> Unit,
    onNavigateAddCamera: () -> Unit,
    onNavigateEditCamera: (String) -> Unit,
    onSetShowNotificationRationale: (Boolean) -> Unit = {},
    onMarkNotificationPermissionAttempted: () -> Unit = {},
    shouldShowNotificationRationaleOverride: (() -> Boolean)? = null,
    onLaunchNotificationPermissionRequestOverride: (() -> Unit)? = null,
    onLaunchExternalIntent: ((Context, SetupExternalTarget) -> Unit)? = null
) {
    val context = LocalContext.current
    var activeTooltip by remember { mutableStateOf<InfoTooltipContent?>(null) }
    var localShowRationale by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        onRefreshChecks()
    }

    val launchTarget: (SetupExternalTarget) -> Unit = { target ->
        onExternalSettingsClick()
        if (onLaunchExternalIntent != null) {
            onLaunchExternalIntent(context, target)
        } else {
            launchSystemSettingsTarget(context, AndroidSetupSystemInspector.buildIntent(context, target))
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onMarkNotificationPermissionAttempted()
        onRefreshChecks()
        if (!granted) {
            val activity = context.findActivity()
            val showRationale = shouldShowNotificationRationaleOverride?.invoke()
                ?: (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS
                ))
            if (!showRationale) {
                // Permanently denied: direct user to system App Notification Settings with TTL guard
                launchTarget(SetupExternalTarget.APP_NOTIFICATIONS)
            }
        }
    }

    fun triggerNotificationPermissionFlow() {
        val permGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (permGranted && uiState.notificationsEnabled) {
            launchTarget(SetupExternalTarget.FULL_SCREEN_INTENT)
            return
        }

        val activity = context.findActivity()
        val shouldShowRationale = shouldShowNotificationRationaleOverride?.invoke()
            ?: (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS
            ))

        when {
            shouldShowRationale -> {
                localShowRationale = true
                onSetShowNotificationRationale(true)
            }
            uiState.notificationPermissionAttempted -> {
                // Previously denied and no rationale available -> permanent denial settings redirect
                launchTarget(SetupExternalTarget.APP_NOTIFICATIONS)
            }
            else -> {
                onMarkNotificationPermissionAttempted()
                if (onLaunchNotificationPermissionRequestOverride != null) {
                    onLaunchNotificationPermissionRequestOverride()
                } else {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    if (uiState.showNotificationRationaleDialog || localShowRationale) {
        AlertDialog(
            onDismissRequest = {
                localShowRationale = false
                onSetShowNotificationRationale(false)
            },
            title = { Text("Allow Notifications for Screen Wake") },
            text = {
                Text("BabyCam uses a silent notification solely to wake your phone screen when a scheduled baby cry or camera motion alert arrives.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        localShowRationale = false
                        onSetShowNotificationRationale(false)
                        onMarkNotificationPermissionAttempted()
                        if (onLaunchNotificationPermissionRequestOverride != null) {
                            onLaunchNotificationPermissionRequestOverride()
                        } else {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                ) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        localShowRationale = false
                        onSetShowNotificationRationale(false)
                    }
                ) {
                    Text("Not now")
                }
            }
        )
    }

    InfoTooltipBottomSheet(
        tooltip = activeTooltip,
        onDismiss = { activeTooltip = null }
    )

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            GuardTopAppBar(
                title = "Setup Checklist",
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
                .testTag("setup_checklist_screen")
        ) {
            // Conditional Keystore credential recovery banner
            if (uiState.camerasRequiringPasswordReentry.isNotEmpty()) {
                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.error),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("password_reentry_banner")
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                            Text(
                                text = "Camera password re-entry needed",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = "One or more imported or Keystore-reset cameras need their password entered before streaming or motion alerts can connect.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        uiState.camerasRequiringPasswordReentry.forEach { cam ->
                            FilledTonalButton(
                                onClick = { onNavigateEditCamera(cam.id) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Enter password for ${cam.displayName}")
                            }
                        }
                    }
                }
            }

            // Android Display Screen Timeout card
            ElevatedCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        LabelWithInfo(
                            label = "Screen turn-off timer",
                            onInfoClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Screen turn-off timer",
                                    description = "BabyCam lets Android's own Display Screen Timeout turn the screen off naturally after an alert wakes your phone. Set a 1-2 minute timeout in Display Settings."
                                )
                            }
                        )
                        Text(
                            text = "Currently ${uiState.screenTimeoutLabel} · Android Display Settings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { launchTarget(SetupExternalTarget.DISPLAY_SETTINGS) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("display_timeout_button")
                    ) {
                        Text("Adjust", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            // Checklist rows
            uiState.items.forEach { item ->
                val borderColor = when {
                    !item.isOk && item.isCritical -> MaterialTheme.colorScheme.error
                    !item.isOk -> StatusAmber
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                }
                val onPrimaryAction: () -> Unit = {
                    if (item.id == SetupChecklistRowId.FULL_SCREEN_INTENT_AND_NOTIFICATIONS && !uiState.notificationsEnabled) {
                        triggerNotificationPermissionFlow()
                    } else {
                        launchTarget(item.primaryTarget)
                    }
                }

                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (!item.isOk && item.isCritical) 1.5.dp else 1.dp,
                        color = borderColor
                    ),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("checklist_row_${item.id.name}")
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = when {
                                        item.isOk -> Icons.Rounded.CheckCircle
                                        item.isCritical -> Icons.Rounded.Error
                                        else -> Icons.Rounded.Warning
                                    },
                                    contentDescription = null,
                                    tint = when {
                                        item.isOk -> StatusGreen
                                        item.isCritical -> MaterialTheme.colorScheme.error
                                        else -> StatusAmber
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        InfoIconButton(
                                            contentDescription = "${item.title} info",
                                            onClick = { activeTooltip = tooltipForChecklistRow(item.id) }
                                        )
                                    }
                                    Text(
                                        text = item.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (!item.isOk && item.isCritical) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }

                            Spacer(Modifier.width(8.dp))

                            if (!item.isOk && item.isCritical) {
                                Button(
                                    onClick = onPrimaryAction,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("fix_button_${item.id.name}")
                                ) {
                                    Text("Fix", style = MaterialTheme.typography.labelMedium)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onPrimaryAction,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("action_button_${item.id.name}")
                                ) {
                                    Text(
                                        if (item.isOk) "Ready" else "Review",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }

                        if (item.android15Tip != null || item.secondaryTarget != null) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (item.android15Tip != null) {
                                    Text(
                                        text = item.android15Tip,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StatusAmber,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                                if (item.secondaryTarget != null && item.secondaryLabel != null) {
                                    TextButton(
                                        onClick = { launchTarget(item.secondaryTarget) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(item.secondaryLabel, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Dismissible Pixel 3 24/7 Wired Charger Tip
            if (!uiState.pixel3TipDismissed) {
                ElevatedCard(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pixel3_charger_tip")
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.BatteryChargingFull,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    "Pixel 3 24/7 charger tip",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                InfoIconButton(
                                    contentDescription = "Pixel 3 charger tip info",
                                    onClick = {
                                        activeTooltip = InfoTooltipContent(
                                            title = "Pixel 3 24/7 Charger Care",
                                            description = "Keep your dedicated Pixel 3 on a cool wired USB-C charger (5V/1A-2A) rather than a wireless Qi stand to avoid battery heat, and enable LineageOS Charging Control (80% cap) if available."
                                        )
                                    }
                                )
                            }
                            IconButton(
                                onClick = onDismissPixel3Tip,
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("dismiss_pixel3_tip")
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "Dismiss tip",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Text(
                            text = "Use a cool wired USB-C charger (avoid wireless stands) and set an 80% charge limit in LineageOS Battery Settings if available.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Camera CTA
            Spacer(Modifier.height(4.dp))
            if (!hasCameras) {
                Button(
                    onClick = onNavigateAddCamera,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Your First Camera")
                }
            } else {
                FilledTonalButton(
                    onClick = onNavigateCameras,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Manage Cameras")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmptyMonitorScreen(
    onOpenSetupChecklist: () -> Unit,
    onAddCamera: () -> Unit,
    onNavigateLog: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "BabyCam",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    IconButton(onClick = onNavigateLog) {
                        Icon(Icons.Rounded.History, contentDescription = "Alert log")
                    }
                    IconButton(onClick = onNavigateSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp)
                .testTag("empty_monitor_view")
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideocamOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        text = "No enabled cameras",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Scan your local Wi-Fi for Tapo or ONVIF cameras, enable an existing camera, or finish the Android 15 setup checklist.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onAddCamera,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add / Scan Camera")
                    }
                    FilledTonalButton(
                        onClick = onOpenSetupChecklist,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Checklist, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Setup Checklist")
                    }
                    OutlinedButton(
                        onClick = onNavigateSettings,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Settings & Import Backup")
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun tooltipForChecklistRow(rowId: SetupChecklistRowId): InfoTooltipContent = when (rowId) {
    SetupChecklistRowId.STAY_AWAKE_WHILE_CHARGING -> InfoTooltipContent(
        title = "Allow screen to sleep while charging",
        description = "BabyCam keeps your Pixel 3 plugged in 24/7. If Developer Options → \"Stay awake\" is ON, Android will never turn the OLED off after an alert. Keep it OFF so Android's Screen Timeout turns the display off cleanly."
    )
    SetupChecklistRowId.NOTIFICATION_LISTENER -> InfoTooltipContent(
        title = "Read Tapo cry notifications",
        description = "BabyCam reads Tapo baby-cry notifications silently without ever dismissing or modifying them. On sideloaded APKs in Android 15, open App Info → ⋮ → Allow restricted settings first if the Notification Access toggle is disabled."
    )
    SetupChecklistRowId.OVERLAY_PERMISSION -> InfoTooltipContent(
        title = "Bring live video to the front",
        description = "Display over other apps allows BabyCam to bring the live camera view to the front if a scheduled cry or motion alert fires while another app is open."
    )
    SetupChecklistRowId.FULL_SCREEN_INTENT_AND_NOTIFICATIONS -> InfoTooltipContent(
        title = "Wake screen for alerts",
        description = "Allows BabyCam's silent full-screen alert trigger to turn on the screen and open the live camera feed immediately when a scheduled alert arrives."
    )
    SetupChecklistRowId.BATTERY_OPTIMIZATION -> InfoTooltipContent(
        title = "Unrestricted background running",
        description = "Prevents Android Doze from delaying ONVIF motion polling or notification wakeup delivery while the phone rests on the nightstand."
    )
    SetupChecklistRowId.DO_NOT_DISTURB -> InfoTooltipContent(
        title = "Do Not Disturb allows wake-ups",
        description = "Do Not Disturb can suppress full-screen alert intents on Android 15. Turn DND off or allow BabyCam notifications to interrupt DND."
    )
}
