/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import android.content.res.Configuration
import android.view.TextureView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.babycam.core.alerts.AlertBadgeInfo
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.model.TriggerType
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.ui.components.VideoHudPill
import com.babycam.ui.theme.AlertRed
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen
import com.babycam.ui.viewmodels.LiveMonitorUiState
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveSplitScreen(
    uiState: LiveMonitorUiState,
    onSelectCameraFullscreen: (String) -> Unit,
    onSelectAudioCamera: (String) -> Unit,
    onToggleMute: () -> Unit,
    onCycleQuality: (String) -> Unit,
    onRetryTile: (String) -> Unit,
    onAttachSurface: (String, TextureView) -> Unit,
    onDetachSurface: (String) -> Unit,
    onDetachSurfaceHandle: ((String, TextureView) -> Unit)? = null,
    onVisibleCameraIdsChanged: (Set<String>?) -> Unit,
    onNavigateLog: () -> Unit,
    onNavigateSettings: () -> Unit,
    onEnterImmersiveGrid: () -> Unit = {},
    onOpenGridConfig: () -> Unit = {},
    showGridControls: Boolean = true,
    renderVideoSurface: Boolean = true
) {
    val cameras = uiState.splitOrderedCameras
    val configLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val gridState = rememberLazyGridState()

    // Detach off-screen streams cleanly when >6 cameras scroll
    LaunchedEffect(gridState, cameras.size) {
        if (cameras.size > 6) {
            snapshotFlow {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet()
            }
                .distinctUntilChanged()
                .collect { visibleIds ->
                    if (visibleIds.isNotEmpty()) {
                        onVisibleCameraIdsChanged(visibleIds)
                    }
                }
        } else {
            onVisibleCameraIdsChanged(null)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onVisibleCameraIdsChanged(null)
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "alert_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Split (${cameras.size} Cameras)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    if (showGridControls && cameras.isNotEmpty()) {
                        IconButton(
                            onClick = onOpenGridConfig,
                            modifier = Modifier.testTag("split_configure_grid_button")
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = "Configure grid")
                        }
                        IconButton(
                            onClick = onEnterImmersiveGrid,
                            modifier = Modifier.testTag("split_fullscreen_grid_button")
                        ) {
                            Icon(Icons.Rounded.Fullscreen, contentDescription = "Fullscreen grid")
                        }
                    }
                    IconButton(
                        onClick = onToggleMute,
                        modifier = Modifier.testTag("split_mute_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.wakeState.isMuted) {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            },
                            contentDescription = if (uiState.wakeState.isMuted) "Unmute" else "Mute"
                        )
                    }
                    IconButton(
                        onClick = onNavigateLog,
                        modifier = Modifier.testTag("log_button")
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = "Alert log")
                    }
                    IconButton(
                        onClick = onNavigateSettings,
                        modifier = Modifier.testTag("settings_button")
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isLandscape = configLandscape || maxWidth > maxHeight
            val columnCount = computeSplitColumns(cameras.size, isLandscape)
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(columnCount),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("split_camera_grid")
            ) {
            items(cameras, key = { it.id }) { cam ->
                val diag = uiState.diagnosticsByCamera[cam.id]
                val alertInfo = uiState.wakeState.alertBadges[cam.id]
                val hasAudio = cam.id == uiState.wakeState.activeAudioCameraId && !uiState.wakeState.isMuted
                val hasCryPriority = cam.id == uiState.cryPriorityCameraId
                val qualityOverride = uiState.wakeState.qualityOverrides[cam.id] ?: StreamQualityMode.AUTO
                val isRecording = cam.id in uiState.wakeState.recordingCameraIds

                SplitCameraTile(
                    camera = cam,
                    diagnostics = diag,
                    alertInfo = alertInfo,
                    pulseAlpha = pulseAlpha,
                    hasAudio = hasAudio,
                    hasCryPriority = hasCryPriority,
                    qualityMode = qualityOverride,
                    isRecording = isRecording,
                    renderVideoSurface = renderVideoSurface,
                    onJumpFullscreen = { onSelectCameraFullscreen(cam.id) },
                    onFocusAudio = { onSelectAudioCamera(cam.id) },
                    onCycleQuality = { onCycleQuality(cam.id) },
                    onRetry = { onRetryTile(cam.id) },
                    onAttachSurface = { tv -> onAttachSurface(cam.id, tv) },
                    onDetachSurface = { tv ->
                        if (onDetachSurfaceHandle != null && tv != null) {
                            onDetachSurfaceHandle(cam.id, tv)
                        } else {
                            onDetachSurface(cam.id)
                        }
                    }
                )
            }
        }
        }
    }
}

@Composable
private fun SplitCameraTile(
    camera: CameraConfig,
    diagnostics: PlayerDiagnostics?,
    alertInfo: AlertBadgeInfo?,
    pulseAlpha: Float,
    hasAudio: Boolean,
    hasCryPriority: Boolean,
    qualityMode: StreamQualityMode,
    isRecording: Boolean,
    renderVideoSurface: Boolean,
    onJumpFullscreen: () -> Unit,
    onFocusAudio: () -> Unit,
    onCycleQuality: () -> Unit,
    onRetry: () -> Unit,
    onAttachSurface: (TextureView) -> Unit,
    onDetachSurface: (TextureView?) -> Unit
) {
    val isAlerting = alertInfo != null
    OutlinedCard(
        onClick = onJumpFullscreen,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = if (isAlerting || hasAudio) 2.dp else 1.dp,
            color = when {
                isAlerting -> AlertRed
                hasAudio -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .testTag("split_tile_${camera.id}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (renderVideoSurface) {
                val heldViewRef = remember(camera.id) { arrayOfNulls<TextureView>(1) }
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv ->
                            heldViewRef[0] = tv
                            onAttachSurface(tv)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                DisposableEffect(camera.id) {
                    onDispose {
                        onDetachSurface(heldViewRef[0])
                        heldViewRef[0] = null
                    }
                }
            }

            // Top overlay: Name + SD/HD pill on top row, Alert Badge safely stacked below so narrow 2-col tiles never clip
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(6.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    VideoHudPill(
                        text = camera.displayName,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    val tierLabel = when (diagnostics?.activeTier ?: ResolvedStreamTier.SD_SUB) {
                        ResolvedStreamTier.HD_MAIN -> "HD"
                        ResolvedStreamTier.SD_SUB -> "SD"
                    }
                    val pillText = when {
                        isRecording -> "$tierLabel 🔒"
                        qualityMode == StreamQualityMode.FORCED_HD -> "HD*"
                        qualityMode == StreamQualityMode.FORCED_SD -> "SD*"
                        else -> tierLabel
                    }
                    VideoHudPill(text = pillText, onClick = onCycleQuality)
                }

                if (alertInfo != null) {
                    val badgeLabel = if (alertInfo.triggerType == TriggerType.TAPO_BABY_CRY) {
                        "● Baby Cry"
                    } else {
                        "● Motion"
                    }
                    VideoHudPill(
                        text = badgeLabel,
                        containerColor = AlertRed.copy(alpha = 0.92f),
                        modifier = Modifier
                            .alpha(pulseAlpha)
                            .testTag("alert_badge_${camera.id}")
                    )
                }
            }

            if (diagnostics?.state == PlayerPlaybackState.BUFFERING ||
                diagnostics?.state == PlayerPlaybackState.CONNECTING
            ) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(28.dp)
                )
            } else if (diagnostics?.state == PlayerPlaybackState.STALLED ||
                diagnostics?.state == PlayerPlaybackState.ERROR
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xD91A1408),
                    border = BorderStroke(1.dp, StatusAmber),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = StatusAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (diagnostics.state == PlayerPlaybackState.STALLED) "STALLED" else "Error",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusAmber,
                            fontWeight = FontWeight.Bold
                        )
                        FilledTonalButton(
                            onClick = onRetry,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = StatusAmber,
                                contentColor = Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Text("Retry", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Bottom overlay: Audio Focus + 30s Cry Dwell Indicator + Fullscreen button
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(6.dp)
            ) {
                Surface(
                    onClick = onFocusAudio,
                    shape = RoundedCornerShape(8.dp),
                    color = if (hasAudio) StatusGreen.copy(alpha = 0.92f) else Color(0xB80A0E0C),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .testTag("audio_focus_${camera.id}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = if (hasAudio) {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            },
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = when {
                                hasAudio && hasCryPriority -> "Audio · Cry 30s"
                                hasAudio -> "Audio"
                                else -> "Focus"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.width(6.dp))

                FilledTonalIconButton(
                    onClick = onJumpFullscreen,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Color(0xB80A0E0C),
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("tile_fullscreen_${camera.id}")
                ) {
                    Icon(
                        Icons.Rounded.Fullscreen,
                        contentDescription = "Full screen",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

internal fun computeSplitColumns(cameraCount: Int, isLandscape: Boolean): Int = when {
    cameraCount <= 1 -> 1
    cameraCount == 2 -> if (isLandscape) 2 else 1
    cameraCount in 3..4 -> 2
    cameraCount in 5..6 -> if (isLandscape) 3 else 2
    else -> if (isLandscape) 3 else 2
}
