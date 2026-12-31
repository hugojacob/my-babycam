<!--
  Copyright (c) 2026 Hugo Drumond Jacob
  SPDX-License-Identifier: MIT
-->

# BabyCam Fullscreen Configurable Camera Grid — Design Specification

**Document Status:** Approved Engineering & UX Design Specification (Zero Production Code Changes Applied)  
**Companion Interactive Mockup:** [`docs/fullscreen-grid-mockup/index.html`](fullscreen-grid-mockup/index.html)  
**Target Device & Platform:** Google Pixel 3 (`blueline`), LineageOS 22.1+, Android 15 (API 35, `minSdk = 35`, `targetSdk = 35`, `compileSdk = 36`), 5.5" 18:9 OLED (`1080×2160 px`, `393×786 dp` portrait / `786×393 dp` landscape), continuously wired USB-C power, no lockscreen PIN/pattern.  
**Modules Impacted (Future Implementation):** `:core:model`, `:core:data`, `:core:alerts`, `:core:streaming`, `:app` (`:core:onvif` untouched).

---

## 1. Executive Summary & Scope

BabyCam currently provides two live monitoring layouts under `BabyCamRoute.LiveMonitor`:
- **`LiveFullScreen`** (`app/src/main/kotlin/com/babycam/ui/screens/LiveFullScreen.kt`): Single-camera 16:9 viewport with `TopAppBar`, PTZ joystick/D-pad drawer, Snapshot, MP4 Record, and quick camera switcher cards.
- **`LiveSplitScreen`** (`app/src/main/kotlin/com/babycam/ui/screens/LiveSplitScreen.kt`): Multi-camera `LazyVerticalGrid` inside a `Scaffold(contentWindowInsets = WindowInsets.safeDrawing)` with `TopAppBar` (`"Split (N Cameras)"`) and `16:9` aspect-ratio `OutlinedCard` tiles.

On a bedside Pixel 3 (`393×786 dp` portrait / `786×393 dp` landscape), the existing split-screen `TopAppBar`, system status/navigation bars, and card margins consume substantial OLED area, while users with multiple Tapo C200 cameras (e.g., `Raphael` and `Elena`, plus optional `Playroom` / `Hallway` cameras) have no way to:
1. Enter a true **edge-to-edge Immersive Fullscreen Grid** that hides the `TopAppBar`, status bar, and gesture navigation bar.
2. Select **which** enabled cameras appear in the grid, **reorder** their slots (`Slot 1..4`), choose a **grid layout preset** (`AUTO`, `SINGLE_1X1`, `SPLIT_2`, `GRID_3_FOCUS`, `GRID_2X2`), or choose **`FIT_LETTERBOX` vs. `FILL_CROP`** tile scaling.
3. Switch **audio focus** (single active `AudioTrack`) or **exit fullscreen** cleanly from a **tap-to-reveal overlay** without interrupting video decoding or violating BabyCam's OS-managed sleep and local-LAN invariants (`E1–E9`, `R2`).

This specification defines the complete UX flow, Android 15 edge-to-edge windowing contract, `WakeAlertStateMachine` & `AlertCoordinator` extensions, DataStore persistence & `schemaVersion = 1` backup compatibility, Compose performance guardrails, hard-exclusion compliance (`E1–E9`, `R2`), dependency disclosure (`R4`), and future verification plan.

> **Cross-Milestone Alignment:** Screen names, preset names, state names, control labels, and interaction timings in this specification match the companion interactive studio at [`docs/fullscreen-grid-mockup/index.html`](fullscreen-grid-mockup/index.html) 1:1.

---

## 2. UX & Screen Flows

### 2.1 Visual Tokens & Theme Baseline

All proposed screens and overlays reuse BabyCam's existing Material 3 OLED dark-default palette (`app/src/main/kotlin/com/babycam/ui/theme/Color.kt`, `Theme.kt`):
- **Surfaces & Chrome:** `backgroundDark = #0D1114`, `surfaceDark = #0D1114`, `surfaceContainerDark = #151C21`, `surfaceContainerHighDark = #1E272E`, `surfaceVariantDark = #1A2228`, `outlineDark = #394650`, pure `#000000` OLED letterbox canvas behind video surfaces.
- **Foreground & Accents:** `primaryDark = #8CCBFF`, `onPrimaryDark = #003353`, `secondaryDark = #7FD9B8`, `tertiaryDark = #FFC16B`, `onBackgroundDark = #E1E6EA`, `onSurfaceVariantDark = #B9C6CF`.
- **Semantic HUD Accents:** `AlertRed = #D9383A`, `StatusGreen = #2FA86E`, `StatusAmber = #E59A24`, `NightVisionBg = #0C140F`, `NightVisionMid = #1B2B21`, `NightVisionLine = #98C9A8`.

### 2.2 Entry Points (`1. Split-Screen Entry` & Single-Cam Entry)

Existing `LiveFullScreen` (PTZ, Snapshot, MP4 Record, camera quick-switch) and `LiveSplitScreen` (`TopAppBar` split view) remain completely intact as the non-immersive defaults.

1. **`LiveSplitScreen` `TopAppBar` Actions** (visible when `enabledCameras.isNotEmpty()`):
   - **Configure Grid** (`Icons.Rounded.Tune`, `contentDescription = "Configure grid"`, `testTag = "split_configure_grid_button"`) → opens `GridConfigurationSheet`.
   - **Fullscreen Grid** (`Icons.Rounded.Fullscreen`, `contentDescription = "Fullscreen grid"`, `testTag = "split_fullscreen_grid_button"`) → transitions `WakeAlertState.isImmersiveGrid = true`, hiding the `TopAppBar` and system bars.
   - Existing actions (**Mute/Unmute**, **Alert log**, **Settings**) remain in place.
2. **`LiveFullScreen` `TopAppBar` Actions** (1-camera & multi-camera parity):
   - Add **Fullscreen Grid** (`Icons.Rounded.Fullscreen`, `contentDescription = "Fullscreen grid"`, `testTag = "full_fullscreen_grid_button"`) when `uiState.enabledCameras.isNotEmpty()`. For a **1-enabled-camera** household (where `WakeAlertStateMachine` enforces `LayoutMode.FULLSCREEN`), tapping **Fullscreen Grid** enters 1-up (`SINGLE_1X1`) Immersive Fullscreen Grid directly without requiring `LayoutMode.SPLIT`.
   - Existing `split_view_button` (`Icons.Rounded.GridView`, visible when `enabledCameras.size > 1`), `log_button`, and `settings_button` remain unchanged.
3. **Backward-Compatible Composable Signatures:**
   - All new parameters on `LiveSplitScreen(...)` and `LiveFullScreen(...)` MUST declare default values so existing test call-sites (`BabyCamScreenshotTests.kt`, `BabyCamRobolectricUiTests.kt`, `BabyCamUiTests.kt`) compile without modification:
     - `onEnterImmersiveGrid: () -> Unit = {}`
     - `onOpenGridConfig: () -> Unit = {}`
     - `showGridControls: Boolean = true`
4. **Opt-In Launch/Split Preference (`preferImmersiveOnSplit`):**
   - `FullscreenGridConfig.preferImmersiveOnSplit: Boolean` defaults to **`false`**, preserving current launch, alert-wake, and E2E behavior. When set to `true`, any transition into `LayoutMode.SPLIT` automatically initializes `isImmersiveGrid = true` (see Section 3.4 for wake-from-sleep precedence).

### 2.3 Grid Configuration Sheet (`2. Grid Config Sheet` — `GridConfigurationSheet`)

`GridConfigurationSheet` is presented as a Material 3 `ModalBottomSheet` (`sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)`) reachable from either `LiveSplitScreen`'s **Configure Grid** button or the Immersive Fullscreen Grid overlay's **Grid** button.

#### Window & Orientation Behavior
- Opening `GridConfigurationSheet` sets `ImmersiveSystemBarsEffect(immersive = false)` temporarily to restore Android 15 system bars and pauses the `4_000 ms` overlay auto-hide timer until dismissed or applied, ensuring predictable system Back gesture handling and modal window insets.
- Content is wrapped in `verticalScroll(rememberScrollState())`.
- **Responsive Two-Column Landscape Layout (`786×393 dp`):** When `maxWidth > maxHeight`, the sheet switches from single-column vertical flow to a two-pane row inside the `ModalBottomSheet`:
  - **Left Pane (`~43%`):** Layout Preset chips (`AUTO`, `SINGLE_1X1`, `SPLIT_2`, `GRID_3_FOCUS`, `GRID_2X2`), Tile Scaling segmented toggle (`Fit 16:9` / `Fill / Crop`), `preferImmersiveOnSplit` checkbox, and the **E3** background-monitoring notice.
  - **Right Pane (`~57%`):** Interactive **Spatial Grid Preview & Slot Editor** displaying `Slot 1` .. `Slot N` directly inside the live grid geometry + compact selected-slot quick-assign & accessible swap strip, above the action footer (`Reset to Auto`, `Cancel`, `Apply Layout`).

#### Configuration Controls & Labels
1. **Layout Preset Selector (`GridLayoutPreset`):**
   - `AUTO` (**Auto**) — Adapts automatically to active slot count (`1..4`) and device orientation (`393×786 dp` portrait vs `786×393 dp` landscape).
   - `SINGLE_1X1` (**1-Up (1×1)**) — 1 slot full-viewport.
   - `SPLIT_2` (**2-Up (Split)**) — 2 slots: `1 col × 2 rows` stacked (`50% / 50%` height) in Portrait; `2 cols × 1 row` side-by-side (`50% / 50%` width) in Landscape.
   - `GRID_3_FOCUS` (**3-Up (1+2 Focus)**) — 3 slots: Slot `0` large primary (`55%` top height, full width in Portrait; `60%` left width, full height in Landscape) + Slots `1` & `2` secondary (`45%` bottom row `50%/50%` in Portrait; `40%` right column `50%/50%` in Landscape).
   - `GRID_2X2` (**4-Up (2×2)**) — 4 slots in symmetric `2 cols × 2 rows` (`50% × 50%`).
2. **Interactive Spatial Grid Slot Editor (`Slot 1` .. `Slot N` Directly Inside the Grid):**
   - Instead of a disconnected vertical list of slot rows, `GridConfigurationSheet` renders a **live WYSIWYG interactive preview grid** matching the exact topology of the selected `GridLayoutPreset` and current device orientation (`1×1`, `1×2` portrait / `2×1` landscape, `1+2` portrait top / landscape left, or `2×2`).
   - **In-Cell Slot Identity & Visual Cue:** Every cell inside the preview grid renders its prominent slot badge directly inside the tile (`Slot 1` with `Primary` tag in `GRID_3_FOCUS` / 3-up `AUTO`, `Slot 2`, `Slot 3`, `Slot 4`), the assigned camera name (or dashed `Empty Slot · Tap to assign` placeholder), an `🔊 Audio` indicator on the active audio camera, and a miniature `Fit 16:9` vs `Fill / Crop` framing preview.
   - **Direct In-Grid Assignment & Spatial Swap:**
     - Each cell embeds an inline **Camera Picker** (`ExposedDropdownMenu` / `<select>`) so users can assign or clear a slot right inside its grid cell. Selecting a camera already assigned to another slot **atomically swaps** the two slots so every non-null `cameraId` stays strictly unique.
     - Tapping any cell selects it (highlighted with a `2.dp` `primary` ring), revealing a compact **Quick Assign & Swap Strip** directly underneath the grid with one-tap camera chips (showing a slot badge like `S2` if already placed elsewhere) and a `Clear` chip.
     - **Tap-to-Swap & Accessible Reorder:** Each cell (when `visibleSlots > 1`) includes a **`⇄` Swap** button: tapping `⇄` on `Slot A` and then tapping `Slot B` swaps them spatially in-place. For TalkBack / keyboard / one-handed accessibility, the selected-slot strip also provides **`Prev` / `Next` slot swap** (`Icons.Rounded.ArrowBack` / `Icons.Rounded.ArrowForward`) buttons (no drag-only barrier).
   - **`AUTO` Preset Slot Expansion:** In `AUTO` mode, the spatial grid displays the currently active slots (`1..4`) and offers a compact **`+ Add Slot`** action (when `< 4` slots are shown) so the user can add or rearrange cameras spatially without leaving `AUTO`. Switching from a larger preset (e.g., `2×2`) to a smaller preset (e.g., `2-Up`) hides inactive slots in the grid preview while preserving draft assignments if the user switches back before applying.
   - **Disabled Cameras (`!camera.enabled`):** Shown greyed-out/unselectable with a hint linking to `CameraList` (`Cameras` screen). Toggling grid inclusion never disables monitoring (**E3**).
   - **Minimum 1 Camera Guard & Runtime Fallback:** `"Apply Layout"` is enabled only when **at least 1 visible slot in the active grid has a non-null assigned enabled camera** (disabled otherwise with inline helper text `"Assign at least 1 camera in the visible grid slots to apply"`). At runtime, if camera deletion or disabling leaves `0` valid assigned cameras in a persisted config while `enabledCameras.isNotEmpty()`, `FullscreenGridResolver` falls back automatically to `AUTO` (`enabledCameras.take(4)`).
3. **Tile Scaling Toggle (`TileScaleMode`):**
   - `FIT_LETTERBOX` (**Fit 16:9**, default) — Preserves the full 16:9 field of view centered on `#000000` OLED black so crib corners or head edges are never cropped.
   - `FILL_CROP` (**Fill / Crop**) — Center-crops each 16:9 RTSP feed to fill its tile edge-to-edge (`ContentScale.Crop` / `TextureView` aspect transform).
4. **Split-Screen Default Behavior Checkbox:**
   - `"Open Split-Screen directly in Fullscreen Grid"` → persists `FullscreenGridConfig.preferImmersiveOnSplit`.
5. **E3 Background-Monitoring Notice:**
   - Persistent informational card/banner inside the sheet: *"Unassigned cameras stay armed for cry & motion alerts in the background."*
6. **Footer Actions:**
   - **Reset to Auto** → resets draft to `GridLayoutPreset.AUTO`, `emptyList()` slots (auto-populated from `enabledCameras.take(4)`), `FIT_LETTERBOX`, and `preferImmersiveOnSplit = false`.
   - **Cancel** → discards draft changes and closes the sheet.
   - **Apply Layout** → persists normalized `FullscreenGridConfig` via `UserPreferencesRepository.update(...)`, updates `activeAudioCameraId` if the previous audio camera is no longer in the visible grid, and triggers stream reconciliation.

### 2.4 Grid Geometry Matrix (Pixel 3 `393×786 dp` Portrait vs. `786×393 dp` Landscape)

| Preset / Effective Slot Count | Portrait (`393×786 dp`) | Landscape (`786×393 dp`) | Visual Divider & Highlight Rules |
|---|---|---|---|
| **1-up (`SINGLE_1X1` or `AUTO` with 1 cam)** | `1 × 1` full viewport (`100% × 100%`) | `1 × 1` full viewport (`100% × 100%`) | Full OLED canvas `#000000`; `2.dp` `AlertRed` border if alerting. |
| **2-up (`SPLIT_2` or `AUTO` with 2 cams)** | `1 col × 2 rows` (`100% × 50%` each) | `2 cols × 1 row` (`50% × 100%` each) | `2.dp` `#0D1114` divider; `2.dp` `StatusGreen` / `primary` border on active audio tile, `AlertRed` on alerting tile. |
| **3-up (`GRID_3_FOCUS` or `AUTO` with 3 cams)** | Top primary (`100% × 55%`) + Bottom row of 2 (`50% × 45%` each) | Left primary (`60% × 100%`) + Right column of 2 (`40% × 50%` each) | `Slot 0` holds the primary feed; `Slot 1` & `Slot 2` hold secondary feeds. |
| **4-up (`GRID_2X2` or `AUTO` with 4 cams)** | `2 cols × 2 rows` (`50% × 50%` each) | `2 cols × 2 rows` (`50% × 50%` each) | If `GRID_2X2` is chosen with 3 assigned cameras, Slot 4 renders an `"Empty Slot"` / `"Tap to assign"` placeholder (non-streaming). |

### 2.5 Edge-to-Edge Immersive Fullscreen Grid (`3. Immersive Fullscreen Grid`)

1. **System Bars & Root Container (Android 15 / API 35):**
   - `MonitorActivity.onCreate()` calls `enableEdgeToEdge()`.
   - `ImmersiveSystemBarsEffect(immersive = isImmersiveGrid && !showGridConfigSheet)` inside `LiveMonitor` configures `WindowCompat.getInsetsController(window, view)`:
     - When `immersive == true`:
       ```kotlin
       controller.systemBarsBehavior =
           WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
       controller.hide(WindowInsetsCompat.Type.systemBars())
       ```
     - When `immersive == false` (exiting immersive mode, opening `GridConfigurationSheet`, entering `SETTINGS_GUARD`, or `onDispose`):
       ```kotlin
       controller.show(WindowInsetsCompat.Type.systemBars())
       ```
   - The video grid root uses `Modifier.fillMaxSize().background(Color.Black)` with **zero** `Scaffold`, **zero** `TopAppBar`, and **zero** `WindowInsets.safeDrawing` outer padding so camera feeds occupy 100% of Pixel 3's `1080×2160 px` OLED screen edge-to-edge.
2. **Cutout-Safe Overlay Insets:**
   - Interactive controls inside the Tap-to-Reveal Overlay apply `WindowInsets.displayCutout.union(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)).asPaddingValues()` plus `12.dp` padding so controls never clip under notches or rounded corners on any API 35 device while keeping Pixel 3's 18:9 edges crisp.
3. **System Back & Rotation Continuity:**
   - Register `BackHandler(enabled = uiState.wakeState.isImmersiveGrid && !showGridConfigSheet)` inside `LiveMonitor` to dispatch `WakeAlertAction.UserSetImmersiveGrid(false)`, returning cleanly to `LiveSplitScreen` (or `LiveFullScreen` for 1 camera) without touching `NavDisplay.onBack` or `GridConfigurationSheet`'s own Back dismissal.
   - `MonitorActivity` declares `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden"`, so rotating between `393×786 dp` portrait and `786×393 dp` landscape recomposes the grid geometry and `AUTO` orientation layout seamlessly while preserving `isImmersiveGrid`, active RTSP `StreamPlayer` instances, and `activeAudioCameraId`.
4. **Power & OS-Managed Screen Sleep (`E5`, `E6`, `E8`):**
   - `FLAG_KEEP_SCREEN_ON` is **never** set. Android's OS Screen Timeout turns off the display normally. Any tap on the grid or overlay fires `MonitorActivity.onUserInteraction()` → `AlertCoordinator.onUserActivity()` → `WakeLauncher.pokeScreenTimeout()` (`ON_AFTER_RELEASE`). When the OS turns off the screen, `DisplayMonitor` executes immediate mute, `NonCancellable` recording finalization, `stopAndReleaseAll()`, and `finishAndRemoveTask()`.

### 2.6 Tap-to-Reveal Overlay Controls & Tile States

1. **Overlay Visibility Lifecycle (`overlayVisible`):**
   - Entering Immersive Fullscreen Grid sets `overlayVisible = true` for **`3_000 ms`** on initial entry so the user sees how to exit and switch audio, then auto-hides (`overlayVisible = false`).
   - Any single tap on a grid tile or empty canvas toggles `overlayVisible = !overlayVisible`.
   - When `overlayVisible == true`, any overlay button interaction resets a **`4_000 ms`** UI-only auto-hide timer (`LaunchedEffect(overlayVisible, showGridConfigSheet, lastInteractionElapsedMs)`). Opening `GridConfigurationSheet` pauses the timer until dismissed.
   - **E5 Compliance:** This `3_000 ms` / `4_000 ms` timer controls **only Compose overlay visibility** (`overlayVisible`) and never keeps the device awake or extends screen sleep.
2. **Always-Visible Minimal Safety Layer (`overlayVisible == false`):**
   - Zero interactive buttons, zero navigation bars, zero `TopAppBar`.
   - Per-tile minimal non-interactive corner indicators (`10.sp`–`11.sp`, translucent pill `alpha = 0.72f`):
     - **Top-left:** Camera name (`Raphael`, `Elena`, etc.).
     - **Top-right (conditional):** `🔊` active audio badge on the single `activeAudioCameraId` tile (or compact `🔇` badge when `isMuted == true`), plus pulsing `AlertRed` `● Cry` / `● Motion` pill when alerting, plus `"Alert pinned"` tag if temporarily safety-promoted.
     - **Center (when stream is not `PLAYING`):** `CircularProgressIndicator` during `CONNECTING`/`BUFFERING`/`RECOVERING`, or non-interactive `STALLED · Tap for Retry` / `Offline · Tap for Retry` pill during `STALLED`/`ERROR`.
3. **Revealed Overlay Layer (`overlayVisible == true`):**
   - Animated with `AnimatedVisibility` + `Modifier.graphicsLayer { alpha = ... }` (Draw-phase only, avoiding `AndroidView`/`TextureView` recomposition).
   - **Overlay Scrim vs. Per-Tile HUD & Control Clearance (Zero Occlusion):**
     - **Top-Row Clearance:** When `overlayVisible == true`, all top-edge tiles (including both tiles in Landscape `SPLIT_2` and the primary tile in `GRID_3_FOCUS`) apply dynamic top padding below the global **Top Translucent Action Bar** (`~56–60 dp`, or measured bar height + cutout inset) so per-tile top corner HUD badges (camera name, `Alert pinned`, `● Cry` / `● Motion`, `🔊`) shift cleanly underneath and are never occluded while the overlay is open.
     - **Bottom-Row Clearance:** All bottom-edge tiles (including both tiles in Landscape `SPLIT_2`, the bottom row of `GRID_3_FOCUS`, and the bottom row of `GRID_2X2`) apply dynamic bottom padding above the **Bottom Quick Audio Switcher Strip** (`~56–60 dp`, or measured strip height when `visibleSlotCount >= 2` + gesture/cutout inset) so per-tile controls (`Audio · Active`/`Listen`, `SD/HD`, `Expand`, and `Dismiss` on safety-promoted tiles) remain unobstructed and fully tappable.
   - **Top Translucent Action Bar:**
     - **Exit Fullscreen** (`Icons.Rounded.FullscreenExit`, label `"Exit"` on wide layouts, `>= 48×48 dp` touch target) → dispatches `UserSetImmersiveGrid(false)`.
     - **Layout Summary Chip** (e.g., `"2×2 · 2 Cams"`, `"1+2 Focus"`, `"Split · 2 Cams"`).
     - **Configure Grid** (`Icons.Rounded.Tune`, `"Grid"`) → opens `GridConfigurationSheet`.
     - **Mute All / Unmute** (`Icons.AutoMirrored.Rounded.VolumeOff` / `VolumeUp`) → dispatches `WakeAlertAction.UserToggleMute`.
   - **Per-Tile Interactive Controls (overlaid per tile):**
     - **Audio Focus Button:** Displays `StatusGreen` **`"Audio · Active"`** (or **`"Audio · Cry 30s"`** during the 30 s `TAPO_BABY_CRY` priority dwell) when active & unmuted, or translucent **`"Listen"`** otherwise. Tapping dispatches `WakeAlertAction.UserSelectAudioCamera(cam.id, unmuteIfMuted = true)`, atomically selecting audio focus, unmuting if muted, and overriding any active 30 s cry dwell (`audioPriorityCryUntilElapsedMs = 0L`).
     - **Quality Pill (`SD` / `HD` / `HD*` / `SD*` / `🔒`):** Cycles `StreamQualityMode` (`AUTO -> FORCED_SD -> FORCED_HD -> AUTO`), respecting active recording tier lock.
     - **Expand (`LiveFullScreen`) Button (`4. Single-Cam Expand`):** Jumps to `LiveFullScreen` for PTZ pan/tilt, Snapshot, and MP4 Record on that camera (`UserToggleLayout(cameraId = cam.id)` which exits `isImmersiveGrid = false`).
     - **Promoted Alert `Dismiss` Pill (when `cam.id in promotedAlertCameraIds`):** Dispatches `WakeAlertAction.UserDismissPromotedAlert(cam.id)` to manually clear a temporary safety promotion early.
     - **Interactive `Retry` Button (when `STALLED` or `ERROR`):** Centered `FilledTonalButton("Retry")` calling `rtspStreamManager.retryTile(cam.id)` directly in Immersive Fullscreen Grid.
   - **Bottom Quick Audio Switcher Strip (when `visibleSlotCount >= 2`):**
     - Compact one-handed bottom scrim strip using `FlowRow` wrapping and compact pill sizing (`horizontalArrangement = Arrangement.spacedBy(6.dp)`, `verticalArrangement = Arrangement.spacedBy(6.dp)`) so up to 4 camera audio pills plus the `Mute` pill (e.g. `[🔊 Raphael] [Elena] [Playroom] [Hallway] [🔇 Mute]`) remain completely visible inside Pixel 3's `393 dp` portrait width with zero horizontal clipping or overflow. Tapping any camera pill dispatches `UserSelectAudioCamera(cam.id, unmuteIfMuted = true)` with one thumb tap.

---

## 3. Software Architecture & Module-by-Module Changes

BabyCam's acyclic module dependency graph remains strictly preserved:  
`:core:model` → `:core:alerts`, `:core:onvif`, `:core:data`, `:core:streaming` → `:app`.

### 3.1 `:core:model` (`DomainModels.kt`)

Add pure-Kotlin grid configuration models to `core/model/src/main/kotlin/com/babycam/core/model/DomainModels.kt`:

```kotlin
enum class GridLayoutPreset {
    AUTO,           // Adapts to active slot count & orientation (1..4)
    SINGLE_1X1,     // 1 slot: 1x1 full screen
    SPLIT_2,        // 2 slots: 1x2 stacked (Portrait) / 2x1 side-by-side (Landscape)
    GRID_3_FOCUS,   // 3 slots: 1 large primary + 2 secondary
    GRID_2X2        // 4 slots: 2x2 symmetric
}

enum class TileScaleMode {
    FIT_LETTERBOX,  // Preserves full 16:9 FOV on OLED black
    FILL_CROP       // Center-crop to fill tile edge-to-edge
}

data class GridSlotConfig(
    val slotIndex: Int,        // 0..3
    val cameraId: String?      // null = unassigned/empty placeholder slot
)

data class FullscreenGridConfig(
    val preset: GridLayoutPreset = GridLayoutPreset.AUTO,
    val slots: List<GridSlotConfig> = emptyList(),
    val tileScaleMode: TileScaleMode = TileScaleMode.FIT_LETTERBOX,
    val preferImmersiveOnSplit: Boolean = false
) {
    fun normalized(enabledCameraIds: Set<String>): FullscreenGridConfig
}
```

And add `val fullscreenGridConfig: FullscreenGridConfig = FullscreenGridConfig()` to `UserPreferences` (`DomainModels.kt`), defaulting cleanly with zero breaking changes to existing call-sites.

**Normalization & Slot Uniqueness Contract (`FullscreenGridConfig.normalized`):**
- Clamps `slots` to indices `0..3` (sorted by `slotIndex`), clears any `cameraId` not in `enabledCameraIds`, and **deduplicates** non-null `cameraId`s (retaining the first occurrence and clearing subsequent duplicates to `null`).
- Slot swap helper `swapSlots(indexA: Int, indexB: Int)` exchanges `cameraId`s cleanly for accessible Move Up/Down and atomic UI assignment swaps.

### 3.2 `:core:data` (`DataStoreUserPreferencesRepository.kt` & `ConfigBackupManager.kt`)

1. **DataStore Primitive Persistence (`DataStoreUserPreferencesRepository.kt`):**
   Persist `FullscreenGridConfig` using 4 flat primitive preference keys in `babycam_user_preferences` (matching the repository's existing pattern, zero Room database migration):
   - `KEY_FULLSCREEN_GRID_PRESET = stringPreferencesKey("fullscreen_grid_preset")` (default `"AUTO"`)
   - `KEY_FULLSCREEN_GRID_SLOTS = stringPreferencesKey("fullscreen_grid_slots")` (comma-separated length-4 slot token string, e.g. `"cam-1,cam-2,,"`, default `""` representing auto-populate)
   - `KEY_FULLSCREEN_GRID_SCALE_MODE = stringPreferencesKey("fullscreen_grid_scale_mode")` (default `"FIT_LETTERBOX"`)
   - `KEY_FULLSCREEN_GRID_PREFER_IMMERSIVE = booleanPreferencesKey("fullscreen_grid_prefer_immersive_on_split")` (default `false`)
   - Unknown/corrupt enum names read safely via `runCatching { enumValueOf(...) }.getOrDefault(...)`.

2. **Backup Compatibility Decision (`ConfigBackupModels.kt` & `ConfigBackupManager.kt`):**
   - **Decision:** Keep `ConfigBackupManager.SCHEMA_VERSION = 1` (`BabyCamBackupV1`) **unchanged**. Treat `FullscreenGridConfig` as a **device-local viewing preference** on the dedicated Pixel 3 and exclude it from `BabyCamBackupV1` JSON export/import.
   - **Rationale:** `ConfigBackupManager` configures `Json { ignoreUnknownKeys = false }` and rejects `schemaVersion != 1`. Keeping `BabyCamBackupV1` untouched avoids breaking existing v1 backup files, avoids `schemaVersion = 2` migration complexity, and avoids `MERGE` ID-remapping hazards across serialized slot strings. On `ImportMode.REPLACE`, `preferencesRepository.update` preserves local `fullscreenGridConfig` (or resets dangling camera IDs naturally via `FullscreenGridConfig.normalized`).

### 3.3 `:core:alerts` (`WakeAlertStateMachine.kt`)

Extend `WakeAlertState` and `WakeAlertAction` in `core/alerts/src/main/kotlin/com/babycam/core/alerts/WakeAlertStateMachine.kt`:

1. **State Additions (`WakeAlertState`):**
   ```kotlin
   val isImmersiveGrid: Boolean = false,
   val promotedAlertCameraIds: List<String> = emptyList()
   ```
   - `isImmersiveGrid` is orthogonal to `LayoutMode.FULLSCREEN` vs `LayoutMode.SPLIT`, allowing a **1-enabled-camera** household (`LayoutMode.FULLSCREEN`) to enter `SINGLE_1X1` Immersive Fullscreen Grid without violating `WakeAlertStateMachine`'s invariant (`enabledCameraIds.size == 1 -> LayoutMode.FULLSCREEN`).

2. **Action Additions & Extensions (`WakeAlertAction`):**
   - `data class UserSetImmersiveGrid(val enabled: Boolean, val visibleGridCameraIds: List<String> = emptyList()) : WakeAlertAction`
   - `data class UserSelectAudioCamera(val cameraId: String, val unmuteIfMuted: Boolean = false) : WakeAlertAction`
     - Default `unmuteIfMuted = false` preserves 100% compatibility with existing `WakeAlertStateMachineTest` assertions.
     - Grid overlay `"Listen"` taps and bottom audio-bar taps pass `unmuteIfMuted = true`, atomically setting `activeAudioCameraId = action.cameraId`, `isMuted = false` (if `unmuteIfMuted`), and `audioPriorityCryUntilElapsedMs = 0L` in a single transition.
   - `data class UserDismissPromotedAlert(val cameraId: String) : WakeAlertAction`
   - Update `UserOpenManual`, `UserToggleLayout`, and `UserExitSettings` with `val preferImmersiveOnSplit: Boolean = false` (default `false` preserves all existing tests).
   - Update `AlertEligible` with `val preferImmersiveOnSplit: Boolean = false` and `val visibleGridCameraIds: List<String> = emptyList()` (both defaulted for backward compatibility).

3. **Exact Transition Rules:**
   - **`UserToggleLayout(cameraId = specificId)` (Single-Cam Expand):** Sets `isImmersiveGrid = false`, clears `promotedAlertCameraIds`, and enters `LayoutMode.FULLSCREEN` on `specificId`.
   - **`CamerasConfigChanged` while `isImmersiveGrid == true`:**
     - `>= 2 -> 1` enabled camera: `layoutMode` transitions to `LayoutMode.FULLSCREEN` (existing rule), `isImmersiveGrid` **remains `true`** (rendering the sole remaining enabled camera 1-up regardless of prior slot assignment), `promotedAlertCameraIds` is cleared, and `activeAudioCameraId` is set to the sole camera.
     - `-> 0` enabled cameras (`LayoutMode.EMPTY`): unconditionally sets `isImmersiveGrid = false` (restoring system bars), clears `promotedAlertCameraIds`, and renders `EmptyMonitorScreen`.
   - **`UserEnterSettings` (`SETTINGS_GUARD`):** Sets `isImmersiveGrid = false`, clears `promotedAlertCameraIds`, restores system bars, and emits `WakeSideEffect.StopStreamsForSettings`.
   - **`ScreenOffDetected` / `WakeWatchdogExpired` / `ActivityOnStop` (`IDLE_SCREEN_OFF`):** Resets `isImmersiveGrid = false`, clears `promotedAlertCameraIds`, and emits `WakeSideEffect.TeardownStreamsAndFinishActivity`.
   - **Wake-from-Sleep Precedence vs. `preferImmersiveOnSplit`:**
     - `IDLE_SCREEN_OFF -> ALERT_FULLSCREEN` (single-camera wake) **always** opens standard `LiveFullScreen` (`isImmersiveGrid = false`) so PTZ, Snapshot, and MP4 Record remain one tap away.
     - Whenever `LayoutMode.SPLIT` is entered — via manual Split open (`UserOpenManual`, `UserToggleLayout(null)`, `UserExitSettings`) or multi-camera alert escalation (`ALERT_FULLSCREEN -> ALERT_SPLIT_MULTI`) — `isImmersiveGrid` initializes to `preferImmersiveOnSplit` (`false` by default).

### 3.4 `:app` (`AlertCoordinator.kt`, `FullscreenGridResolver`, `LiveMonitorViewModel.kt`, `BabyCamRootEntrypoint.kt`)

#### 3.4.1 Visible Stream Restriction & `activeAudioCameraId` Re-Targeting (`AlertCoordinator`)
- In `AlertCoordinator.reconcileStreamsForInputs`:
  - When `machineState.isImmersiveGrid == true`, `AlertCoordinator` resolves `visibleCameraIds` **strictly** to the effective grid cameras (`FullscreenGridResolver.resolve(...).effectiveCameraIds`, capped to unique enabled IDs) rather than all `enabledCameras`.
  - Unassigned enabled cameras do **not** open RTSP players, protecting Tapo C200's 2–3 concurrent RTSP session limit and Pixel 3's SDM845 Venus hardware video decoder capacity, while continuing background Tapo `NotificationListenerService` and ONVIF `PullPoint` alert monitoring (**E3**).
- **Audio Re-Targeting Guarantee:** Whenever entering `isImmersiveGrid`, applying a new `FullscreenGridConfig`, or demoting a promoted alert camera, if `activeAudioCameraId` is `null` or not in `effectiveGridCameraIds`, `AlertCoordinator` / `WakeAlertStateMachine` immediately re-targets `activeAudioCameraId = effectiveGridCameraIds.firstOrNull()` so `AudioFocusController` and the active-audio UI indicator never desync.

#### 3.4.2 Unassigned-Camera Safety Promotion & Demotion Lifecycle
If `AlertEligible(camX, ...)` fires while `isImmersiveGrid == true` and `camX` is enabled (**E3**) but **not** in the user's configured `resolvedGridCameraIds`:
1. **Step 1 — Fill Empty Slot:** If the active grid preset has an empty (`null`) slot, place `camX` into the first empty slot.
2. **Step 2 — Expand Up to 4 Slots:** Else if the active slot count is `< 4`, temporarily expand the displayed grid by 1 slot (`1->2`, `2->3`, `3->4`) appending `camX` with an `"Alert pinned"` chip.
3. **Step 3 — Lowest-Priority Eviction (at 4 slots):** Else (all 4 slots are occupied), scan slots `3` down to `0` and temporarily substitute the first evictable camera — **never** evicting a camera in `recordingCameraIds`, `alertBadges`, or `activeAudioCameraId` (unless overridden by a higher-priority `TAPO_BABY_CRY`). If all 4 slots are simultaneously recording or alerting, retain the 4 highest-priority active cameras (never dropping an active MP4 recording).

- **Persistence Isolation:** Temporary safety promotion updates only `WakeAlertState.promotedAlertCameraIds` in memory and **never** mutates persisted `FullscreenGridConfig` in DataStore.
- **Exact Demotion / Expiry Rule:** `AlertCoordinator` schedules a monotonic expiry job anchored to `WakeAlertStateMachine.BADGE_EXPIRY_MS` (`300_000L ms`, 5 minutes) that dispatches `WakeAlertAction.PruneExpiredBadges`. When a promoted camera's `AlertBadgeInfo` expires (or on `UserDismissPromotedAlert`, `GridConfigurationSheet` Apply, `UserSetImmersiveGrid(false)`, `UserEnterSettings`, or `ScreenOffDetected`), `camX` is removed from `promotedAlertCameraIds`. If `camX` held `activeAudioCameraId`, audio focus re-targets to the first visible configured slot.

#### 3.4.3 Pure-Kotlin Grid Resolver (`FullscreenGridResolver`)
Introduce a stateless, unit-testable resolver (`FullscreenGridResolver`) used by both `AlertCoordinator` (for `visibleCameraIds`) and `LiveMonitorViewModel` / UI (for slot layout):
- Input: `config: FullscreenGridConfig`, `enabledCameras: List<CameraConfig>`, `promotedAlertCameraIds: List<String>`, `alertBadges: Map<String, AlertBadgeInfo>`, `recordingCameraIds: Set<String>`, `activeAudioCameraId: String?`, `isLandscape: Boolean`.
- Output: `ResolvedGridPlan(effectivePreset: GridLayoutPreset, slots: List<ResolvedGridSlot>, effectiveCameraIds: List<String>, usedFallback: Boolean)`.
- Guarantees:
  - Non-null `cameraId`s in `slots` are strictly unique.
  - If user configuration resolves to `0` enabled cameras while `enabledCameras.isNotEmpty()`, falls back to `GridLayoutPreset.AUTO` with `enabledCameras.take(4)` (`usedFallback = true`).

### 3.5 `:core:streaming` (`RtspStreamManager.kt` & `AudioFocusController.kt`)

- **`RtspStreamManager` `AUTO` Tier Policy:** Already takes `layoutModeIsFullscreen: Boolean`. When `isImmersiveGrid == true`, `AlertCoordinator` passes `layoutModeIsFullscreen = (visibleCameraIds.size == 1)` so a 1-up (`SINGLE_1X1`) grid automatically selects `HD_MAIN` while `>= 2` grid tiles default to `SD_SUB` (with per-tile `HD*`/`SD*` override pills and active recording tier lock preserved).
- **Multi-HD Advisory:** If the user forces `> 2` simultaneous tiles to `FORCED_HD`, the overlay displays a subtle non-blocking `"High bandwidth"` / Tapo session advisory.
- **`AudioFocusController`:** Unchanged single-`AudioTrack` invariant (`C.TRACK_TYPE_AUDIO` enabled on at most 1 unmuted tile + any recording tiles; `0` tracks when muted or screen off).

### 3.6 Compose Performance & Reliability Guardrails (`app/.../ui/screens/LiveImmersiveGridScreen.kt`)

1. **No `SubcomposeLayout` / `BoxWithConstraints` per frame in the grid body:** Layout `1×1`, `1×2`, `2×1`, `1+2`, and `2×2` topologies using standard `Row` and `Column` with `Modifier.weight(...)`. (Read orientation / window aspect once at the container level or via `LocalConfiguration.current` / `LocalWindowInfo.current` rather than nesting `BoxWithConstraints` inside tiles.)
2. **Stable Slot & Video Surface Keying:**
   - Key each outer slot container by `key(slot.slotIndex)` and the inner `AndroidView({ TextureView(it) })` by `key(effectiveCameraId)` + `DisposableEffect(effectiveCameraId)`.
   - Because `FullscreenGridResolver` enforces strict uniqueness of non-null `cameraId`s across slots, `RtspStreamManager.surfaces[cameraId]` never collides and toggling the overlay, rotating Pixel 3, or reordering slots never tears down/recreates `Media3StreamPlayer` instances unnecessarily.
3. **Draw-Phase Animation Deferral:** Animate overlay fade (`overlayAlpha`) and alert badge pulse (`pulseAlpha`) via `Modifier.graphicsLayer { alpha = ... }` so animation frames execute in the Draw phase without triggering Composition or recreating `TextureView` modifiers.
4. **Overlay Scrim Clearance & `FlowRow` Bottom Switcher Layout:**
   - Pass tile edge flags (`isTopRow: Boolean`, `isBottomRow: Boolean`) from `FullscreenGridResolver` (e.g., in Landscape `SPLIT_2`, both tiles have `isTopRow = true` and `isBottomRow = true`; in `GRID_3_FOCUS` Portrait, slot `0` has `isTopRow = true` and slots `1..2` have `isBottomRow = true`; in `GRID_3_FOCUS` Landscape, slot `0` has both `isTopRow = true` and `isBottomRow = true` while slots `1` and `2` have `isTopRow` and `isBottomRow` respectively).
   - When `overlayVisible == true`, top-row tiles apply top HUD clearance below the global Top Translucent Action Bar (`~56–60 dp`, or measured bar height via `onSizeChanged` / `onPlaced` converted to `Dp`), and bottom-row tiles apply bottom HUD clearance above the Bottom Quick Audio Switcher Strip (`~56–60 dp`, or measured strip height when `visibleSlotCount >= 2`), shifting only the Compose HUD/control containers inside each tile while leaving the underlying `TextureView` edge-to-edge and unclipped.
   - Implement the Bottom Quick Audio Switcher Strip with Compose `FlowRow` (`maxItemsInEachRow` unconstrained, compact pill padding) so up to 4 camera audio pills + `Mute` wrap cleanly onto a second compact line if needed within Pixel 3's `393 dp` portrait width with zero horizontal clipping or overflow, and drive bottom-row tile clearance dynamically from the measured strip height so wrapped strips never overlap bottom-row tile controls (`Audio · Active`/`Listen`, `SD/HD`, `Expand`, `Dismiss`).
5. **Hoist Flows & Avoid Backwards Writes:** Collect `uiState` once in `BabyCamNavHost` (`LiveMonitor` entry) via `collectAsStateWithLifecycle()`. Keep `overlayVisible` and `showGridConfigSheet` inside `LiveMonitor` / `LiveImmersiveGridScreen` using `rememberSaveable` + `LaunchedEffect` auto-hide timers, with zero side-effects during composition.

---

## 4. Point-by-Point Hard Exclusions Compliance Matrix (`E1–E9` & `R2`)

| Invariant | Repository Rule (`AGENTS.md` §3) | How Preserved by Design Spec & Companion Mockup |
|---|---|---|
| **E1 — 100% Local LAN Only** | Zero cloud endpoints, zero analytics/telemetry, `allowBackup="false"`, `LocalSubnetValidator` RFC 1918 IPv4 enforcement. | Zero network endpoints or analytics added. `GridConfigurationSheet` uses only existing LAN-validated cameras. Companion mockup (`docs/fullscreen-grid-mockup/index.html`) uses 0 external requests/CDNs and RFC 1918 sample IPs (`192.168.1.50..53`). |
| **E2 — Pan/Tilt-Only ONVIF PTZ** | Continuous pan/tilt + `Stop` only; zero preset/tour/home APIs. | Grid tiles never expose PTZ presets or patrols; tapping **Expand** routes to `LiveFullScreen`, which exposes continuous pan/tilt + `Stop` only. `:core:onvif` is untouched. |
| **E3 — Simple On/Off Switches Only** | Per-camera and per-schedule On/Off switches only; no snooze or force-active overrides. | `FullscreenGridConfig` controls **display slot inclusion only**. Unassigned enabled cameras remain armed in `AlertCoordinator` / `BabyCamMonitorService` / `TapoNotificationListenerService` and automatically safety-promote into the grid if an alert fires. `GridConfigurationSheet` displays an explicit notice confirming this. |
| **E4 — Read-Only Tapo Listener** | `TapoNotificationListenerService` never cancels, snoozes, or mutates Tapo notifications. | `TapoNotificationListenerService` is completely untouched. |
| **E5 — OS-Managed Screen Sleep** | Never use `FLAG_KEEP_SCREEN_ON`, custom wake countdown timers, "Keep Awake" / "Sleep Now" buttons, or Device Admin / Accessibility APIs. | Immersive mode never sets `FLAG_KEEP_SCREEN_ON`. The `3_000 ms` / `4_000 ms` overlay timer hides **UI controls only** and never prevents display sleep. Tapping the screen/overlay delegates to `MonitorActivity.onUserInteraction()` → `WakeLauncher.pokeScreenTimeout()` (`ON_AFTER_RELEASE`). |
| **E6 — Untouched Brightness & Volume** | Never modify `SCREEN_BRIGHTNESS` or `STREAM_MUSIC` volume. | Audio Focus and Mute All operate exclusively through `WakeAlertAction.UserSelectAudioCamera` / `UserToggleMute` → `AudioFocusController` (Media3 `C.TRACK_TYPE_AUDIO` + player `volume` `0f`/`1f`). |
| **E7 — Silent Wake Notification** | Full-screen wake notification channel (`babycam_wake_channel_v1`) remains silent. | `WakeLauncher` notification channel configuration is untouched. |
| **E8 — Zero Background Audio When Screen Is Off** | Tear down all RTSP players and audio tracks immediately when display turns off (`0` active tracks in `AudioFlinger`). | `DisplayMonitor` (`STATE_ON -> != STATE_ON`), `ACTION_SCREEN_OFF`, and `MonitorActivity.onStop()` dispatch `ScreenOffDetected` / `ActivityOnStop`, resetting `isImmersiveGrid = false`, finalizing MP4s under `NonCancellable`, stopping all `StreamPlayer`s, and calling `finishAndRemoveTask()`. |
| **E9 — `specialUse` FGS Only** | `BabyCamMonitorService` uses `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` only. | `BabyCamMonitorService` and `AndroidManifest.xml` service declarations are untouched. |
| **R2 — Host/APK Binary Isolation** | Never bundle `ffmpeg`, `mediamtx`, `libvlc`, or GPL binaries in APKs. | Zero native/GPL/host binaries referenced or packaged; `./tools/verify_apk_isolation.sh` remains enforced in CI and pre-push checks. |

---

## 5. Dependency & Source Origin Disclosure (`R4`) & Android Skills Policy

### 5.1 Proposed Production Dependencies
**None (0 new Gradle dependencies).** Every capability in this specification uses libraries already declared in `gradle/libs.versions.toml` and governed by `docs/DEPENDENCY_GOVERNANCE.md` and `docs/OPEN_SOURCE_ATTRIBUTIONS.md`:
- `androidx.core:core-ktx:1.18.0` (`WindowCompat`, `WindowInsetsControllerCompat`)
- `androidx.activity:activity-compose:1.13.0` (`enableEdgeToEdge()`, `BackHandler`)
- `androidx.compose:compose-bom:2026.03.01` (`material3`, `ModalBottomSheet`, `material-icons-extended`, `AnimatedVisibility`, `graphicsLayer`)
- `androidx.navigation3:navigation3-runtime` & `navigation3-ui:1.1.7` + `androidx.lifecycle:lifecycle-viewmodel-navigation3:2.10.0`
- `androidx.datastore:datastore-preferences:1.3.0`
- `androidx.media3:media3-exoplayer` / `media3-exoplayer-rtsp:1.8.0`

### 5.2 Companion Live Mockup Dependencies
**None (0 external dependencies).** [`docs/fullscreen-grid-mockup/index.html`](fullscreen-grid-mockup/index.html) is a single self-contained HTML5 + CSS3 + vanilla ES6 JavaScript file with zero external `<script src>`, `<link href>`, CDN fonts, or network calls.

### 5.3 Source Origin & Attribution
- All design contracts, data models, and UI states are authored specifically for BabyCam based on its existing source tree (`:core:model`, `:core:alerts`, `:core:data`, `:core:streaming`, `:app`) and official Android skills (`navigation-3`, `jetpack-compose-performance`, `testing-setup`, `anr-audit-and-fix`).
- **Zero third-party source code copied.**

### 5.4 Mandatory Android Skills Policy Alignment (`AGENTS.md` §2)
- **Design-Time Skills Consulted:** `navigation-3`, `jetpack-compose-performance`, `testing-setup`, `anr-audit-and-fix`.
- **Future Implementation Skills Required:** When implementing this specification in a future PR, the implementer must additionally consult `compose-preview` (to render `@Preview`s for `GridConfigurationSheet` and `LiveImmersiveGridScreen`), `android-cli` / `android-device-hub` (device/emulator verification), and `android-intent-security` / `android-permissions-security` if any Activity/Window/Intent flags change, and disclose skill usage in the PR description per `AGENTS.md` §2.

---

## 6. Concrete Future Implementation Verification Plan

When the fullscreen configurable camera grid is implemented in a future PR, verification must cover all 5 layers of BabyCam's testing architecture (`docs/testing.md`) before pushing (`AGENTS.md` §5):

### 6.1 Pure-JVM Unit Tests (`:core:model`, `:core:alerts`)
- **`:core:model` (`DomainModelsTest` / `FullscreenGridConfigTest`):**
  - `FullscreenGridConfig.normalized(enabledCameraIds)` deduplicates repeated `cameraId`s, strips disabled/deleted IDs, preserves slot indices `0..3`, and enforces `swapSlots(a, b)`.
  - `FullscreenGridResolver` across `AUTO`, `SINGLE_1X1`, `SPLIT_2`, `GRID_3_FOCUS`, and `GRID_2X2` in both Portrait and Landscape, verifying non-empty `AUTO` fallback when `0` configured cameras remain valid.
- **`:core:alerts` (`WakeAlertStateMachineTest`):**
  - `UserSetImmersiveGrid(true/false)` across `LayoutMode.SPLIT` and 1-camera `LayoutMode.FULLSCREEN`.
  - `UserSelectAudioCamera(id, unmuteIfMuted = true)` atomically unmutes and clears `audioPriorityCryUntilElapsedMs`, while default `unmuteIfMuted = false` preserves existing tests.
  - `CamerasConfigChanged` while `isImmersiveGrid == true` (`>= 2 -> 1` preserves `isImmersiveGrid = true`; `-> 0` clears `isImmersiveGrid = false` and restores bars).
  - `AlertEligible` unassigned-camera 3-step safety promotion (empty slot → expand up to 4 → lowest-priority non-recording eviction), `PruneExpiredBadges` (`BADGE_EXPIRY_MS = 300_000L`), `UserDismissPromotedAlert`, `SETTINGS_GUARD` exit, `ScreenOffDetected` teardown, and `preferImmersiveOnSplit` precedence on single-cam vs multi-cam wake.

### 6.2 DataStore & Backup Robolectric Tests (`:core:data`)
- **DataStore (`DataStoreUserPreferencesRepositoryTest`):** Round-trip read/write for `fullscreen_grid_preset`, `fullscreen_grid_slots`, `fullscreen_grid_scale_mode`, `fullscreen_grid_prefer_immersive_on_split`, and corrupt/unknown enum fallback.
- **Backup Regression (`ConfigBackupManagerTest`):** Confirm `BabyCamBackupV1` (`schemaVersion = 1`, `Json { ignoreUnknownKeys = false }`) exports and imports cleanly without schema breakage and leaves device-local `FullscreenGridConfig` valid.

### 6.3 Compose Behavior & Roborazzi Visual Tests (`:app`)
- **Behavior Tests (`BabyCamRobolectricUiTests.kt`):**
  - Existing `LiveSplitScreen(...)` and `LiveFullScreen(...)` call-sites compile with default parameters.
  - Tap-to-reveal overlay toggle, `3_000 ms` initial reveal, and `4_000 ms` auto-hide via `composeRule.mainClock.advanceTimeBy(4_000L)`.
  - Overlay interactions: `Exit` (`BackHandler` + button), `Mute All`, per-tile `Listen` (`unmuteIfMuted = true`), bottom audio switcher bar, quality cycle (`SD`/`HD`), `Expand` to `LiveFullScreen`, and tile `Retry` when `STALLED`/`ERROR`.
  - `GridConfigurationSheet`: preset switching, in-grid spatial slot preview (`Slot 1..N` rendered in exact Portrait/Landscape topology), in-cell camera picker + quick-assign chips, tap-to-swap & accessible prev/next slot swap, `"Apply Layout"` disabled when `0` visible slots have cameras assigned, `786×393 dp` two-column landscape layout, `Cancel` discard, and `Reset to Auto`.
- **Visual Regression (`BabyCamScreenshotTests.kt` / Roborazzi):**
  - Re-record affected existing goldens (`LiveSplitScreen_7CamAlertPinned_dark.png`, `LiveFullScreen_*.png`) via `./gradlew :app:recordRoborazziDebug` and visually inspect diffs for the new `TopAppBar` grid actions.
  - Add Roborazzi snapshots covering `LiveImmersiveGridScreen` (`1-up`, `2-up`, `3-up 1+2`, `4-up 2×2`, overlay hidden vs revealed, alert promoted tile, `STALLED` tile) across the 9-size matrix (`400/610/900 × 400/500/1000` dp), `GridConfigurationSheet` in `393×786 dp` portrait & `786×393 dp` landscape, and `FontScale(1.5f)`.

### 6.4 On-Device / E2E Emulator Verification (`tools/e2e/run_e2e_emulator.sh`)
- **`BabyCamUiTests` / `BabyCamE2eTest` on API 35:**
  - Verify `WindowInsets` system bars are hidden (`!isVisible(WindowInsets.Type.systemBars())`) in Immersive Fullscreen Grid and restored upon Exit, `GridConfigurationSheet`, and `SETTINGS_GUARD`.
  - Stream `1..4` concurrent MediaMTX RTSP feeds in grid configurations, verify single-`AudioTrack` switching (`dumpsys media.audio_flinger` ≤ 1 active track), and confirm zero `FLAG_KEEP_SCREEN_ON` (`dumpsys window`, **E5**).
  - Verify screen-off teardown (`KEYCODE_SLEEP`) produces `0` active `AudioFlinger` tracks (**E8**) and `BabyCamMonitorService` remains `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` (**E9**).

### 6.5 Canonical Pre-Push Commands
```bash
# 1. Pure-JVM, Robolectric, Roborazzi golden verification, Lint, and Debug + Release APKs
./gradlew :core:model:test :core:alerts:test :core:onvif:test \
  testDebugUnitTest verifyRoborazziDebug lintDebug assembleDebug assembleRelease --console=plain

# 2. R2 Host/GPL binary isolation check on Debug and Release APKs
./tools/verify_apk_isolation.sh

# 3. Dockerized CI parity run
docker compose -f docker/docker-compose.yml run --rm test-runner

# 4. Full Android 15 E2E emulator suite
./tools/e2e/run_e2e_emulator.sh
```
