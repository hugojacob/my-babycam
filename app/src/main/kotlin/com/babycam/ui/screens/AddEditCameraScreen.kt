/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.babycam.ui.components.GuardTopAppBar
import com.babycam.ui.components.InfoIconButton
import com.babycam.ui.components.InfoTooltipBottomSheet
import com.babycam.ui.components.InfoTooltipContent
import com.babycam.ui.components.LabelWithInfo
import com.babycam.ui.theme.StatusGreen
import com.babycam.ui.viewmodels.AddEditCameraUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddEditCameraScreen(
    uiState: AddEditCameraUiState,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onScanLan: () -> Unit,
    onSelectDiscovered: (com.babycam.core.onvif.DiscoveredCamera) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onPortPreset: (Int) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTestOnvif: () -> Unit,
    onTapoNameChange: (String) -> Unit,
    onTapoAliasesChange: (String) -> Unit,
    onMainUriChange: (String) -> Unit,
    onSubUriChange: (String) -> Unit,
    onCryKeywordsChange: (String) -> Unit,
    onNegativeKeywordsChange: (String) -> Unit,
    onToggleAdvanced: () -> Unit,
    onSave: () -> Unit
) {
    LaunchedEffect(uiState.savedSuccessfully) {
        if (uiState.savedSuccessfully) {
            onSaved()
        }
    }

    var activeTooltip by remember { mutableStateOf<InfoTooltipContent?>(null) }

    InfoTooltipBottomSheet(
        tooltip = activeTooltip,
        onDismiss = { activeTooltip = null }
    )

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            GuardTopAppBar(
                title = if (uiState.cameraId == null) "Add Camera" else "Edit Camera",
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
                .testTag("add_edit_camera_screen")
        ) {
            // Wi-Fi Discovery Card
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LabelWithInfo(
                            label = "Find cameras on Wi-Fi",
                            onInfoClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "ONVIF LAN Discovery",
                                    description = "Sends a local Wi-Fi multicast discovery probe (239.255.255.250:3702) to find Tapo and ONVIF cameras on your home router without cloud access."
                                )
                            }
                        )
                        FilledTonalButton(
                            onClick = onScanLan,
                            enabled = !uiState.isScanning,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("lan_scan_button")
                        ) {
                            if (uiState.isScanning) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.WifiFind, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Scan", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    uiState.scanMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    uiState.discoveredCameras.forEach { cam ->
                        OutlinedCard(
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cam.nameHint ?: "ONVIF Camera",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "${cam.host}:${cam.onvifPort}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = { onSelectDiscovered(cam) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                ) {
                                    Text("Use", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            // Camera Details Card
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    Text("Camera Details", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                    LabelWithInfo(
                        label = "Room name",
                        onInfoClick = {
                            activeTooltip = InfoTooltipContent(
                                title = "Room name",
                                description = "Friendly name shown on live video tiles, split-screen headers, and schedules."
                            )
                        }
                    )
                    OutlinedTextField(
                        value = uiState.displayName,
                        onValueChange = onDisplayNameChange,
                        placeholder = { Text("Nursery Crib") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("camera_name_input")
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1.3f)) {
                            LabelWithInfo(
                                label = "Camera IP",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "Local Camera IP",
                                        description = "Private home Wi-Fi IPv4 address only (192.168.x.x, 10.x.x.x, or 172.16-31.x.x). Public IPs and DNS hostnames are blocked for privacy."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.host,
                                onValueChange = onHostChange,
                                placeholder = { Text("192.168.1.50") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("camera_ip_input")
                            )
                        }
                        Column(modifier = Modifier.weight(0.7f)) {
                            LabelWithInfo(
                                label = "Port",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "ONVIF Port",
                                        description = "TP-Link Tapo cameras use port 2020. Other ONVIF cameras commonly use 80, 8000, or 8080."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.onvifPortText,
                                onValueChange = onPortChange,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("camera_port_input")
                            )
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "2020 Tapo" to 2020,
                            "80" to 80,
                            "8000" to 8000,
                            "8080" to 8080
                        ).forEach { (label, port) ->
                            AssistChip(
                                onClick = { onPortPreset(port) },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    LabelWithInfo(
                        label = "Camera Account username & password",
                        onInfoClick = {
                            activeTooltip = InfoTooltipContent(
                                title = "Local Camera Account",
                                description = "In the Tapo app go to Camera Settings → Advanced Settings → Camera Account. BabyCam encrypts your password locally in Android Keystore."
                            )
                        }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = uiState.username,
                            onValueChange = onUsernameChange,
                            placeholder = { Text("Username") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("camera_username_input")
                        )
                        OutlinedTextField(
                            value = uiState.password,
                            onValueChange = onPasswordChange,
                            placeholder = {
                                Text(
                                    when {
                                        uiState.requiresPasswordReentry -> "Re-enter required"
                                        uiState.hasExistingStoredPassword -> "Saved (unchanged)"
                                        else -> "Password"
                                    }
                                )
                            },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("camera_password_input")
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onTestOnvif,
                            enabled = !uiState.isTestingOnvif,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("test_onvif_button")
                        ) {
                            if (uiState.isTestingOnvif) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text("Test ONVIF & Fetch Profiles")
                        }
                        InfoIconButton(
                            contentDescription = "Test ONVIF info",
                            onClick = {
                                activeTooltip = InfoTooltipContent(
                                    title = "Test ONVIF & Fetch Profiles",
                                    description = "Synchronizes the camera clock, detects HD and SD RTSP stream addresses, checks pan/tilt capability, and checks ONVIF motion event support."
                                )
                            }
                        )
                    }

                    uiState.probeStatusMessage?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (uiState.probeIsError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                StatusGreen
                            },
                            modifier = Modifier.testTag("probe_status_text")
                        )
                    }
                }
            }

            // Tapo Name Card
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(14.dp)) {
                    LabelWithInfo(
                        label = "Camera name in Tapo app",
                        onInfoClick = {
                            activeTooltip = InfoTooltipContent(
                                title = "Tapo Notification Name",
                                description = "Exact camera name that appears inside Tapo baby-cry notifications. You can also add extra nicknames under Advanced."
                            )
                        }
                    )
                    OutlinedTextField(
                        value = uiState.tapoCameraName,
                        onValueChange = onTapoNameChange,
                        placeholder = { Text("Nursery") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tapo_name_input")
                    )
                }
            }

            // Collapsible Advanced Drawer
            OutlinedCard(
                onClick = onToggleAdvanced,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("camera_advanced_toggle")
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(14.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Advanced (custom RTSP links & cry phrases)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Icon(
                            imageVector = if (uiState.advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null
                        )
                    }

                    AnimatedVisibility(visible = uiState.advancedExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            LabelWithInfo(
                                label = "HD Main RTSP URL",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "HD Main Stream URI",
                                        description = "Used in Full-Screen view. Auto-filled when you run Test ONVIF & Fetch Profiles."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.mainStreamUri,
                                onValueChange = onMainUriChange,
                                placeholder = { Text("rtsp://192.168.1.50:554/stream1") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("main_rtsp_input")
                            )

                            LabelWithInfo(
                                label = "SD Sub RTSP URL",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "SD Sub Stream URI",
                                        description = "Used in multi-camera Split View to keep latency low and save hardware decoders."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.subStreamUri,
                                onValueChange = onSubUriChange,
                                placeholder = { Text("rtsp://192.168.1.50:554/stream2") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("sub_rtsp_input")
                            )

                            LabelWithInfo(
                                label = "Extra Tapo aliases (comma-separated)",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "Tapo Aliases",
                                        description = "Optional extra names that also match this camera in Tapo notifications."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.tapoAliasesText,
                                onValueChange = onTapoAliasesChange,
                                placeholder = { Text("Crib Cam, Baby Room") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            LabelWithInfo(
                                label = "Cry keywords (comma-separated)",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "Cry Keywords",
                                        description = "Phrases matched in Tapo notifications. Add localized phrases if your Tapo app is not in English."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.cryKeywordsText,
                                onValueChange = onCryKeywordsChange,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            LabelWithInfo(
                                label = "Ignored / negative phrases (comma-separated)",
                                onInfoClick = {
                                    activeTooltip = InfoTooltipContent(
                                        title = "Negative Keywords",
                                        description = "Phrases that suppress a match even if a cry word appears (e.g., \"not crying\", \"stopped crying\")."
                                    )
                                }
                            )
                            OutlinedTextField(
                                value = uiState.negativeKeywordsText,
                                onValueChange = onNegativeKeywordsChange,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            uiState.validationError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("camera_validation_error")
                )
            }

            Button(
                onClick = onSave,
                enabled = !uiState.isSaving,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_camera_button")
            ) {
                Text("Save Camera")
            }
        }
    }
}
