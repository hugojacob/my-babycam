/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import android.content.res.Configuration
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SouthEast
import androidx.compose.material.icons.rounded.SouthWest
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.babycam.coordinator.PtzControlState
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
import kotlin.math.hypot
import kotlin.math.sqrt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveFullScreen(
    uiState: LiveMonitorUiState,
    camera: CameraConfig,
    onToggleSplitView: () -> Unit,
    onSelectCameraFullscreen: (String) -> Unit,
    onToggleMute: () -> Unit,
    onCycleQuality: (String) -> Unit,
    onRetryTile: (String) -> Unit,
    onAttachSurface: (String, TextureView) -> Unit,
    onDetachSurface: (String) -> Unit,
    onDetachSurfaceHandle: ((String, TextureView) -> Unit)? = null,
    onCaptureSnapshot: (CameraConfig, TextureView?) -> Unit,
    onToggleRecording: (CameraConfig) -> Unit,
    onJoystickMove: (String, Float, Float) -> Unit,
    onPtzStop: (String) -> Unit,
    onNavigateLog: () -> Unit,
    onNavigateSettings: () -> Unit,
    onDismissMessage: () -> Unit,
    onEnterImmersiveGrid: () -> Unit = {},
    showGridControls: Boolean = true,
    renderVideoSurface: Boolean = true
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onDismissMessage()
        }
    }

    // PTZ drawer is collapsed by default per Mark 2/Mark 3 spec
    var ptzExpanded by rememberSaveable(camera.id) { mutableStateOf(false) }
    var landscapeDrawerTab by rememberSaveable { mutableStateOf(0) } // 0 = Cameras, 1 = PTZ
    var landscapeDrawerOpen by rememberSaveable { mutableStateOf(true) }
    var activeTextureView by remember(camera.id) { mutableStateOf<TextureView?>(null) }

    val diagnostics = uiState.diagnosticsByCamera[camera.id]
    val ptzState = uiState.ptzStatusByCamera[camera.id]
    val isRecording = camera.id in uiState.wakeState.recordingCameraIds
    val recordingElapsedSec = uiState.recordingElapsedSecByCamera[camera.id] ?: 0L
    val qualityMode = uiState.wakeState.qualityOverrides[camera.id] ?: StreamQualityMode.AUTO
    val isMuted = uiState.wakeState.isMuted || uiState.wakeState.activeAudioCameraId != camera.id
    val alertInfo = uiState.wakeState.alertBadges[camera.id]
    val configLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        onPtzStop(camera.id)
    }

    DisposableEffect(camera.id, ptzExpanded) {
        onDispose {
            onPtzStop(camera.id)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = camera.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (alertInfo != null) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = AlertRed
                            ) {
                                val label = if (alertInfo.triggerType == TriggerType.TAPO_BABY_CRY) {
                                    "● Baby Cry"
                                } else {
                                    "● Motion"
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (showGridControls && uiState.enabledCameras.isNotEmpty()) {
                        IconButton(
                            onClick = onEnterImmersiveGrid,
                            modifier = Modifier.testTag("full_fullscreen_grid_button")
                        ) {
                            Icon(Icons.Rounded.Fullscreen, contentDescription = "Fullscreen grid")
                        }
                    }
                    if (uiState.enabledCameras.size > 1) {
                        IconButton(
                            onClick = onToggleSplitView,
                            modifier = Modifier.testTag("split_view_button")
                        ) {
                            Icon(Icons.Rounded.GridView, contentDescription = "Split view")
                        }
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
            if (isLandscape) {
                val effectiveDrawerTab = if (camera.ptzSupported) landscapeDrawerTab else 0
                Row(
                    modifier = Modifier.fillMaxSize()
                ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(Color.Black)
                ) {
                    key(camera.id) {
                        FullScreenVideoPane(
                            camera = camera,
                            diagnostics = diagnostics,
                            qualityMode = qualityMode,
                            isRecording = isRecording,
                            recordingElapsedSec = recordingElapsedSec,
                            isMuted = isMuted,
                            ptzExpanded = landscapeDrawerOpen && effectiveDrawerTab == 1,
                            renderVideoSurface = renderVideoSurface,
                            onTextureViewReady = { tv ->
                                val prev = activeTextureView
                                activeTextureView = tv
                                if (tv != null) {
                                    onAttachSurface(camera.id, tv)
                                } else if (onDetachSurfaceHandle != null && prev != null) {
                                    onDetachSurfaceHandle(camera.id, prev)
                                } else {
                                    onDetachSurface(camera.id)
                                }
                            },
                            onCycleQuality = { onCycleQuality(camera.id) },
                            onRetry = { onRetryTile(camera.id) },
                            onToggleMute = onToggleMute,
                            onTogglePtz = {
                                if (landscapeDrawerOpen && effectiveDrawerTab == 1) {
                                    landscapeDrawerOpen = false
                                } else {
                                    landscapeDrawerOpen = true
                                    landscapeDrawerTab = 1
                                }
                            },
                            onSnapshot = { onCaptureSnapshot(camera, activeTextureView) },
                            onToggleRecording = { onToggleRecording(camera) }
                        )
                    }
                }

                AnimatedVisibility(visible = landscapeDrawerOpen) {
                    Column(
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                    ) {
                        PrimaryTabRow(selectedTabIndex = effectiveDrawerTab) {
                            Tab(
                                selected = effectiveDrawerTab == 0,
                                onClick = { landscapeDrawerTab = 0 },
                                text = { Text("Cameras (${uiState.enabledCameras.size})") }
                            )
                            if (camera.ptzSupported) {
                                Tab(
                                    selected = effectiveDrawerTab == 1,
                                    onClick = { landscapeDrawerTab = 1 },
                                    text = { Text("PTZ") }
                                )
                            }
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        ) {
                            if (effectiveDrawerTab == 1 && camera.ptzSupported) {
                                PtzControlCard(
                                    cameraId = camera.id,
                                    ptzState = ptzState,
                                    onJoystickMove = { pan, tilt -> onJoystickMove(camera.id, pan, tilt) },
                                    onStop = { onPtzStop(camera.id) },
                                    onCollapse = { landscapeDrawerOpen = false }
                                )
                            } else {
                                CameraQuickSwitchCards(
                                    cameras = uiState.enabledCameras,
                                    selectedCameraId = camera.id,
                                    activeAudioCameraId = uiState.wakeState.activeAudioCameraId,
                                    isMuted = uiState.wakeState.isMuted,
                                    alertCameraIds = uiState.wakeState.alertBadges.keys,
                                    columns = 1,
                                    onSelectCamera = onSelectCameraFullscreen
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .background(Color.Black)
                ) {
                    key(camera.id) {
                        FullScreenVideoPane(
                            camera = camera,
                            diagnostics = diagnostics,
                            qualityMode = qualityMode,
                            isRecording = isRecording,
                            recordingElapsedSec = recordingElapsedSec,
                            isMuted = isMuted,
                            ptzExpanded = ptzExpanded,
                            renderVideoSurface = renderVideoSurface,
                            onTextureViewReady = { tv ->
                                val prev = activeTextureView
                                activeTextureView = tv
                                if (tv != null) {
                                    onAttachSurface(camera.id, tv)
                                } else if (onDetachSurfaceHandle != null && prev != null) {
                                    onDetachSurfaceHandle(camera.id, prev)
                                } else {
                                    onDetachSurface(camera.id)
                                }
                            },
                            onCycleQuality = { onCycleQuality(camera.id) },
                            onRetry = { onRetryTile(camera.id) },
                            onToggleMute = onToggleMute,
                            onTogglePtz = { ptzExpanded = !ptzExpanded },
                            onSnapshot = { onCaptureSnapshot(camera, activeTextureView) },
                            onToggleRecording = { onToggleRecording(camera) }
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
                    if (camera.ptzSupported) {
                        if (ptzExpanded) {
                            PtzControlCard(
                                cameraId = camera.id,
                                ptzState = ptzState,
                                onJoystickMove = { pan, tilt -> onJoystickMove(camera.id, pan, tilt) },
                                onStop = { onPtzStop(camera.id) },
                                onCollapse = { ptzExpanded = false }
                            )
                        } else {
                            OutlinedCard(
                                onClick = { ptzExpanded = true },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ptz_expand_card")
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
                    }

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
                            text = "${uiState.enabledCameras.size} active",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    CameraQuickSwitchCards(
                        cameras = uiState.enabledCameras,
                        selectedCameraId = camera.id,
                        activeAudioCameraId = uiState.wakeState.activeAudioCameraId,
                        isMuted = uiState.wakeState.isMuted,
                        alertCameraIds = uiState.wakeState.alertBadges.keys,
                        columns = 2,
                        onSelectCamera = onSelectCameraFullscreen
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun FullScreenVideoPane(
    camera: CameraConfig,
    diagnostics: PlayerDiagnostics?,
    qualityMode: StreamQualityMode,
    isRecording: Boolean,
    recordingElapsedSec: Long,
    isMuted: Boolean,
    ptzExpanded: Boolean,
    renderVideoSurface: Boolean,
    onTextureViewReady: (TextureView?) -> Unit,
    onCycleQuality: () -> Unit,
    onRetry: () -> Unit,
    onToggleMute: () -> Unit,
    onTogglePtz: () -> Unit,
    onSnapshot: () -> Unit,
    onToggleRecording: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        if (renderVideoSurface) {
            var heldView by remember(camera.id) { mutableStateOf<TextureView?>(null) }
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        heldView = tv
                        onTextureViewReady(tv)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            DisposableEffect(camera.id) {
                onDispose {
                    if (heldView != null) {
                        onTextureViewReady(null)
                        heldView = null
                    }
                }
            }
        }

        // Top-left HUD pills: Quality + Recording + Software decoder notice
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
        ) {
            val tierLabel = when (diagnostics?.activeTier ?: ResolvedStreamTier.HD_MAIN) {
                ResolvedStreamTier.HD_MAIN -> "HD"
                ResolvedStreamTier.SD_SUB -> "SD"
            }
            val modeLabel = when (qualityMode) {
                StreamQualityMode.AUTO -> "$tierLabel (Auto)"
                StreamQualityMode.FORCED_HD -> "HD (Forced)"
                StreamQualityMode.FORCED_SD -> "SD (Forced)"
            }
            VideoHudPill(
                text = if (isRecording) "$modeLabel · Tier locked" else modeLabel,
                onClick = onCycleQuality,
                modifier = Modifier.testTag("quality_pill")
            )
            if (isRecording) {
                val recText = if (diagnostics?.isWaitingForKeyframe == true) {
                    "● Waiting for keyframe..."
                } else {
                    val mins = recordingElapsedSec / 60L
                    val secs = recordingElapsedSec % 60L
                    "● REC %02d:%02d".format(mins, secs)
                }
                VideoHudPill(
                    text = recText,
                    containerColor = AlertRed.copy(alpha = 0.90f),
                    modifier = Modifier.testTag("recording_pill")
                )
            }
            if (diagnostics?.usingSoftwareFallback == true) {
                VideoHudPill(text = "SW Decode")
            }
        }

        if (isRecording) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0xB80A0E0C),
                border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.7f)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = StatusAmber,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        "Tier locked while recording",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }
        }

        // Buffering / Stalled / Error Overlay
        when (diagnostics?.state) {
            PlayerPlaybackState.CONNECTING,
            PlayerPlaybackState.BUFFERING,
            PlayerPlaybackState.RECOVERING -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize()
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }

            PlayerPlaybackState.STALLED,
            PlayerPlaybackState.ERROR -> {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xD91A1408),
                    border = BorderStroke(1.dp, StatusAmber),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp)
                        .testTag("stalled_overlay")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = StatusAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (diagnostics.state == PlayerPlaybackState.STALLED) {
                                    "STALLED (> 5s)"
                                } else {
                                    "Stream Unavailable"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = StatusAmber
                            )
                        }
                        diagnostics.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StatusAmber,
                                contentColor = Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Retry", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            else -> Unit
        }

        // Bottom HUD controls
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(10.dp)
        ) {
            Surface(
                onClick = onToggleMute,
                shape = RoundedCornerShape(10.dp),
                color = if (isMuted) Color(0xCC24292E) else StatusGreen.copy(alpha = 0.90f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                modifier = Modifier.testTag("mute_toggle_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (isMuted) "Unmute audio" else "Mute audio",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (isMuted) "Muted" else "Audio",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (camera.ptzSupported) {
                    Surface(
                        onClick = onTogglePtz,
                        shape = RoundedCornerShape(10.dp),
                        color = if (ptzExpanded) MaterialTheme.colorScheme.primary else Color(0xB80A0E0C),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                        modifier = Modifier.testTag("ptz_hud_toggle")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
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
                }
                Surface(
                    onClick = onSnapshot,
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xB80A0E0C),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier.testTag("snapshot_button")
                ) {
                    Icon(
                        Icons.Rounded.CameraAlt,
                        contentDescription = "Snapshot",
                        tint = Color.White,
                        modifier = Modifier.padding(7.dp).size(18.dp)
                    )
                }
                Surface(
                    onClick = onToggleRecording,
                    shape = RoundedCornerShape(10.dp),
                    color = if (isRecording) AlertRed else Color(0xB80A0E0C),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier.testTag("record_button")
                ) {
                    Icon(
                        Icons.Rounded.FiberManualRecord,
                        contentDescription = if (isRecording) "Stop recording" else "Record MP4",
                        tint = if (isRecording) Color.White else AlertRed,
                        modifier = Modifier.padding(7.dp).size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun PtzControlCard(
    cameraId: String,
    ptzState: PtzControlState?,
    onJoystickMove: (Float, Float) -> Unit,
    onStop: () -> Unit,
    onCollapse: () -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ptz_panel")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    onClick = onCollapse,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .height(30.dp)
                        .testTag("ptz_hide_button")
                ) {
                    Text("Hide", style = MaterialTheme.typography.labelMedium)
                    Icon(Icons.Rounded.ExpandLess, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }

            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Smooth drag joystick with single-pointerId tracking & 0.15f deadzone
                PtzDragJoystick(
                    cameraId = cameraId,
                    onMove = onJoystickMove,
                    onRelease = onStop
                )

                // 8-way Pan / Tilt D-Pad (ZERO presets / home / patrol E2)
                val diag = 1f / sqrt(2f)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PtzHoldButton("Up-Left", Icons.Rounded.NorthWest, { onJoystickMove(-diag, diag) }, onStop)
                        PtzHoldButton("Tilt up", Icons.Rounded.KeyboardArrowUp, { onJoystickMove(0f, 1f) }, onStop)
                        PtzHoldButton("Up-Right", Icons.Rounded.NorthEast, { onJoystickMove(diag, diag) }, onStop)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PtzHoldButton("Pan left", Icons.AutoMirrored.Rounded.KeyboardArrowLeft, { onJoystickMove(-1f, 0f) }, onStop)
                        Surface(
                            onClick = onStop,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("ptz_stop_button")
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
                        PtzHoldButton("Pan right", Icons.AutoMirrored.Rounded.KeyboardArrowRight, { onJoystickMove(1f, 0f) }, onStop)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PtzHoldButton("Down-Left", Icons.Rounded.SouthWest, { onJoystickMove(-diag, -diag) }, onStop)
                        PtzHoldButton("Tilt down", Icons.Rounded.KeyboardArrowDown, { onJoystickMove(0f, -1f) }, onStop)
                        PtzHoldButton("Down-Right", Icons.Rounded.SouthEast, { onJoystickMove(diag, -diag) }, onStop)
                    }
                }
            }

            val statusText = when {
                ptzState?.lastError != null -> "PTZ error: ${ptzState.lastError}"
                ptzState?.isMoving == true ->
                    "Moving (pan=%.2f, tilt=%.2f)".format(ptzState.pan, ptzState.tilt)
                else -> "Idle · Auto-stops on release (2s safety guard)"
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = if (ptzState?.lastError != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun PtzHoldButton(
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onPress: () -> Unit,
    onRelease: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .size(44.dp)
            .pointerInput(description) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val activeId = down.id
                    onPress()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == activeId }
                            if (change == null || !change.pressed) {
                                break
                            }
                            change.consume()
                        }
                    } finally {
                        onRelease()
                    }
                }
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun PtzDragJoystick(
    cameraId: String,
    onMove: (Float, Float) -> Unit,
    onRelease: () -> Unit
) {
    var knobOffset by remember(cameraId) { mutableStateOf(Offset.Zero) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val surfaceColor = MaterialTheme.colorScheme.surface
    val outlineColor = MaterialTheme.colorScheme.outline

    Box(
        modifier = Modifier
            .size(124.dp)
            .testTag("ptz_joystick")
            .pointerInput(cameraId) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val activePointerId = down.id
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val maxRadius = (minOf(size.width, size.height) / 2f) * 0.78f

                    fun handlePosition(pos: Offset) {
                        val dx = pos.x - center.x
                        val dy = pos.y - center.y
                        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        val clampedDist = dist.coerceAtMost(maxRadius)
                        val ratio = if (dist > 0f) clampedDist / dist else 0f
                        val clampedOffset = Offset(dx * ratio, dy * ratio)
                        knobOffset = clampedOffset

                        val normX = (clampedOffset.x / maxRadius).coerceIn(-1f, 1f)
                        // Screen Y down is negative ONVIF tilt; up is positive tilt
                        val normY = (-clampedOffset.y / maxRadius).coerceIn(-1f, 1f)
                        val mag = hypot(normX.toDouble(), normY.toDouble()).toFloat()
                        if (mag < 0.15f) {
                            onRelease()
                        } else {
                            onMove(normX, normY)
                        }
                    }

                    handlePosition(down.position)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val tracked = event.changes.firstOrNull { it.id == activePointerId }
                            if (tracked == null || !tracked.pressed) {
                                break
                            }
                            tracked.consume()
                            handlePosition(tracked.position)
                        }
                    } finally {
                        knobOffset = Offset.Zero
                        onRelease()
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val outerR = (minOf(size.width, size.height) / 2f) - 4.dp.toPx()
            drawCircle(color = surfaceColor, radius = outerR, center = center)
            drawCircle(
                color = outlineColor,
                radius = outerR,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )
            // 0.15f deadzone ring
            drawCircle(
                color = outlineColor.copy(alpha = 0.4f),
                radius = outerR * 0.15f,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )
            drawCircle(
                color = primaryColor,
                radius = 18.dp.toPx(),
                center = center + knobOffset
            )
        }
    }
}

@Composable
private fun CameraQuickSwitchCards(
    cameras: List<CameraConfig>,
    selectedCameraId: String,
    activeAudioCameraId: String?,
    isMuted: Boolean,
    alertCameraIds: Set<String>,
    columns: Int,
    onSelectCamera: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        cameras.chunked(columns.coerceAtLeast(1)).forEach { rowCams ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                rowCams.forEach { cam ->
                    val isSelected = cam.id == selectedCameraId
                    val isAlerting = cam.id in alertCameraIds
                    val hasAudio = cam.id == activeAudioCameraId && !isMuted
                    OutlinedCard(
                        onClick = { onSelectCamera(cam.id) },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            width = if (isSelected || isAlerting) 2.dp else 1.dp,
                            color = when {
                                isAlerting -> AlertRed
                                isSelected -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.outline
                            }
                        ),
                        colors = CardDefaults.outlinedCardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_switch_${cam.id}")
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
                                Text(
                                    text = cam.displayName,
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
                                    text = if (cam.ptzSupported) "PTZ" else "Fixed",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (hasAudio) {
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
                if (rowCams.size < columns) {
                    repeat(columns - rowCams.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
