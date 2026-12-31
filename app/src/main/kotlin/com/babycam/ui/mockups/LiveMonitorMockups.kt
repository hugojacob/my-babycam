/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.mockups

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ControlCamera
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.babycam.ui.theme.AlertRed
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.theme.StatusGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveFullScreenMockup(
    ptzExpanded: Boolean = false,
    isRecording: Boolean = false
) {
    val activeCam = sampleCameras.first()
    val enabledCams = sampleCameras.filter { it.enabled }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = activeCam.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activeCam.alertActive) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = AlertRed
                            ) {
                                Text(
                                    text = "● ${activeCam.alertLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = {}) {
                        Icon(Icons.Rounded.GridView, contentDescription = "Split view")
                    }
                    IconButton(onClick = {}) {
                        Icon(Icons.Rounded.History, contentDescription = "Alert log")
                    }
                    IconButton(onClick = {}) {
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
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // 16:9 Live Video Pane (Android manages screen timeout; no Keep Awake / Sleep Now)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            ) {
                NightVisionFeedCanvas(
                    timestampText = "IR · 2026-12-30 21:42:18",
                    modifier = Modifier.fillMaxSize()
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    HudPill(text = if (isRecording) "HD (Auto) 🔒" else "HD (Auto)")
                    if (isRecording) {
                        HudPill(text = "● REC 00:14", containerColor = AlertRed.copy(alpha = 0.9f))
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(10.dp)
                ) {
                    Surface(
                        onClick = {},
                        shape = RoundedCornerShape(10.dp),
                        color = StatusGreen.copy(alpha = 0.90f)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Mute audio",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text("Audio", style = MaterialTheme.typography.labelMedium, color = Color.White)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Surface(
                            onClick = {},
                            shape = RoundedCornerShape(10.dp),
                            color = if (ptzExpanded) MaterialTheme.colorScheme.primary else Color(0xB80A0E0C),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.ControlCamera,
                                    contentDescription = "Toggle PTZ",
                                    tint = if (ptzExpanded) MaterialTheme.colorScheme.onPrimary else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    "PTZ",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (ptzExpanded) MaterialTheme.colorScheme.onPrimary else Color.White
                                )
                            }
                        }
                        Surface(
                            onClick = {},
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xB80A0E0C),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                        ) {
                            Icon(
                                Icons.Rounded.CameraAlt,
                                contentDescription = "Snapshot",
                                tint = Color.White,
                                modifier = Modifier.padding(6.dp).size(18.dp)
                            )
                        }
                        Surface(
                            onClick = {},
                            shape = RoundedCornerShape(10.dp),
                            color = if (isRecording) AlertRed else Color(0xB80A0E0C),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                        ) {
                            Icon(
                                Icons.Rounded.FiberManualRecord,
                                contentDescription = "Record MP4",
                                tint = if (isRecording) Color.White else AlertRed,
                                modifier = Modifier.padding(6.dp).size(18.dp)
                            )
                        }
                    }
                }
            }

            // Below Video: Collapsible PTZ Button / Drawer + Tappable Camera Quick-Switch Cards
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                if (ptzExpanded) {
                    ElevatedCard(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "Pan / Tilt Camera",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FilledTonalButton(
                                    onClick = {},
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("Hide", style = MaterialTheme.typography.labelMedium)
                                    Icon(Icons.Rounded.ExpandLess, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            }

                            // Material 3 Pan / Tilt D-Pad (No presets, no patrol)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalIconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Tilt up")
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilledTonalIconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Pan left")
                                    }
                                    Surface(
                                        onClick = {},
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.size(52.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                "STOP",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                    FilledTonalIconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Pan right")
                                    }
                                }
                                FilledTonalIconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Tilt down")
                                }
                            }
                            Text(
                                "Idle · Auto-stops on release (2s safety guard)",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    OutlinedCard(
                        onClick = {},
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.ControlCamera,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "Pan / Tilt Camera Controls",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Icon(
                                Icons.Rounded.ExpandMore,
                                contentDescription = "Expand PTZ",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Tappable Camera Quick-Switch Cards (Mark 2 / Mark 3)
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "SWITCH CAMERA",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${enabledCams.size} active",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // 2-column grid of tappable cards
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    enabledCams.chunked(2).forEach { rowCams ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            rowCams.forEach { cam ->
                                val isSelected = cam.id == activeCam.id
                                OutlinedCard(
                                    onClick = {},
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                    ),
                                    colors = CardDefaults.outlinedCardColors(
                                        containerColor = if (isSelected) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        }
                                    ),
                                    modifier = Modifier.weight(1f)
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
                                            Text(
                                                text = cam.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (isSelected) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = MaterialTheme.colorScheme.primary
                                                ) {
                                                    Text(
                                                        "Live",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onPrimary,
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
                                            Text(
                                                text = if (cam.ptz) "${cam.mainRes} · PTZ" else cam.mainRes,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (isSelected) {
                                                Icon(
                                                    Icons.AutoMirrored.Rounded.VolumeUp,
                                                    contentDescription = "Audio active",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (rowCams.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveSplitScreenMockup() {
    val cams = sampleCameras.take(3)
    val audioCamId = "cam-1"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Split (${cams.size} Cameras)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    IconButton(onClick = {}) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Toggle mute")
                    }
                    IconButton(onClick = {}) {
                        Icon(Icons.Rounded.History, contentDescription = "Alert log")
                    }
                    IconButton(onClick = {}) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(1),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            items(cams, key = { it.id }) { cam ->
                val hasAudio = cam.id == audioCamId
                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (cam.alertActive || hasAudio) 2.dp else 1.dp,
                        color = when {
                            cam.alertActive -> AlertRed
                            hasAudio -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outline
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NightVisionFeedCanvas(
                            timestampText = "IR · 21:42:18",
                            modifier = Modifier.fillMaxSize()
                        )
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(8.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                HudPill(text = cam.name)
                                if (cam.alertActive) {
                                    HudPill(
                                        text = "● ${cam.alertLabel}",
                                        containerColor = AlertRed.copy(alpha = 0.92f)
                                    )
                                }
                            }
                            HudPill(text = "SD")
                        }
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(8.dp)
                        ) {
                            Surface(
                                onClick = {},
                                shape = RoundedCornerShape(8.dp),
                                color = if (hasAudio) StatusGreen.copy(alpha = 0.92f) else Color(0xB80A0E0C)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (hasAudio) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = if (hasAudio) "Audio" else "Focus",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White
                                    )
                                }
                            }
                            FilledTonalIconButton(
                                onClick = {},
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = Color(0xB80A0E0C),
                                    contentColor = Color.White
                                ),
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Rounded.Fullscreen, contentDescription = "Full screen", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "1a. Live Full-Screen (PTZ Collapsed)", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen1LiveFullCollapsedPreview() {
    BabyCamTheme(darkTheme = true) {
        LiveFullScreenMockup(ptzExpanded = false)
    }
}

@Preview(name = "1b. Live Full-Screen (PTZ Expanded)", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen1LiveFullExpandedPreview() {
    BabyCamTheme(darkTheme = true) {
        LiveFullScreenMockup(ptzExpanded = true, isRecording = true)
    }
}

@Preview(name = "2. Live Split-Screen (3 Cameras)", widthDp = 393, heightDp = 786, showBackground = true)
@Composable
fun Screen2LiveSplitPreview() {
    BabyCamTheme(darkTheme = true) {
        LiveSplitScreenMockup()
    }
}
