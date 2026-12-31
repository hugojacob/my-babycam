/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.babycam.core.alerts.AlertBadgeInfo
import com.babycam.core.alerts.FullscreenGridResolver
import com.babycam.core.alerts.LayoutMode
import com.babycam.core.alerts.MonitorLifecycleState
import com.babycam.core.alerts.ResolvedGridSlot
import com.babycam.core.alerts.WakeAlertState
import com.babycam.core.model.CameraConfig
import com.babycam.core.model.FullscreenGridConfig
import com.babycam.core.model.GridLayoutPreset
import com.babycam.core.model.GridSlotConfig
import com.babycam.core.model.ResolvedStreamTier
import com.babycam.core.model.StreamQualityMode
import com.babycam.core.model.TileScaleMode
import com.babycam.core.model.TriggerType
import com.babycam.core.streaming.PlayerDiagnostics
import com.babycam.core.streaming.PlayerPlaybackState
import com.babycam.ui.components.VideoHudPill
import com.babycam.ui.theme.AlertRed
import com.babycam.ui.theme.BabyCamTheme
import com.babycam.ui.theme.StatusAmber
import com.babycam.ui.theme.StatusGreen
import com.babycam.ui.viewmodels.LiveMonitorUiState
import kotlinx.coroutines.delay

internal const val OVERLAY_INITIAL_REVEAL_MS = 3_000L
internal const val OVERLAY_INTERACTION_AUTO_HIDE_MS = 4_000L

/**
 * Hides Android 15 system bars while in Immersive Fullscreen Grid (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`)
 * and restores them immediately when exiting, opening `GridConfigurationSheet`, or entering Settings.
 * Never sets `FLAG_KEEP_SCREEN_ON` (E5).
 */
@Composable
fun ImmersiveSystemBarsEffect(immersive: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, immersive) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            if (immersive) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (immersive) {
                val disposeWindow = view.context.findActivity()?.window
                if (disposeWindow != null) {
                    WindowCompat.getInsetsController(disposeWindow, view)
                        .show(WindowInsetsCompat.Type.systemBars())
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveImmersiveGridScreen(
    uiState: LiveMonitorUiState,
    showGridConfigSheet: Boolean,
    onExitImmersive: () -> Unit,
    onOpenGridConfig: () -> Unit,
    onSelectAudioCamera: (String, Boolean) -> Unit,
    onToggleMute: () -> Unit,
    onCycleQuality: (String) -> Unit,
    onExpandCamera: (String) -> Unit,
    onDismissPromotedAlert: (String) -> Unit,
    onRetryTile: (String) -> Unit,
    onAttachSurface: (String, TextureView) -> Unit,
    onDetachSurface: (String) -> Unit,
    onDetachSurfaceHandle: ((String, TextureView) -> Unit)? = null,
    initialOverlayVisible: Boolean = true,
    renderVideoSurface: Boolean = true
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.screenWidthDp > configuration.screenHeightDp

    val plan = remember(
        uiState.fullscreenGridConfig,
        uiState.enabledCameras,
        uiState.wakeState.promotedAlertCameraIds,
        uiState.wakeState.alertBadges,
        uiState.wakeState.recordingCameraIds,
        uiState.wakeState.activeAudioCameraId,
        isLandscape
    ) {
        FullscreenGridResolver.resolve(
            config = uiState.fullscreenGridConfig,
            enabledCameras = uiState.enabledCameras,
            promotedAlertCameraIds = uiState.wakeState.promotedAlertCameraIds,
            alertBadges = uiState.wakeState.alertBadges,
            recordingCameraIds = uiState.wakeState.recordingCameraIds,
            activeAudioCameraId = uiState.wakeState.activeAudioCameraId,
            isLandscape = isLandscape
        )
    }

    var overlayVisible by rememberSaveable { mutableStateOf(initialOverlayVisible) }
    var isInitialReveal by rememberSaveable { mutableStateOf(initialOverlayVisible) }
    var interactionTick by remember { mutableIntStateOf(0) }

    // UI-only overlay auto-hide timer (E5: never prevents OS screen sleep)
    LaunchedEffect(overlayVisible, showGridConfigSheet, interactionTick) {
        if (overlayVisible && !showGridConfigSheet) {
            val timeoutMs = if (isInitialReveal) OVERLAY_INITIAL_REVEAL_MS else OVERLAY_INTERACTION_AUTO_HIDE_MS
            delay(timeoutMs)
            isInitialReveal = false
            overlayVisible = false
        }
    }

    fun noteOverlayInteraction() {
        isInitialReveal = false
        overlayVisible = true
        interactionTick++
    }

    fun toggleOverlay() {
        isInitialReveal = false
        overlayVisible = !overlayVisible
        if (overlayVisible) {
            interactionTick++
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "immersive_alert_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "immersive_pulse_alpha"
    )

    val density = LocalDensity.current
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    var bottomStripHeightPx by remember { mutableIntStateOf(0) }
    val showBottomAudioStrip = plan.slots.size >= 2 && plan.effectiveCameraIds.size >= 2

    val topClearanceDp: Dp = if (overlayVisible) {
        with(density) { topBarHeightPx.toDp() }.coerceAtLeast(56.dp)
    } else {
        0.dp
    }
    val bottomClearanceDp: Dp = if (overlayVisible && showBottomAudioStrip) {
        with(density) { bottomStripHeightPx.toDp() }.coerceAtLeast(56.dp)
    } else {
        0.dp
    }

    val cutoutAndSideInsets = WindowInsets.displayCutout
        .union(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
        .asPaddingValues()

    val forcedHdCount = remember(plan.effectiveCameraIds, uiState.wakeState.qualityOverrides) {
        plan.effectiveCameraIds.count { uiState.wakeState.qualityOverrides[it] == StreamQualityMode.FORCED_HD }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("immersive_grid_root")
    ) {
        // Video Grid Canvas (standard Row/Column + weight — zero SubcomposeLayout/BoxWithConstraints per frame)
        ImmersiveGridTopology(
            effectivePreset = plan.effectivePreset,
            slots = plan.slots,
            isLandscape = isLandscape,
            modifier = Modifier.fillMaxSize()
        ) { slot ->
            key(slot.slotIndex) {
                ImmersiveGridTileCell(
                    slot = slot,
                    uiState = uiState,
                    tileScaleMode = uiState.fullscreenGridConfig.tileScaleMode,
                    overlayVisible = overlayVisible,
                    pulseAlphaProvider = { pulseAlpha },
                    topClearance = if (slot.isTopRow) topClearanceDp else 0.dp,
                    bottomClearance = if (slot.isBottomRow) bottomClearanceDp else 0.dp,
                    renderVideoSurface = renderVideoSurface,
                    onTapTile = ::toggleOverlay,
                    onTapEmptySlot = {
                        noteOverlayInteraction()
                        onOpenGridConfig()
                    },
                    onListenCamera = { camId ->
                        noteOverlayInteraction()
                        onSelectAudioCamera(camId, true)
                    },
                    onCycleQuality = { camId ->
                        noteOverlayInteraction()
                        onCycleQuality(camId)
                    },
                    onExpandCamera = { camId ->
                        onExpandCamera(camId)
                    },
                    onDismissPromotedAlert = { camId ->
                        noteOverlayInteraction()
                        onDismissPromotedAlert(camId)
                    },
                    onRetryTile = { camId ->
                        noteOverlayInteraction()
                        onRetryTile(camId)
                    },
                    onAttachSurface = onAttachSurface,
                    onDetachSurface = { id, tv ->
                        if (onDetachSurfaceHandle != null && tv != null) {
                            onDetachSurfaceHandle(id, tv)
                        } else {
                            onDetachSurface(id)
                        }
                    }
                )
            }
        }

        // Revealed Top Translucent Action Bar
        AnimatedVisibility(
            visible = overlayVisible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xE6080B0E),
                                Color(0xA6080B0E),
                                Color.Transparent
                            )
                        )
                    )
                    .onSizeChanged { topBarHeightPx = it.height }
                    .padding(cutoutAndSideInsets)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("immersive_overlay_top_bar")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        OverlayPillButton(
                            onClick = onExitImmersive,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("immersive_exit_button")
                        ) {
                            Icon(
                                Icons.Rounded.FullscreenExit,
                                contentDescription = "Exit fullscreen",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            if (isLandscape || configuration.screenWidthDp >= 380) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Exit",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White
                                )
                            }
                        }

                        val presetShortLabel = when (plan.effectivePreset) {
                            GridLayoutPreset.SINGLE_1X1 -> "1-Up"
                            GridLayoutPreset.SPLIT_2 -> "Split"
                            GridLayoutPreset.GRID_3_FOCUS -> "1+2 Focus"
                            GridLayoutPreset.GRID_2X2 -> "2×2"
                            GridLayoutPreset.AUTO -> "Auto"
                        }
                        val camCount = plan.effectiveCameraIds.size
                        VideoHudPill(
                            text = "$presetShortLabel · $camCount ${if (camCount == 1) "Cam" else "Cams"}",
                            modifier = Modifier.testTag("immersive_layout_summary_chip")
                        )
                        if (forcedHdCount > 2) {
                            VideoHudPill(
                                text = "High bandwidth",
                                containerColor = StatusAmber.copy(alpha = 0.90f),
                                contentColor = Color.Black
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OverlayPillButton(
                            onClick = {
                                noteOverlayInteraction()
                                onOpenGridConfig()
                            },
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("immersive_config_button")
                        ) {
                            Icon(
                                Icons.Rounded.Tune,
                                contentDescription = "Configure grid",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Grid",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }

                        OverlayPillButton(
                            onClick = {
                                noteOverlayInteraction()
                                onToggleMute()
                            },
                            containerColor = if (uiState.wakeState.isMuted) {
                                Color(0xD9332024)
                            } else {
                                Color(0xD91E272E)
                            },
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("immersive_mute_button")
                        ) {
                            Icon(
                                imageVector = if (uiState.wakeState.isMuted) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = if (uiState.wakeState.isMuted) "Unmute all" else "Mute all",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Revealed Bottom Quick Audio Switcher Strip (FlowRow wrapping for 393 dp zero-clip)
        AnimatedVisibility(
            visible = overlayVisible && showBottomAudioStrip,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xB3080B0E),
                                Color(0xE6080B0E)
                            )
                        )
                    )
                    .onSizeChanged { bottomStripHeightPx = it.height }
                    .padding(cutoutAndSideInsets)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("immersive_bottom_audio_strip")
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val visibleCams = plan.slots.mapNotNull { it.camera }
                    for (cam in visibleCams) {
                        val isActiveAudio = cam.id == uiState.wakeState.activeAudioCameraId &&
                            !uiState.wakeState.isMuted
                        Surface(
                            onClick = {
                                noteOverlayInteraction()
                                onSelectAudioCamera(cam.id, true)
                            },
                            shape = RoundedCornerShape(999.dp),
                            color = if (isActiveAudio) StatusGreen.copy(alpha = 0.92f) else Color(0xCC1E272E),
                            border = BorderStroke(
                                1.dp,
                                if (isActiveAudio) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.16f)
                            ),
                            modifier = Modifier.testTag("immersive_audio_pill_${cam.id}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                if (isActiveAudio) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = cam.displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Surface(
                        onClick = {
                            noteOverlayInteraction()
                            onToggleMute()
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = if (uiState.wakeState.isMuted) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            Color(0xCC1E272E)
                        },
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                        modifier = Modifier.testTag("immersive_bottom_mute_pill")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (uiState.wakeState.isMuted) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (uiState.wakeState.isMuted) "Unmute" else "Mute",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImmersiveGridTopology(
    effectivePreset: GridLayoutPreset,
    slots: List<ResolvedGridSlot>,
    isLandscape: Boolean,
    modifier: Modifier = Modifier,
    tileContent: @Composable (ResolvedGridSlot) -> Unit
) {
    val dividerColor = Color(0xFF0D1114)
    val gap = 2.dp
    Box(modifier = modifier.background(dividerColor)) {
        when (effectivePreset) {
            GridLayoutPreset.SINGLE_1X1 -> {
                slots.firstOrNull()?.let { slot ->
                    Box(Modifier.fillMaxSize()) { tileContent(slot) }
                }
            }

            GridLayoutPreset.SPLIT_2 -> {
                if (isLandscape) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        slots.take(2).forEach { slot ->
                            Box(Modifier.weight(1f).fillMaxHeight()) { tileContent(slot) }
                        }
                    }
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(gap),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        slots.take(2).forEach { slot ->
                            Box(Modifier.weight(1f).fillMaxWidth()) { tileContent(slot) }
                        }
                    }
                }
            }

            GridLayoutPreset.GRID_3_FOCUS -> {
                if (isLandscape) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        slots.getOrNull(0)?.let { primary ->
                            Box(Modifier.weight(0.60f).fillMaxHeight()) { tileContent(primary) }
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(gap),
                            modifier = Modifier.weight(0.40f).fillMaxHeight()
                        ) {
                            slots.drop(1).take(2).forEach { secondary ->
                                Box(Modifier.weight(1f).fillMaxWidth()) { tileContent(secondary) }
                            }
                        }
                    }
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(gap),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        slots.getOrNull(0)?.let { primary ->
                            Box(Modifier.weight(0.55f).fillMaxWidth()) { tileContent(primary) }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            modifier = Modifier.weight(0.45f).fillMaxWidth()
                        ) {
                            slots.drop(1).take(2).forEach { secondary ->
                                Box(Modifier.weight(1f).fillMaxHeight()) { tileContent(secondary) }
                            }
                        }
                    }
                }
            }

            GridLayoutPreset.GRID_2X2,
            GridLayoutPreset.AUTO -> {
                Column(
                    verticalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    ) {
                        slots.take(2).forEach { slot ->
                            Box(Modifier.weight(1f).fillMaxHeight()) { tileContent(slot) }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    ) {
                        slots.drop(2).take(2).forEach { slot ->
                            Box(Modifier.weight(1f).fillMaxHeight()) { tileContent(slot) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImmersiveGridTileCell(
    slot: ResolvedGridSlot,
    uiState: LiveMonitorUiState,
    tileScaleMode: TileScaleMode,
    overlayVisible: Boolean,
    pulseAlphaProvider: () -> Float,
    topClearance: Dp,
    bottomClearance: Dp,
    renderVideoSurface: Boolean,
    onTapTile: () -> Unit,
    onTapEmptySlot: () -> Unit,
    onListenCamera: (String) -> Unit,
    onCycleQuality: (String) -> Unit,
    onExpandCamera: (String) -> Unit,
    onDismissPromotedAlert: (String) -> Unit,
    onRetryTile: (String) -> Unit,
    onAttachSurface: (String, TextureView) -> Unit,
    onDetachSurface: (String, TextureView?) -> Unit
) {
    val camera = slot.camera
    if (camera == null) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0C140F))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                .clickable(onClick = onTapTile)
                .padding(top = topClearance, bottom = bottomClearance)
                .testTag("immersive_empty_slot_${slot.slotIndex}")
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(12.dp)
            ) {
                Text(
                    text = "Slot ${slot.slotIndex + 1} · Empty Slot",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (overlayVisible) {
                    FilledTonalButton(
                        onClick = onTapEmptySlot,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text("Tap to assign", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        return
    }

    val diagnostics = uiState.diagnosticsByCamera[camera.id]
    val alertInfo = uiState.wakeState.alertBadges[camera.id]
    val isAlerting = alertInfo != null
    val hasAudio = camera.id == uiState.wakeState.activeAudioCameraId && !uiState.wakeState.isMuted
    val hasCryPriority = camera.id == uiState.cryPriorityCameraId
    val qualityMode = uiState.wakeState.qualityOverrides[camera.id] ?: StreamQualityMode.AUTO
    val isRecording = camera.id in uiState.wakeState.recordingCameraIds

    val borderColor = when {
        isAlerting -> AlertRed
        hasAudio -> StatusGreen
        else -> Color.Transparent
    }

    val controlsAlpha by animateFloatAsState(
        targetValue = if (overlayVisible) 1f else 0f,
        animationSpec = tween(180),
        label = "tile_controls_alpha_${camera.id}"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapTile
            )
            .then(
                if (borderColor != Color.Transparent) {
                    Modifier.border(2.dp, borderColor)
                } else {
                    Modifier
                }
            )
            .testTag("immersive_tile_${camera.id}")
    ) {
        if (renderVideoSurface) {
            key(camera.id) {
                val videoW = diagnostics?.videoWidth ?: 0
                val videoH = diagnostics?.videoHeight ?: 0
                val heldViewRef = remember(camera.id) { arrayOfNulls<TextureView>(1) }
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv ->
                            heldViewRef[0] = tv
                            tv.tag = TextureScaleParams(videoW, videoH, tileScaleMode)
                            tv.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                                val tex = view as TextureView
                                val params = (tex.tag as? TextureScaleParams)
                                    ?: TextureScaleParams(0, 0, TileScaleMode.FIT_LETTERBOX)
                                applyTextureScaleMatrix(tex, params.videoWidth, params.videoHeight, params.scaleMode)
                            }
                            onAttachSurface(camera.id, tv)
                        }
                    },
                    update = { tv ->
                        tv.tag = TextureScaleParams(videoW, videoH, tileScaleMode)
                        applyTextureScaleMatrix(tv, videoW, videoH, tileScaleMode)
                    },
                    modifier = Modifier.fillMaxSize()
                )
                DisposableEffect(camera.id) {
                    onDispose {
                        onDetachSurface(camera.id, heldViewRef[0])
                        heldViewRef[0] = null
                    }
                }
            }
        }

        // Always-visible minimal safety HUD layer (shifted cleanly below top bar when overlay revealed)
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = topClearance + 6.dp, start = 6.dp, end = 6.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                VideoHudPill(
                    text = camera.displayName,
                    containerColor = Color(0xB80A0E0C),
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (slot.isPromotedAlert) {
                        if (overlayVisible) {
                            Surface(
                                onClick = { onDismissPromotedAlert(camera.id) },
                                shape = RoundedCornerShape(999.dp),
                                color = StatusAmber.copy(alpha = 0.94f),
                                modifier = Modifier.testTag("immersive_dismiss_promoted_${camera.id}")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "Pinned",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.Black,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Dismiss pinned alert",
                                        tint = Color.Black,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        } else {
                            VideoHudPill(
                                text = "Alert pinned",
                                containerColor = StatusAmber.copy(alpha = 0.92f),
                                contentColor = Color.Black,
                                modifier = Modifier.testTag("alert_pinned_badge_${camera.id}")
                            )
                        }
                    }
                    if (hasAudio) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = StatusGreen.copy(alpha = 0.90f)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Active audio",
                                tint = Color.White,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp).size(12.dp)
                            )
                        }
                    } else if (uiState.wakeState.isMuted) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xB81E272E)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.VolumeOff,
                                contentDescription = "Muted",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp).size(12.dp)
                            )
                        }
                    }
                }
            }

            if (alertInfo != null) {
                val badgeLabel = if (alertInfo.triggerType == TriggerType.TAPO_BABY_CRY) {
                    "● Cry"
                } else {
                    "● Motion"
                }
                VideoHudPill(
                    text = badgeLabel,
                    containerColor = AlertRed.copy(alpha = 0.92f),
                    modifier = Modifier
                        .graphicsLayer { alpha = pulseAlphaProvider() }
                        .testTag("immersive_alert_badge_${camera.id}")
                )
            }
        }

        // Center stream state indicator
        when (diagnostics?.state) {
            PlayerPlaybackState.CONNECTING,
            PlayerPlaybackState.BUFFERING,
            PlayerPlaybackState.RECOVERING -> {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(26.dp)
                )
            }

            PlayerPlaybackState.STALLED,
            PlayerPlaybackState.ERROR -> {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xD91A1408),
                    border = BorderStroke(1.dp, StatusAmber),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 8.dp)
                        .testTag("immersive_stalled_${camera.id}")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = StatusAmber,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (diagnostics.state == PlayerPlaybackState.STALLED) {
                                    if (overlayVisible) "STALLED" else "STALLED · Tap for Retry"
                                } else {
                                    if (overlayVisible) "Offline" else "Offline · Tap for Retry"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusAmber,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (overlayVisible) {
                            FilledTonalButton(
                                onClick = { onRetryTile(camera.id) },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = StatusAmber,
                                    contentColor = Color.Black
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.testTag("immersive_retry_${camera.id}")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            else -> Unit
        }

        // Revealed per-tile controls (shifted cleanly above bottom strip on bottom-row tiles)
        if (overlayVisible) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer { alpha = controlsAlpha }
                    .padding(bottom = bottomClearance + 6.dp, start = 6.dp, end = 6.dp)
            ) {
                Surface(
                    onClick = { onListenCamera(camera.id) },
                    shape = RoundedCornerShape(999.dp),
                    color = if (hasAudio) StatusGreen.copy(alpha = 0.92f) else Color(0xCC0A0E0C),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .testTag("immersive_listen_${camera.id}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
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
                                hasAudio -> "Audio · Active"
                                else -> "Listen"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.width(4.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val tierLabel = when (diagnostics?.activeTier ?: ResolvedStreamTier.SD_SUB) {
                        ResolvedStreamTier.HD_MAIN -> "HD"
                        ResolvedStreamTier.SD_SUB -> "SD"
                    }
                    val qualityLabel = when {
                        isRecording -> "$tierLabel 🔒"
                        qualityMode == StreamQualityMode.FORCED_HD -> "HD*"
                        qualityMode == StreamQualityMode.FORCED_SD -> "SD*"
                        else -> tierLabel
                    }
                    VideoHudPill(
                        text = qualityLabel,
                        onClick = { onCycleQuality(camera.id) },
                        modifier = Modifier.testTag("immersive_quality_${camera.id}")
                    )

                    Surface(
                        onClick = { onExpandCamera(camera.id) },
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xCC0A0E0C),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        modifier = Modifier.testTag("immersive_expand_${camera.id}")
                    ) {
                        Icon(
                            Icons.Rounded.OpenInFull,
                            contentDescription = "Expand ${camera.displayName}",
                            tint = Color.White,
                            modifier = Modifier.padding(6.dp).size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xD91E272E),
    content: @Composable () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            content()
        }
    }
}

/**
 * Computes and applies a centered aspect-preserving [Matrix] to [TextureView] for
 * [TileScaleMode.FIT_LETTERBOX] (full FOV on OLED black) vs [TileScaleMode.FILL_CROP] (center crop).
 */
internal fun applyTextureScaleMatrix(
    textureView: TextureView,
    videoWidth: Int,
    videoHeight: Int,
    scaleMode: TileScaleMode
) {
    val viewWidth = textureView.width
    val viewHeight = textureView.height
    if (viewWidth <= 0 || viewHeight <= 0) return

    val effectiveVideoW = if (videoWidth > 0 && videoHeight > 0) videoWidth.toFloat() else 16f
    val effectiveVideoH = if (videoWidth > 0 && videoHeight > 0) videoHeight.toFloat() else 9f

    val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
    val videoRatio = effectiveVideoW / effectiveVideoH

    val scaleX: Float
    val scaleY: Float
    when (scaleMode) {
        TileScaleMode.FIT_LETTERBOX -> {
            if (videoRatio > viewRatio) {
                scaleX = 1f
                scaleY = viewRatio / videoRatio
            } else {
                scaleX = videoRatio / viewRatio
                scaleY = 1f
            }
        }
        TileScaleMode.FILL_CROP -> {
            if (videoRatio > viewRatio) {
                scaleX = videoRatio / viewRatio
                scaleY = 1f
            } else {
                scaleX = 1f
                scaleY = viewRatio / videoRatio
            }
        }
    }

    val matrix = Matrix().apply {
        setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
    }
    textureView.setTransform(matrix)
}

private data class TextureScaleParams(
    val videoWidth: Int,
    val videoHeight: Int,
    val scaleMode: TileScaleMode
)

@Preview(name = "Immersive Grid 3-Up Portrait", widthDp = 393, heightDp = 786)
@Preview(name = "Immersive Grid 3-Up Landscape", widthDp = 786, heightDp = 393)
@Composable
fun LiveImmersiveGridPreview() {
    val cams = listOf(
        previewGridCamera("cam-1", "Raphael", "192.168.1.50"),
        previewGridCamera("cam-2", "Elena", "192.168.1.51"),
        previewGridCamera("cam-3", "Playroom", "192.168.1.52")
    )
    BabyCamTheme(darkTheme = true) {
        LiveImmersiveGridScreen(
            uiState = LiveMonitorUiState(
                wakeState = WakeAlertState(
                    lifecycleState = MonitorLifecycleState.ALERT_SPLIT_MULTI,
                    layoutMode = LayoutMode.SPLIT,
                    isImmersiveGrid = true,
                    activeAudioCameraId = "cam-1",
                    alertBadges = mapOf("cam-3" to AlertBadgeInfo("cam-3", TriggerType.TAPO_BABY_CRY, 1_000L)),
                    promotedAlertCameraIds = listOf("cam-3")
                ),
                allCameras = cams,
                enabledCameras = cams,
                fullscreenGridConfig = FullscreenGridConfig(
                    preset = GridLayoutPreset.SPLIT_2,
                    slots = listOf(
                        GridSlotConfig(0, "cam-1"),
                        GridSlotConfig(1, "cam-2"),
                        GridSlotConfig(2, null),
                        GridSlotConfig(3, null)
                    )
                )
            ),
            showGridConfigSheet = false,
            onExitImmersive = {},
            onOpenGridConfig = {},
            onSelectAudioCamera = { _, _ -> },
            onToggleMute = {},
            onCycleQuality = {},
            onExpandCamera = {},
            onDismissPromotedAlert = {},
            onRetryTile = {},
            onAttachSurface = { _, _ -> },
            onDetachSurface = {},
            renderVideoSurface = false
        )
    }
}

internal fun previewGridCamera(id: String, name: String, host: String, enabled: Boolean = true) = CameraConfig(
    id = id,
    displayName = name,
    enabled = enabled,
    host = host,
    onvifPort = 2020,
    username = "admin",
    hasStoredPassword = true,
    mainStreamUri = "rtsp://$host:554/stream1",
    subStreamUri = "rtsp://$host:554/stream2",
    ptzSupported = true,
    ptzProfileToken = "profile_1",
    onvifMotionSupported = true
)
