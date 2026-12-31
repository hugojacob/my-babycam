/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.mockups

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen

private data class ChecklistRow(
    val title: String,
    val subtitle: String,
    val ok: Boolean,
    val critical: Boolean
)

@Composable
fun SetupChecklistMockup() {
    val rows = listOf(
        ChecklistRow(
            title = "Allow screen to sleep while charging",
            subtitle = "Action needed: Developer Option \"Stay awake\" is ON",
            ok = false,
            critical = true
        ),
        ChecklistRow(
            title = "Read Tapo cry notifications",
            subtitle = "Enabled for Tapo app",
            ok = true,
            critical = true
        ),
        ChecklistRow(
            title = "Bring live video to the front",
            subtitle = "Allowed over other apps",
            ok = true,
            critical = true
        ),
        ChecklistRow(
            title = "Wake screen for alerts",
            subtitle = "Full-screen alert wake allowed",
            ok = true,
            critical = true
        ),
        ChecklistRow(
            title = "Unrestricted background running",
            subtitle = "Battery optimization bypassed",
            ok = true,
            critical = true
        ),
        ChecklistRow(
            title = "Do Not Disturb allows wake-ups",
            subtitle = "DND is on — may block full-screen wake",
            ok = false,
            critical = false
        )
    )

    Scaffold(
        topBar = { EditingGuardTopBar(title = "Setup Checklist") }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
        ) {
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
                        RowLabelWithInfo("Screen turn-off timer")
                        Text(
                            text = "Currently 2 minutes · Android Display Settings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = {},
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("Adjust", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            // Deduplicated Checklist Rows with ⓘ info icons
            rows.forEach { row ->
                val borderColor = when {
                    !row.ok && row.critical -> MaterialTheme.colorScheme.error
                    !row.ok -> StatusAmber
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                }
                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(if (!row.ok && row.critical) 1.5.dp else 1.dp, borderColor),
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = when {
                                    row.ok -> Icons.Rounded.CheckCircle
                                    row.critical -> Icons.Rounded.Error
                                    else -> Icons.Rounded.Warning
                                },
                                contentDescription = null,
                                tint = when {
                                    row.ok -> StatusGreen
                                    row.critical -> MaterialTheme.colorScheme.error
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
                                        text = row.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    SettingInfoIcon()
                                }
                                Text(
                                    text = row.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2
                                )
                            }
                        }
                        if (!row.ok && row.critical) {
                            Button(
                                onClick = {},
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text("Fix", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            OutlinedButton(
                                onClick = {},
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    if (row.ok) "Ready" else "Fix",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }

            // Dismissible Pixel 3 24/7 Wired Charger Tip
            ElevatedCard(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(12.dp)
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
                        SettingInfoIcon()
                    }
                    Text(
                        text = "Use a cool wired USB-C charger (avoid wireless stands) and set an 80% charge limit in LineageOS Battery Settings if available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun CameraListMockup() {
    Scaffold(
        topBar = { EditingGuardTopBar(title = "Cameras (${sampleCameras.size})") }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Enable or disable per room",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {},
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Add Camera", style = MaterialTheme.typography.labelMedium)
                }
            }

            sampleCameras.forEach { cam ->
                ElevatedCard(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    cam.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "${cam.host}:${cam.port} · ${cam.mainRes}/${cam.subRes}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = cam.enabled, onCheckedChange = {})
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (cam.motionOk) StatusGreen.copy(alpha = 0.5f) else StatusAmber.copy(alpha = 0.5f)
                                )
                            ) {
                                Text(
                                    text = cam.motionHealth,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (cam.motionOk) StatusGreen else StatusAmber,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = if (cam.ptz) "Pan / Tilt" else "View only",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        HorizontalDivider()

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = {},
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text("Schedules (${cam.activeSchedules})", style = MaterialTheme.typography.labelMedium)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {},
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text("Edit", style = MaterialTheme.typography.labelMedium)
                                }
                                FilledTonalButton(
                                    onClick = {},
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text("View", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddEditCameraMockup() {
    Scaffold(
        topBar = { EditingGuardTopBar(title = "Edit Camera") }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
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
                        RowLabelWithInfo("Find cameras on Wi-Fi")
                        FilledTonalButton(
                            onClick = {},
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.WifiFind, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(" Scan", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    OutlinedCard(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(10.dp)
                        ) {
                            Column {
                                Text("TP-Link Tapo C200 (New)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("192.168.1.64:2020", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedButton(onClick = {}, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                                Text("Use", style = MaterialTheme.typography.labelMedium)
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
                    RowLabelWithInfo("Room name")
                    OutlinedTextField(
                        value = "Nursery Crib",
                        onValueChange = {},
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1.3f)) {
                            RowLabelWithInfo("Camera IP")
                            OutlinedTextField(value = "192.168.1.50", onValueChange = {}, singleLine = true, modifier = Modifier.fillMaxWidth())
                        }
                        Column(modifier = Modifier.weight(0.7f)) {
                            RowLabelWithInfo("Port")
                            OutlinedTextField(value = "2020", onValueChange = {}, singleLine = true, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("2020 Tapo", "80", "8000", "8080").forEach { port ->
                            AssistChip(onClick = {}, label = { Text(port, style = MaterialTheme.typography.labelSmall) })
                        }
                    }
                    RowLabelWithInfo("Camera Account username & password")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(value = "cam_local", onValueChange = {}, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = "••••••••", onValueChange = {}, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {}, modifier = Modifier.weight(1f)) {
                            Text("Test connection & detect video")
                        }
                        SettingInfoIcon()
                    }
                }
            }

            // Tapo Name Card
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(14.dp)) {
                    RowLabelWithInfo("Camera name in Tapo app")
                    OutlinedTextField(value = "Nursery", onValueChange = {}, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }

            // Collapsible Advanced Card
            OutlinedCard(onClick = {}, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(14.dp)
                ) {
                    Text("Advanced (custom links & cry phrases)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Icon(Icons.Rounded.ExpandMore, contentDescription = null)
                }
            }

            Button(onClick = {}, modifier = Modifier.fillMaxWidth()) {
                Text("Save Camera")
            }
        }
    }
}

@Preview(name = "3. Setup Checklist", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen3SetupChecklistPreview() {
    BabyCamTheme(darkTheme = true) {
        SetupChecklistMockup()
    }
}

@Preview(name = "4. Cameras List", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen4CamerasListPreview() {
    BabyCamTheme(darkTheme = true) {
        CameraListMockup()
    }
}

@Preview(name = "5. Add / Edit Camera", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen5AddEditCameraPreview() {
    BabyCamTheme(darkTheme = true) {
        AddEditCameraMockup()
    }
}
