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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.babycam.ui.theme.NightVisionBg
import com.babycam.ui.theme.NightVisionLine
import com.babycam.ui.theme.NightVisionMid
import com.babycam.ui.theme.StatusAmber

internal data class MockCamera(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val host: String,
    val port: Int,
    val mainRes: String,
    val subRes: String,
    val ptz: Boolean,
    val motionHealth: String,
    val motionOk: Boolean,
    val tapoName: String,
    val activeSchedules: Int,
    val alertActive: Boolean = false,
    val alertLabel: String? = null
)

internal val sampleCameras = listOf(
    MockCamera(
        id = "cam-1",
        name = "Nursery Crib",
        enabled = true,
        host = "192.168.1.50",
        port = 2020,
        mainRes = "1080p HD",
        subRes = "360p SD",
        ptz = true,
        motionHealth = "Motion alerts: Active (9s ago)",
        motionOk = true,
        tapoName = "Nursery",
        activeSchedules = 3,
        alertActive = true,
        alertLabel = "Baby Cry"
    ),
    MockCamera(
        id = "cam-2",
        name = "Toddler Bed",
        enabled = true,
        host = "192.168.1.51",
        port = 2020,
        mainRes = "1080p HD",
        subRes = "360p SD",
        ptz = true,
        motionHealth = "Motion alerts: Active (14s ago)",
        motionOk = true,
        tapoName = "Toddler Room",
        activeSchedules = 1
    ),
    MockCamera(
        id = "cam-3",
        name = "Playroom Corner",
        enabled = true,
        host = "192.168.1.52",
        port = 2020,
        mainRes = "1080p HD",
        subRes = "360p SD",
        ptz = false,
        motionHealth = "Motion alerts: Reconnecting",
        motionOk = false,
        tapoName = "Playroom",
        activeSchedules = 1
    ),
    MockCamera(
        id = "cam-4",
        name = "Hallway Door",
        enabled = false,
        host = "192.168.1.53",
        port = 8000,
        mainRes = "1080p HD",
        subRes = "480p SD",
        ptz = false,
        motionHealth = "Cry alerts only (no motion)",
        motionOk = false,
        tapoName = "Hallway",
        activeSchedules = 0
    )
)

@Composable
internal fun SettingInfoIcon(
    contentDescription: String = "More information",
    onClick: () -> Unit = {}
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
        modifier = Modifier.size(20.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditingGuardTopBar(
    title: String,
    onBack: () -> Unit = {}
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back"
                )
            }
        },
        actions = {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = StatusAmber.copy(alpha = 0.20f),
                border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.6f)),
                modifier = Modifier.padding(end = 12.dp)
            ) {
                Text(
                    text = "Editing",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = StatusAmber,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    )
}

@Composable
internal fun HudPill(
    text: String,
    containerColor: Color = Color(0xB80A0E0C),
    contentColor: Color = Color(0xFFF3F7F4),
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun NightVisionFeedCanvas(
    timestampText: String = "IR · 21:42:18",
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.background(NightVisionBg)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(NightVisionMid, NightVisionBg, Color(0xFF070A08)),
                    center = Offset(w * 0.5f, h * 0.45f),
                    radius = w * 0.75f
                )
            )
            // Subtle room perspective lines
            drawLine(
                color = NightVisionLine.copy(alpha = 0.14f),
                start = Offset(w * 0.12f, h * 0.10f),
                end = Offset(w * 0.12f, h * 0.76f),
                strokeWidth = 2f
            )
            drawLine(
                color = NightVisionLine.copy(alpha = 0.14f),
                start = Offset(w * 0.12f, h * 0.76f),
                end = Offset(w * 0.92f, h * 0.76f),
                strokeWidth = 2f
            )
            // Crib outline & slats
            val cribW = w * 0.56f
            val cribH = h * 0.38f
            val left = (w - cribW) / 2f
            val top = h * 0.38f
            drawRect(
                color = NightVisionLine.copy(alpha = 0.08f),
                topLeft = Offset(left, top),
                size = Size(cribW, cribH)
            )
            drawRect(
                color = NightVisionLine.copy(alpha = 0.34f),
                topLeft = Offset(left, top),
                size = Size(cribW, cribH),
                style = Stroke(width = 2.5f)
            )
            for (i in 1..8) {
                val x = left + (cribW / 9f) * i
                drawLine(
                    color = NightVisionLine.copy(alpha = 0.28f),
                    start = Offset(x, top),
                    end = Offset(x, top + cribH),
                    strokeWidth = 2f
                )
            }
            // Sleeping baby silhouette
            drawOval(
                color = NightVisionLine.copy(alpha = 0.26f),
                topLeft = Offset(left + cribW * 0.30f, top + cribH * 0.30f),
                size = Size(cribW * 0.44f, cribH * 0.42f)
            )
            drawCircle(
                color = NightVisionLine.copy(alpha = 0.30f),
                radius = cribH * 0.18f,
                center = Offset(left + cribW * 0.28f, top + cribH * 0.49f)
            )
        }
        Text(
            text = timestampText,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = NightVisionLine.copy(alpha = 0.78f),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 10.dp, bottom = 46.dp)
        )
    }
}

@Composable
internal fun RowLabelWithInfo(
    label: String,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        SettingInfoIcon(contentDescription = "$label info")
    }
}
