/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.mockups

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.babycam.ui.theme.AlertRed
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen

private enum class CoverageMode { CRY, MOTION, BOTH }

private data class CoverageSegment(
    val startMin: Int,
    val endMin: Int,
    val mode: CoverageMode
)

private data class MockSchedule(
    val name: String,
    val timeText: String,
    val days: Set<String>,
    val triggers: List<String>,
    val enabled: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchedulesVisualMockup() {
    val weekDays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    // Projected Nursery Crib coverage:
    // Weeknight Sleep: Sun-Thu 20:30->07:00 (CRY)
    // Weekend Night: Fri-Sat 21:30->08:00 (CRY)
    // Afternoon Nap: Mon-Fri 13:00->15:00 (BOTH)
    val coverageByDay = listOf(
        listOf(CoverageSegment(0, 420, CoverageMode.CRY), CoverageSegment(780, 900, CoverageMode.BOTH), CoverageSegment(1230, 1440, CoverageMode.CRY)), // Mon
        listOf(CoverageSegment(0, 420, CoverageMode.CRY), CoverageSegment(780, 900, CoverageMode.BOTH), CoverageSegment(1230, 1440, CoverageMode.CRY)), // Tue (Now=21:42)
        listOf(CoverageSegment(0, 420, CoverageMode.CRY), CoverageSegment(780, 900, CoverageMode.BOTH), CoverageSegment(1230, 1440, CoverageMode.CRY)), // Wed
        listOf(CoverageSegment(0, 420, CoverageMode.CRY), CoverageSegment(780, 900, CoverageMode.BOTH), CoverageSegment(1230, 1440, CoverageMode.CRY)), // Thu
        listOf(CoverageSegment(0, 420, CoverageMode.CRY), CoverageSegment(780, 900, CoverageMode.BOTH), CoverageSegment(1290, 1440, CoverageMode.CRY)), // Fri
        listOf(CoverageSegment(0, 480, CoverageMode.CRY), CoverageSegment(1290, 1440, CoverageMode.CRY)), // Sat
        listOf(CoverageSegment(0, 480, CoverageMode.CRY), CoverageSegment(1230, 1440, CoverageMode.CRY))  // Sun
    )

    val schedules = listOf(
        MockSchedule("Weeknight Sleep", "20:30 → 07:00 (next morning)", setOf("Sun", "Mon", "Tue", "Wed", "Thu"), listOf("Baby cry (Tapo)"), true),
        MockSchedule("Weekend Night", "21:30 → 08:00 (next morning)", setOf("Fri", "Sat"), listOf("Baby cry (Tapo)"), true),
        MockSchedule("Afternoon Nap", "13:00 → 15:00", setOf("Mon", "Tue", "Wed", "Thu", "Fri"), listOf("Baby cry (Tapo)", "Camera motion"), true)
    )

    val cryColor = MaterialTheme.colorScheme.primary
    val motionColor = StatusAmber
    val bothColor = StatusGreen
    val trackBg = MaterialTheme.colorScheme.surface
    val guideColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)

    Scaffold(
        topBar = { EditingGuardTopBar(title = "Schedules") }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            PrimaryScrollableTabRow(
                selectedTabIndex = 0,
                edgePadding = 12.dp,
                containerColor = MaterialTheme.colorScheme.surfaceContainer
            ) {
                sampleCameras.take(3).forEachIndexed { idx, cam ->
                    Tab(
                        selected = idx == 0,
                        onClick = {},
                        text = { Text(cam.name, maxLines = 1) }
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                // Compact 7-Day × 24h Weekly Coverage Strip (~170dp)
                ElevatedCard(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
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
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(cryColor, CircleShape)
                                )
                                Text(
                                    text = "Armed now: Baby Cry · until 07:00",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            SettingInfoIcon("Weekly coverage strip info")
                        }

                        // 5 clean hour markers
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 36.dp)
                        ) {
                            listOf("00", "06", "12", "18", "24").forEach { hr ->
                                Text(
                                    text = hr,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // 7 Day Rows
                        val nowFraction = (21 * 60 + 42) / 1440f // Tue 21:42
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            weekDays.forEachIndexed { dayIdx, dayName ->
                                val isToday = dayIdx == 1
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = dayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isToday) cryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(28.dp)
                                    )
                                    Canvas(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(14.dp)
                                    ) {
                                        val w = size.width
                                        val h = size.height
                                        drawRoundRect(
                                            color = trackBg,
                                            cornerRadius = CornerRadius(4.dp.toPx())
                                        )
                                        // 6h vertical guides
                                        listOf(0.25f, 0.50f, 0.75f).forEach { f ->
                                            drawLine(
                                                color = guideColor,
                                                start = Offset(w * f, 0f),
                                                end = Offset(w * f, h),
                                                strokeWidth = 1f
                                            )
                                        }
                                        // Coverage bars
                                        coverageByDay[dayIdx].forEach { seg ->
                                            val x0 = (seg.startMin / 1440f) * w
                                            val x1 = (seg.endMin / 1440f) * w
                                            val c = when (seg.mode) {
                                                CoverageMode.CRY -> cryColor
                                                CoverageMode.MOTION -> motionColor
                                                CoverageMode.BOTH -> bothColor
                                            }
                                            drawRoundRect(
                                                color = c,
                                                topLeft = Offset(x0, 1f),
                                                size = Size((x1 - x0).coerceAtLeast(2f), h - 2f),
                                                cornerRadius = CornerRadius(3.dp.toPx())
                                            )
                                        }
                                        // Now marker
                                        val nowX = nowFraction * w
                                        drawLine(
                                            color = if (isToday) AlertRed else AlertRed.copy(alpha = 0.30f),
                                            start = Offset(nowX, 0f),
                                            end = Offset(nowX, h),
                                            strokeWidth = if (isToday) 2.5f else 1f
                                        )
                                    }
                                }
                            }
                        }

                        HorizontalDivider()

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                LegendDot("Cry", cryColor)
                                LegendDot("Motion", motionColor)
                                LegendDot("Both", bothColor)
                            }
                            Text(
                                text = "| Now (Tue 21:42)",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Schedule List Header
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Room Schedules (${schedules.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {},
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("New", style = MaterialTheme.typography.labelMedium)
                    }
                }

                // Schedule Cards
                schedules.forEach { sched ->
                    OutlinedCard(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.outlinedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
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
                                Column(modifier = Modifier.weight(1f)) {
                                    RowLabelWithInfo(sched.name)
                                    Text(
                                        sched.timeText,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = sched.enabled, onCheckedChange = {})
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                weekDays.forEach { day ->
                                    val active = day in sched.days
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                        border = if (active) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                                    ) {
                                        Text(
                                            text = day.take(2),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    sched.triggers.forEach { trig ->
                                        AssistChip(onClick = {}, label = { Text(trig, style = MaterialTheme.typography.labelSmall) })
                                    }
                                }
                                TextButton(onClick = {}) {
                                    Text("Edit")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(color, RoundedCornerShape(2.dp))
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertLogPickerMockup() {
    Scaffold(
        topBar = { EditingGuardTopBar(title = "Recent Alert Log") }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = true, onClick = {}, label = { Text("All") })
                    FilterChip(selected = false, onClick = {}, label = { Text("Woke") })
                    FilterChip(selected = false, onClick = {}, label = { Text("Unmatched") })
                }
                TextButton(onClick = {}) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            }

            // Expanded 1-Tap Tapo Text Picker Card
            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(12.dp)
                ) {
                    Text(
                        "Pick Text from Tapo Notification",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Tap any field to teach BabyCam your camera name or cry phrase (Tapo notification stays untouched):",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected = false, onClick = {}, label = { Text("Title: Crib Cam 2") })
                        FilterChip(selected = true, onClick = {}, label = { Text("Message: Llanto de bebé detectado") })
                        FilterChip(selected = false, onClick = {}, label = { Text("App: Tapo") })
                    }
                    Text(
                        "✓ Matches 1 recent notification cleanly.",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusGreen
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(onClick = {}, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                            Text("Use as Room Name", style = MaterialTheme.typography.labelSmall)
                        }
                        Button(onClick = {}, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                            Text("Add Cry Phrase", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Recent Alert Cards
            val entries = listOf(
                Triple("Nursery Crib", "21:41:12", "Woke screen · Baby Cry (Tapo)"),
                Triple("Toddler Bed", "21:35:04", "Split view · Camera Motion"),
                Triple("Nursery Crib", "19:12:40", "Outside schedule · Camera Motion"),
                Triple("Nursery Crib", "14:15:22", "Paused (editing) · Baby Cry (Tapo)")
            )
            entries.forEach { (room, time, detail) ->
                ElevatedCard(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(room, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(time, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
fun GlobalSettingsBackupMockup() {
    Scaffold(
        topBar = { EditingGuardTopBar(title = "Settings") }
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
        ) {
            // Shortcuts Row
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(onClick = {}, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                    Text("Checklist", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(onClick = {}, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                    Text("Cameras", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(onClick = {}, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                    Text("Schedules", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            // Main Monitoring Card (Plain-English + ⓘ on every row)
            ElevatedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
                    Text("Monitoring", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Monitor for alerts")
                        Switch(checked = true, onCheckedChange = {})
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Screen turn-off timer")
                        OutlinedButton(onClick = {}, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                            Text("2 min →", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Default Split View audio")
                        OutlinedButton(onClick = {}, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                            Text("Nursery Crib", style = MaterialTheme.typography.labelMedium)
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
                        RowLabelWithInfo("Backup & Restore")
                        Text("Local file", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = false, onCheckedChange = {})
                            Text("Include camera passwords", style = MaterialTheme.typography.bodySmall)
                        }
                        SettingInfoIcon()
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {}, modifier = Modifier.weight(1f)) { Text("Export Backup") }
                        OutlinedButton(onClick = {}, modifier = Modifier.weight(1f)) { Text("Import Backup") }
                    }
                }
            }

            // Collapsible Advanced Section (Expanded in preview to inspect every option + ⓘ)
            OutlinedCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Advanced", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Icon(Icons.Rounded.ExpandLess, contentDescription = null)
                    }
                    HorizontalDivider()
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Repeat-alert cooldown")
                        Text("10s", style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace)
                    }
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Tapo app ID")
                        Text("com.tplink.iot", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Keep phone awake in background", modifier = Modifier.weight(1f))
                        Switch(checked = false, onCheckedChange = {})
                    }
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RowLabelWithInfo("Log grouped Tapo notifications", modifier = Modifier.weight(1f))
                        Switch(checked = false, onCheckedChange = {})
                    }
                }
            }
        }
    }
}

@Preview(name = "6. Schedules + Weekly Coverage Strip", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen6SchedulesVisualPreview() {
    BabyCamTheme(darkTheme = true) {
        SchedulesVisualMockup()
    }
}

@Preview(name = "7. Alert Log + 1-Tap Text Picker", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen7AlertLogPickerPreview() {
    BabyCamTheme(darkTheme = true) {
        AlertLogPickerMockup()
    }
}

@Preview(name = "8. Global Settings & Backup", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen8SettingsBackupPreview() {
    BabyCamTheme(darkTheme = true) {
        GlobalSettingsBackupMockup()
    }
}
