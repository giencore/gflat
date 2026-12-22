package com.bibicam.app.ui.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val OneUiBlack = Color(0xFF000000)
private val OneUiPillBg = Color(0xA1000000) // ~63% translucent black
private val OneUiPillStrongBg = Color(0xAD141418) // ~68% dark grey-black
private val OneUiActiveCircle = Color(0x3DFFFFFF) // lighter grey highlight
private val OneUiInactiveText = Color(0xFF9E9E9E)
private val OneUiYellow = Color(0xFFFFC107)
private val OneUiRecordRed = Color(0xFFF05A3C)

private val BibiCamOneUiColorScheme = darkColorScheme(
    background = OneUiBlack,
    surface = OneUiBlack,
    primary = OneUiYellow,
    onPrimary = OneUiBlack,
    onBackground = Color.White,
    onSurface = Color.White
)

private enum class ActiveControlPanel {
    ZOOM_PILL,
    QUICK_SETTINGS,
    RATIO_SELECTOR,
    TIMER_SELECTOR,
    VIDEO_QUALITY
}

/**
 * Layar utama Live View kamera bergaya Samsung One UI (Kotlin + Jetpack Compose Material3).
 *
 * Slot [previewContent] menampung View/Surface kamera yang sudah ada (TextureView / PreviewView / SurfaceView)
 * melalui AndroidView tanpa mengubah logika Camera2 / CameraX inti.
 */
@Composable
fun CameraScreen(
    state: CameraUiState,
    callbacks: CameraUiCallbacks,
    previewContent: @Composable () -> Unit,
    overlayContent: @Composable () -> Unit = {},
    rotaryDialContent: @Composable () -> Unit = {}
) {
    val isVideo = state.mode == UiCameraMode.VIDEO
    val isFullOverlayPreview = isVideo ||
        state.aspectRatio == UiAspectRatio.RATIO_9_16 ||
        state.aspectRatio == UiAspectRatio.FULL

    val activePanel = when {
        state.isVideoQualityOpen && isVideo -> ActiveControlPanel.VIDEO_QUALITY
        else -> ActiveControlPanel.ZOOM_PILL
    }

    // Auto-hide collapsible TopBar / Ratio / Timer / Video Quality setelah 4 detik tanpa interaksi
    val isAnyBottomSelectorOpen = state.isVideoQualityOpen
    val isAnyTopSubmenuOpen = state.isRatioSelectorOpen || state.isTimerSelectorOpen
    val isAnyPopupBarOpen = state.isQuickSettingsOpen || isAnyBottomSelectorOpen || isAnyTopSubmenuOpen
    LaunchedEffect(
        isAnyPopupBarOpen,
        state.quickSettingsInteractionTick
    ) {
        if (isAnyPopupBarOpen && !state.isFocusPeakingPanelOpen && !state.isBokehPanelOpen) {
            delay(4000L)
            callbacks.onToggleQuickSettings(false)
        }
    }

    // Logika "Hanya saat fokus manual": tampil selama slider digeser, memudar halus 1,5 detik setelah dilepas
    var manualPeakingActive by remember { mutableStateOf(false) }
    LaunchedEffect(
        state.isFocusPeakingEnabled,
        state.focusPeakingManualOnly,
        state.isFocusSliderDragging
    ) {
        when {
            !state.isFocusPeakingEnabled -> manualPeakingActive = false
            !state.focusPeakingManualOnly -> manualPeakingActive = true
            state.isFocusSliderDragging -> manualPeakingActive = true
            else -> {
                if (manualPeakingActive) {
                    delay(1500L)
                    manualPeakingActive = false
                }
            }
        }
    }

    val targetPeakingOpacity = if (
        state.isFocusPeakingEnabled &&
        (!state.focusPeakingManualOnly || manualPeakingActive)
    ) 1f else 0f

    val effectivePeakingOpacity by animateFloatAsState(
        targetValue = targetPeakingOpacity,
        animationSpec = tween(
            durationMillis = if (targetPeakingOpacity > 0.5f) 140 else 420,
            easing = FastOutSlowInEasing
        ),
        label = "focusPeakingOpacity"
    )

    LaunchedEffect(effectivePeakingOpacity) {
        callbacks.onFocusPeakingOpacityChanged(effectivePeakingOpacity)
    }

    val moonBottomOffset by animateDpAsState(
        targetValue = (if (isFullOverlayPreview) 166.dp else 14.dp) +
            if (state.isRotaryDialOpen && !isAnyBottomSelectorOpen) 128.dp else 0.dp,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "moonBottomOffset"
    )

    MaterialTheme(colorScheme = BibiCamOneUiColorScheme) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OneUiBlack)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
            ) {
                // 1. TOP BAR (solid black, ~8% tinggi layar)
                TopBar(
                    state = state,
                    callbacks = callbacks,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                )

                // 2. PREVIEW + KONTROL AREA
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (isFullOverlayPreview) {
                        // Mode VIDEO / 9:16 / Full: preview memenuhi area hingga tepat di atas ModeSelector
                        PreviewArea(
                            state = state,
                            callbacks = callbacks,
                            fillHeight = true,
                            bottomBadgePadding = moonBottomOffset,
                            previewContent = previewContent,
                            overlayContent = overlayContent,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Soft gradient scrim agar tombol putih tetap jelas di atas video terang
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(210.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.Black.copy(alpha = 0.28f),
                                            Color.Black.copy(alpha = 0.56f)
                                        )
                                    )
                                )
                        )

                        // Overlay Zoom/QuickSettings/Ratio + ShutterRow di atas preview video
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            ControlPanelSwitcher(
                                activePanel = activePanel,
                                state = state,
                                callbacks = callbacks
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            ShutterRow(
                                state = state,
                                callbacks = callbacks,
                                overlayOnPreview = true
                            )
                        }
                    } else {
                        // Mode PHOTO / PRO (3:4 atau 1:1): preview tepat di bawah top bar, bawah hitam solid
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.TopCenter
                            ) {
                                PreviewArea(
                                    state = state,
                                    callbacks = callbacks,
                                    fillHeight = false,
                                    bottomBadgePadding = moonBottomOffset,
                                    previewContent = previewContent,
                                    overlayContent = overlayContent,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            // Area hitam solid untuk baris kontrol (PRO strip / ZoomPill) + tombol shutter
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(OneUiBlack)
                                    .padding(top = if (state.mode == UiCameraMode.PRO) 0.dp else 12.dp, bottom = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                if (state.mode == UiCameraMode.PRO) {
                                    // Tombol Mode Malam (Bulan) di kanan bawah, tepat di atas panel PRO (konsisten dengan PHOTO/VIDEO)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 24.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.CenterEnd
                                    ) {
                                        NightModeMoonButton(
                                            isActive = state.isNightModeActive,
                                            isLowLight = state.isLowLight,
                                            onClick = callbacks.onToggleNightMode
                                        )
                                    }
                                    ProControlPanel(
                                        state = state,
                                        callbacks = callbacks
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                } else {
                                    ControlPanelSwitcher(
                                        activePanel = activePanel,
                                        state = state,
                                        callbacks = callbacks
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                }
                                ShutterRow(
                                    state = state,
                                    callbacks = callbacks,
                                    overlayOnPreview = false
                                )
                            }
                        }
                    }

                    // Rotary Zoom Dial (custom View) selebar penuh layar, mengambang rapi di atas baris ZoomPill
                    if (state.mode != UiCameraMode.PRO) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(bottom = if (isFullOverlayPreview) 164.dp else 172.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            rotaryDialContent()
                        }
                    }
                }

                // 5. SELECTOR MODE (paling bawah, tepat di atas navigation bar)
                ModeSelector(
                    activeMode = state.mode,
                    enabled = !state.isRecording,
                    onModeSelected = callbacks.onModeSelected,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(OneUiBlack)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(top = 8.dp, bottom = 14.dp)
                )
            }

            // Pop-up submenu Rasio / Timer ukuran ringkas di bagian atas (tepat di bawah TopBar, semua mode)
            androidx.compose.animation.AnimatedVisibility(
                visible = state.isTimerSelectorOpen || state.isRatioSelectorOpen,
                enter = fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                    scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.95f),
                exit = fadeOut(tween(170, easing = FastOutSlowInEasing)) +
                    scaleOut(tween(170, easing = FastOutSlowInEasing), targetScale = 0.95f),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = 62.dp)
            ) {
                if (state.isTimerSelectorOpen) {
                    TimerSelector(
                        selectedSeconds = state.timerSeconds,
                        onSelected = { sec ->
                            callbacks.onQuickSettingsInteract()
                            callbacks.onTimerSelected(sec)
                        }
                    )
                } else {
                    RatioSelector(
                        mode = state.mode,
                        selected = state.aspectRatio,
                        onSelected = {
                            callbacks.onQuickSettingsInteract()
                            callbacks.onAspectRatioSelected(it)
                        }
                    )
                }
            }

            // Panel mini pengaturan Focus Peaking (muncul saat tekan lama ikon Focus Peaking di top bar)
            if (state.isFocusPeakingPanelOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { callbacks.onToggleFocusPeakingPanel(false) }
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = state.isFocusPeakingPanelOpen,
                enter = fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                    scaleIn(tween(260, easing = FastOutSlowInEasing), initialScale = 0.96f),
                exit = fadeOut(tween(200, easing = FastOutSlowInEasing)) +
                    scaleOut(tween(200, easing = FastOutSlowInEasing), targetScale = 0.96f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = 62.dp, end = 14.dp)
            ) {
                FocusPeakingMiniPanel(
                    state = state,
                    onColorSelected = callbacks.onFocusPeakingColorSelected,
                    onLevelSelected = callbacks.onFocusPeakingLevelSelected,
                    onManualOnlyChanged = callbacks.onFocusPeakingManualOnlyChanged
                )
            }

            // Panel mini Bokeh Optik (muncul saat mengetuk ikon Bokeh di top bar)
            if (state.isBokehPanelOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { callbacks.onToggleBokehPanel(false) }
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = state.isBokehPanelOpen,
                enter = fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                    scaleIn(tween(240, easing = FastOutSlowInEasing), initialScale = 0.96f),
                exit = fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                    scaleOut(tween(180, easing = FastOutSlowInEasing), targetScale = 0.96f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(top = 62.dp, end = 14.dp)
            ) {
                BokehMiniPanel(
                    state = state,
                    onStyleSelected = callbacks.onBokehStyleSelected,
                    onIntensityChange = callbacks.onBokehIntensityChange,
                    onFocusRadiusChange = callbacks.onBokehFocusRadiusChange,
                    onCenterReset = callbacks.onBokehCenterReset
                )
            }
        }
    }
}

@Composable
fun TopBar(
    state: CameraUiState,
    callbacks: CameraUiCallbacks,
    modifier: Modifier = Modifier
) {
    val isVideo = state.mode == UiCameraMode.VIDEO
    val isExpanded = state.isQuickSettingsOpen
    val menuScrollState = rememberScrollState()
    val flashIcon = when (state.flashMode) {
        UiFlashMode.OFF -> OneUiIcons.FlashOff
        UiFlashMode.ON -> OneUiIcons.FlashOn
        UiFlashMode.AUTO -> OneUiIcons.FlashOn
    }
    val flashTint = if (state.flashMode == UiFlashMode.OFF) Color.White else OneUiYellow
    val dotsTint by animateColorAsState(
        targetValue = if (isExpanded) OneUiYellow else Color.White,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "topBarDotsTint"
    )
    val dotsBg by animateColorAsState(
        targetValue = if (isExpanded) OneUiYellow.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.08f),
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "topBarDotsBg"
    )
    val dotsBorder by animateColorAsState(
        targetValue = if (isExpanded) OneUiYellow.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.18f),
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "topBarDotsBorder"
    )
    val dotsRotation by animateFloatAsState(
        targetValue = if (isExpanded) 45f else 0f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "topBarDotsRotation"
    )

    // Reset timer auto-hide 4 detik saat strip menu atas di-scroll
    LaunchedEffect(menuScrollState.isScrollInProgress) {
        if (menuScrollState.isScrollInProgress) {
            callbacks.onQuickSettingsInteract()
        }
    }

    val interact: (() -> Unit) -> () -> Unit = { action ->
        {
            callbacks.onQuickSettingsInteract()
            action()
        }
    }

    Row(
        modifier = modifier
            .background(OneUiBlack)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Kiri atas: Menu umum Setting (selalu tampil)
        TopBarIconButton(
            icon = OneUiIcons.SettingsGear,
            contentDescription = "Pengaturan",
            tint = Color.White,
            sizeDp = 40.dp,
            iconSizeDp = 22.dp,
            onClick = callbacks.onOpenSettingsClick
        )

        Spacer(modifier = Modifier.width(6.dp))

        // Area menu cepat collapsible (slide/expand horizontal dari kanan ke kiri)
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = isExpanded,
                enter = fadeIn(
                    animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)
                ) + expandHorizontally(
                    expandFrom = Alignment.End,
                    animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing)
                ),
                exit = fadeOut(
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                ) + shrinkHorizontally(
                    shrinkTowards = Alignment.End,
                    animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
                )
            ) {
                Row(
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(OneUiPillStrongBg)
                        .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                        .horizontalScroll(menuScrollState)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    // 1. Flash toggle (FOTO, VIDEO, & PRO)
                    TopBarIconButton(
                        icon = flashIcon,
                        contentDescription = "Flash",
                        tint = flashTint,
                        badgeText = if (state.flashMode == UiFlashMode.AUTO) "A" else null,
                        sizeDp = 34.dp,
                        iconSizeDp = 19.dp,
                        onClick = interact(callbacks.onFlashCycle)
                    )

                    if (isVideo) {
                        // 3. Focus Peaking (juga tersedia di mode VIDEO; tekan lama = panel warna & sensitivitas)
                        TopBarIconButton(
                            icon = if (state.isFocusPeakingEnabled) OneUiIcons.FocusPeakingOn else OneUiIcons.FocusPeakingOff,
                            contentDescription = "Focus Peaking",
                            tint = if (state.isFocusPeakingEnabled) OneUiYellow else Color.White,
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = interact(callbacks.onToggleFocusPeaking),
                            onLongClick = {
                                callbacks.onQuickSettingsInteract()
                                callbacks.onToggleFocusPeakingPanel(!state.isFocusPeakingPanelOpen)
                            }
                        )

                        // 4. Auto Framing / Motion
                        TopBarIconButton(
                            icon = if (state.isAutoFramingEnabled) OneUiIcons.AutoFramingOn else OneUiIcons.AutoFramingOff,
                            contentDescription = "Auto Framing",
                            tint = if (state.isAutoFramingEnabled) OneUiYellow else Color.White,
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = interact(callbacks.onToggleAutoFraming)
                        )

                        // 4. Rasio video
                        QuickSettingTextItem(
                            text = state.aspectRatio.label,
                            highlighted = state.isRatioSelectorOpen,
                            onClick = interact { callbacks.onToggleRatioSelector(!state.isRatioSelectorOpen) }
                        )

                        // 5. Badge 2 baris "UHD / 30"
                        TwoLineQualityBadge(
                            resolution = state.videoResolution,
                            fps = state.videoFps,
                            highlighted = state.isVideoQualityOpen,
                            onClick = interact { callbacks.onToggleVideoQualitySelector(!state.isVideoQualityOpen) }
                        )

                        // 6. Focus tracking
                        TopBarIconButton(
                            icon = if (state.isFocusTrackingEnabled) OneUiIcons.FocusTrackingOn else OneUiIcons.FocusTrackingOff,
                            contentDescription = "Focus Tracking",
                            tint = if (state.isFocusTrackingEnabled) OneUiYellow else Color.White,
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = interact(callbacks.onToggleFocusTracking)
                        )

                        // 7. Stabilisasi video
                        TopBarIconButton(
                            icon = OneUiIcons.StabilizationHand,
                            contentDescription = "Stabilisasi Video",
                            tint = if (state.isStabilizationEnabled) OneUiYellow else Color.White.copy(alpha = 0.7f),
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = interact(callbacks.onToggleStabilization)
                        )
                    } else {
                        // Mode FOTO / PRO (urutan dari kanan: Lab, Flat Field, Focus Peaking, Rasio, Timer, Flash):
                        // 3. Timer stopwatch (membuka TimerSelector pill)
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable {
                                    callbacks.onQuickSettingsInteract()
                                    callbacks.onToggleTimerSelector(!state.isTimerSelectorOpen)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            TimerOptionIcon(
                                seconds = state.timerSeconds,
                                tint = when {
                                    state.isTimerSelectorOpen || state.timerSeconds > 0 -> OneUiYellow
                                    else -> Color.White
                                },
                                sizeDp = 21.dp
                            )
                        }

                        // 4. Rasio (3:4 / 9:16 / 1:1 / Full)
                        QuickSettingTextItem(
                            text = state.aspectRatio.label,
                            highlighted = state.isRatioSelectorOpen,
                            onClick = interact { callbacks.onToggleRatioSelector(!state.isRatioSelectorOpen) }
                        )

                        // 5. Focus Peaking (ketuk = ON/OFF, tekan lama = panel warna & sensitivitas)
                        TopBarIconButton(
                            icon = if (state.isFocusPeakingEnabled) OneUiIcons.FocusPeakingOn else OneUiIcons.FocusPeakingOff,
                            contentDescription = "Focus Peaking",
                            tint = if (state.isFocusPeakingEnabled) OneUiYellow else Color.White,
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = interact(callbacks.onToggleFocusPeaking),
                            onLongClick = {
                                callbacks.onQuickSettingsInteract()
                                callbacks.onToggleFocusPeakingPanel(!state.isFocusPeakingPanelOpen)
                            }
                        )

                        // 5b. Bokeh Optik (Creamy, Dreamy, Swirly, Bubble, Hexagon, Anamorphic)
                        val bokehOn = !state.bokehStyle.equals("OFF", ignoreCase = true)
                        TopBarIconButton(
                            icon = OneUiIcons.BokehIcon,
                            contentDescription = "Bokeh Optik",
                            tint = if (bokehOn || state.isBokehPanelOpen) OneUiYellow else Color.White,
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = {
                                callbacks.onQuickSettingsInteract()
                                callbacks.onToggleBokehPanel(!state.isBokehPanelOpen)
                            }
                        )

                        // 6. Flat Field calibration toggle
                        TopBarIconButton(
                            icon = OneUiIcons.FlatFieldAperture,
                            contentDescription = "Flat Field",
                            tint = if (state.isFlatFieldEnabled) OneUiYellow else Color.White.copy(alpha = 0.72f),
                            sizeDp = 34.dp,
                            iconSizeDp = 19.dp,
                            onClick = interact(callbacks.onToggleFlatField)
                        )

                        // 7. Kalibrasi Flat Field Lab
                        QuickSettingTextItem(
                            text = "Lab",
                            highlighted = state.isFlatFieldEnabled,
                            onClick = interact(callbacks.onOpenFlatFieldLab)
                        )
                    }
                }
            }
        }

        // Kanan atas: Tombol 4 titik (collapse/expand menu cepat)
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(dotsBg)
                .border(1.dp, dotsBorder, CircleShape)
                .clickable { callbacks.onToggleQuickSettings(!isExpanded) },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = OneUiIcons.FourDotsGrid,
                contentDescription = if (isExpanded) "Tutup Menu Cepat" else "Buka Menu Cepat",
                tint = dotsTint,
                modifier = Modifier
                    .size(19.dp)
                    .rotate(dotsRotation)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBarIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color = Color.White,
    badgeText: String? = null,
    sizeDp: androidx.compose.ui.unit.Dp = 40.dp,
    iconSizeDp: androidx.compose.ui.unit.Dp = 23.dp,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .size(sizeDp)
            .clip(CircleShape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = if (onLongClick != null) {
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                } else null
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSizeDp)
        )
        if (badgeText != null) {
            Text(
                text = badgeText,
                color = tint,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 4.dp, bottom = 4.dp)
            )
        }
    }
}

@Composable
private fun FocusPeakingMiniPanel(
    state: CameraUiState,
    onColorSelected: (String) -> Unit,
    onLevelSelected: (String) -> Unit,
    onManualOnlyChanged: (Boolean) -> Unit
) {
    val colorOptions = listOf(
        Triple("RED", "Merah", Color(0xFFFF2A2A)),
        Triple("YELLOW", "Kuning", Color(0xFFFFD60A)),
        Triple("GREEN", "Hijau", Color(0xFF22E062)),
        Triple("WHITE", "Putih", Color(0xFFFFFFFF))
    )
    val levelOptions = listOf(
        "LOW" to "Rendah",
        "MEDIUM" to "Sedang",
        "HIGH" to "Tinggi"
    )

    Column(
        modifier = Modifier
            .width(244.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xEB15151A))
            .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Focus Peaking",
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (state.isFocusPeakingEnabled) "AKTIF" else "NONAKTIF",
                color = if (state.isFocusPeakingEnabled) OneUiYellow else OneUiInactiveText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = "Warna",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                colorOptions.forEach { (key, label, swatch) ->
                    val selected = state.focusPeakingColor.equals(key, ignoreCase = true)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onColorSelected(key) }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(
                                    width = if (selected) 2.2.dp else 1.dp,
                                    color = if (selected) OneUiYellow else Color.White.copy(alpha = 0.3f),
                                    shape = CircleShape
                                )
                        )
                        Text(
                            text = label,
                            color = if (selected) OneUiYellow else Color.White.copy(alpha = 0.78f),
                            fontSize = 9.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = "Sensitivitas",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                levelOptions.forEach { (key, label) ->
                    val selected = state.focusPeakingLevel.equals(key, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) OneUiYellow else Color.Transparent)
                            .clickable { onLevelSelected(key) }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) OneUiBlack else Color.White.copy(alpha = 0.85f),
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Hanya saat fokus manual",
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Switch(
                checked = state.focusPeakingManualOnly,
                onCheckedChange = onManualOnlyChanged,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = OneUiBlack,
                    checkedTrackColor = OneUiYellow,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color.White.copy(alpha = 0.22f),
                    uncheckedBorderColor = Color.Transparent
                ),
                modifier = Modifier.scale(0.78f)
            )
        }
    }
}

@Composable
private fun TwoLineQualityBadge(
    resolution: String,
    fps: Int,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (highlighted) OneUiYellow else Color.White
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = resolution,
            color = color,
            fontSize = 11.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp
        )
        Text(
            text = fps.toString(),
            color = color,
            fontSize = 11.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun PreviewArea(
    state: CameraUiState,
    callbacks: CameraUiCallbacks,
    fillHeight: Boolean,
    bottomBadgePadding: androidx.compose.ui.unit.Dp,
    previewContent: @Composable () -> Unit,
    overlayContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val targetAspect = when (state.aspectRatio) {
        UiAspectRatio.RATIO_3_4 -> 3f / 4f
        UiAspectRatio.RATIO_9_16 -> 9f / 16f
        UiAspectRatio.RATIO_1_1 -> 1f
        UiAspectRatio.RATIO_16_9 -> 16f / 9f
        UiAspectRatio.FULL -> 9f / 20f
    }
    val animatedAspect by animateFloatAsState(
        targetValue = targetAspect,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "previewAspectRatio"
    )

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val viewConfig = LocalViewConfiguration.current
    val touchSlop = viewConfig.touchSlop
    val longPressTimeoutMs = viewConfig.longPressTimeoutMillis.coerceIn(380L, 650L)
    val haptic = LocalHapticFeedback.current
    var focusVisible by remember { mutableStateOf(false) }
    var isDraggingEv by remember { mutableStateOf(false) }
    var evInteractTick by remember { mutableStateOf(0L) }

    // Tetap tampil selama AE/AF terkunci; auto fade-out ±2,5 detik saat tidak terkunci
    LaunchedEffect(state.tapFocusPoint?.token, state.isAeAfLocked, isDraggingEv, evInteractTick) {
        if (state.tapFocusPoint != null) {
            focusVisible = true
            if (!state.isAeAfLocked && !isDraggingEv) {
                delay(2500L)
                focusVisible = false
            }
        } else {
            focusVisible = false
        }
    }

    val focusAlpha by animateFloatAsState(
        targetValue = if (focusVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (focusVisible) 120 else 320),
        label = "focusRingAlpha"
    )

    val previewModifier = if (fillHeight) {
        modifier.fillMaxSize()
    } else {
        modifier.aspectRatio(animatedAspect)
    }

    Box(
        modifier = previewModifier
            .background(OneUiBlack)
            .clipToBounds()
            .onSizeChanged { boxSize = it }
            .pointerInput(state.minZoom, state.maxZoom, longPressTimeoutMs) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    var pinchDetected = false
                    var movedBeyondSlop = false
                    var longPressTriggered = false
                    var totalDrag = 0f
                    var lastZoom = state.zoomLevel
                    val startPos = firstDown.position
                    var lastPos = startPos

                    // Fase deteksi tekan-lama (AE/AF Lock) sebelum timeout terlewati
                    val earlyEndEvent = withTimeoutOrNull(longPressTimeoutMs) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount == 0) {
                                return@withTimeoutOrNull event
                            }
                            if (pressedCount >= 2 && event.calculateCentroidSize(useCurrent = true) > 0f) {
                                pinchDetected = true
                                return@withTimeoutOrNull null
                            }
                            val current = event.changes.firstOrNull()
                            if (current != null) {
                                totalDrag += (current.position - lastPos).getDistance()
                                lastPos = current.position
                                if (totalDrag >= touchSlop) {
                                    movedBeyondSlop = true
                                    return@withTimeoutOrNull null
                                }
                            }
                        }
                    }

                    if (earlyEndEvent == null && !pinchDetected && !movedBeyondSlop && boxSize.width > 0 && boxSize.height > 0) {
                        longPressTriggered = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val nx = (startPos.x / boxSize.width).coerceIn(0f, 1f)
                        val ny = (startPos.y / boxSize.height).coerceIn(0f, 1f)
                        callbacks.onLongPressAeAfLock(nx, ny)
                    }

                    // Lanjutkan tracking hingga semua jari terangkat (mendukung pinch-zoom & konsumsi release long-press)
                    if (earlyEndEvent == null) {
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2 && event.calculateCentroidSize(useCurrent = true) > 0f && !longPressTriggered) {
                                pinchDetected = true
                                val zoomChange = event.calculateZoom()
                                if (abs(zoomChange - 1f) > 0.005f) {
                                    lastZoom = (lastZoom * zoomChange).coerceIn(state.minZoom, state.maxZoom)
                                    callbacks.onPinchZoomChange(lastZoom)
                                    event.changes.forEach { it.consume() }
                                }
                            } else if (pressedCount == 1 && !pinchDetected) {
                                val current = event.changes.firstOrNull()
                                if (current != null) {
                                    totalDrag += (current.position - lastPos).getDistance()
                                    lastPos = current.position
                                    if (longPressTriggered) {
                                        current.consume()
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }

                    if (!longPressTriggered && !pinchDetected && totalDrag < touchSlop && boxSize.width > 0 && boxSize.height > 0) {
                        val nx = (startPos.x / boxSize.width).coerceIn(0f, 1f)
                        val ny = (startPos.y / boxSize.height).coerceIn(0f, 1f)
                        callbacks.onTapFocus(nx, ny)
                    }
                }
            }
    ) {
        // Slot preview asli (TextureView / SurfaceView / PreviewView)
        previewContent()

        // Overlay tambahan (mis. FocusPeaking / HistogramView bila aktif)
        overlayContent()

        // Grid Rule-of-Thirds (1dp, putih semi-transparan)
        if (state.gridEnabled) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokePx = 1.dp.toPx()
                val lineColor = Color.White.copy(alpha = 0.42f)
                val x1 = size.width / 3f
                val x2 = size.width * 2f / 3f
                val y1 = size.height / 3f
                val y2 = size.height * 2f / 3f
                drawLine(lineColor, Offset(x1, 0f), Offset(x1, size.height), strokePx)
                drawLine(lineColor, Offset(x2, 0f), Offset(x2, size.height), strokePx)
                drawLine(lineColor, Offset(0f, y1), Offset(size.width, y1), strokePx)
                drawLine(lineColor, Offset(0f, y2), Offset(size.width, y2), strokePx)
            }
        }

        // Cincin panduan area tajam bokeh (hanya tampil saat panel Bokeh dibuka & aktif)
        if (state.isBokehPanelOpen && !state.bokehStyle.equals("OFF", ignoreCase = true)) {
            BokehFocusGuideOverlay(
                focusX = state.bokehFocusX,
                focusY = state.bokehFocusY,
                focusRadius = state.bokehFocusRadius
            )
        }

        // Reticle Fokus & Kunci AE/AF + Slider Kecerahan (Ikon Matahari)
        val focusPoint = state.tapFocusPoint
        if (focusPoint != null && focusAlpha > 0.01f && boxSize.width > 0 && boxSize.height > 0) {
            val isLocked = state.isAeAfLocked
            val accentColor = if (isLocked) OneUiYellow else Color.White.copy(alpha = 0.94f)
            val density = LocalDensity.current
            val reticleSize = 68.dp
            val reticlePx = with(density) { reticleSize.toPx() }
            val sliderTrackHeight = 112.dp
            val sliderTrackPx = with(density) { sliderTrackHeight.toPx() }
            val sunWidthPx = with(density) { 36.dp.toPx() }
            val gapPx = with(density) { 6.dp.toPx() }
            val edgeMarginPx = with(density) { 8.dp.toPx() }

            val centerX = focusPoint.xFraction * boxSize.width
            val centerY = focusPoint.yFraction * boxSize.height
            val px = (centerX - reticlePx / 2f).roundToInt()
                .coerceIn(edgeMarginPx.roundToInt(), (boxSize.width - reticlePx - edgeMarginPx).roundToInt().coerceAtLeast(0))
            val py = (centerY - reticlePx / 2f).roundToInt()
                .coerceIn(edgeMarginPx.roundToInt(), (boxSize.height - reticlePx - edgeMarginPx).roundToInt().coerceAtLeast(0))

            // Letakkan slider matahari di kanan; pindah otomatis ke kiri jika terlalu dekat tepi kanan
            val placeSunRight = (px + reticlePx + gapPx + sunWidthPx + edgeMarginPx) <= boxSize.width
            val sunLeftPx = if (placeSunRight) {
                (px + reticlePx + gapPx).roundToInt()
            } else {
                (px - gapPx - sunWidthPx).roundToInt().coerceAtLeast(0)
            }
            val sunTopPx = (py + (reticlePx - sliderTrackPx) / 2f).roundToInt()
                .coerceIn(edgeMarginPx.roundToInt(), (boxSize.height - sliderTrackPx - edgeMarginPx).roundToInt().coerceAtLeast(0))

            val evMin = state.proEvMin
            val evMax = state.proEvMax.coerceAtLeast(evMin + 1)
            val evSpan = (evMax - evMin).toFloat()
            val evFraction = ((state.proEvIndex - evMin) / evSpan).coerceIn(0f, 1f)
            var dragEvFloat by remember(state.tapFocusPoint?.token) {
                mutableFloatStateOf(state.proEvIndex.toFloat())
            }
            LaunchedEffect(state.proEvIndex, isDraggingEv) {
                if (!isDraggingEv) {
                    dragEvFloat = state.proEvIndex.toFloat()
                }
            }

            // Label kecil "AE/AF LOCK" di atas reticle saat terkunci
            if (isLocked) {
                val labelW = with(density) { 86.dp.toPx() }
                val labelH = with(density) { 20.dp.toPx() }
                val labelX = (px + (reticlePx - labelW) / 2f).roundToInt()
                    .coerceIn(edgeMarginPx.roundToInt(), (boxSize.width - labelW - edgeMarginPx).roundToInt().coerceAtLeast(0))
                val labelY = if (py - labelH - edgeMarginPx >= 0) {
                    (py - labelH - with(density) { 6.dp.toPx() }).roundToInt()
                } else {
                    (py + reticlePx + with(density) { 6.dp.toPx() }).roundToInt()
                }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(labelX, labelY) }
                        .alpha(focusAlpha)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "AE/AF LOCK",
                        color = OneUiYellow,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                }
            }

            // Kotak reticle dengan 4 sudut siku (gaya kamera Xiaomi / mirrorless) + gembok kuning saat terkunci
            Box(
                modifier = Modifier
                    .offset { IntOffset(px, py) }
                    .size(reticleSize)
                    .alpha(focusAlpha)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = isLocked
                    ) {
                        callbacks.onUnlockAeAf()
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = 1.8.dp.toPx()
                    val arm = size.minDimension * 0.22f
                    val w = size.width
                    val h = size.height
                    // Sudut kiri atas
                    drawLine(accentColor, Offset(0f, 0f), Offset(arm, 0f), strokeW, StrokeCap.Square)
                    drawLine(accentColor, Offset(0f, 0f), Offset(0f, arm), strokeW, StrokeCap.Square)
                    // Sudut kanan atas
                    drawLine(accentColor, Offset(w - arm, 0f), Offset(w, 0f), strokeW, StrokeCap.Square)
                    drawLine(accentColor, Offset(w, 0f), Offset(w, arm), strokeW, StrokeCap.Square)
                    // Sudut kiri bawah
                    drawLine(accentColor, Offset(0f, h), Offset(arm, h), strokeW, StrokeCap.Square)
                    drawLine(accentColor, Offset(0f, h - arm), Offset(0f, h), strokeW, StrokeCap.Square)
                    // Sudut kanan bawah
                    drawLine(accentColor, Offset(w - arm, h), Offset(w, h), strokeW, StrokeCap.Square)
                    drawLine(accentColor, Offset(w, h - arm), Offset(w, h), strokeW, StrokeCap.Square)

                    if (isLocked) {
                        // Ikon gembok kuning di tengah reticle
                        val cx = w / 2f
                        val cy = h / 2f + 1.5.dp.toPx()
                        val bodyW = 13.dp.toPx()
                        val bodyH = 10.dp.toPx()
                        val bodyLeft = cx - bodyW / 2f
                        val bodyTop = cy - bodyH / 2f
                        drawRoundRect(
                            color = OneUiYellow,
                            topLeft = Offset(bodyLeft, bodyTop),
                            size = Size(bodyW, bodyH),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        )
                        val shacklePath = Path().apply {
                            val r = 3.8.dp.toPx()
                            moveTo(cx - r, bodyTop + 0.5.dp.toPx())
                            lineTo(cx - r, bodyTop - 2.6.dp.toPx())
                            cubicTo(
                                cx - r, bodyTop - 2.6.dp.toPx() - r * 1.15f,
                                cx + r, bodyTop - 2.6.dp.toPx() - r * 1.15f,
                                cx + r, bodyTop - 2.6.dp.toPx()
                            )
                            lineTo(cx + r, bodyTop + 0.5.dp.toPx())
                        }
                        drawPath(
                            path = shacklePath,
                            color = OneUiYellow,
                            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                        drawCircle(
                            color = Color.Black.copy(alpha = 0.65f),
                            radius = 1.25.dp.toPx(),
                            center = Offset(cx, cy)
                        )
                    }
                }
            }

            // Slider vertikal ikon matahari untuk atur kecerahan (EV)
            val usableTrackHeightPx = with(density) { (sliderTrackHeight - 24.dp).toPx() }
            Box(
                modifier = Modifier
                    .offset { IntOffset(sunLeftPx, sunTopPx) }
                    .size(width = 36.dp, height = sliderTrackHeight)
                    .alpha(focusAlpha)
                    .pointerInput(evMin, evMax, usableTrackHeightPx) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                isDraggingEv = true
                                dragEvFloat = state.proEvIndex.toFloat()
                                evInteractTick++
                            },
                            onDragEnd = {
                                isDraggingEv = false
                                evInteractTick++
                            },
                            onDragCancel = {
                                isDraggingEv = false
                                evInteractTick++
                            },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                evInteractTick++
                                val deltaEv = (-dragAmount / usableTrackHeightPx.coerceAtLeast(1f)) * evSpan
                                dragEvFloat = (dragEvFloat + deltaEv).coerceIn(evMin.toFloat(), evMax.toFloat())
                                val targetIdx = dragEvFloat.roundToInt().coerceIn(evMin, evMax)
                                if (targetIdx != state.proEvIndex) {
                                    callbacks.onExposureIndexChange(targetIdx)
                                }
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val topPad = 12.dp.toPx()
                    val bottomPad = size.height - 12.dp.toPx()
                    val sunY = bottomPad - evFraction * (bottomPad - topPad)
                    val sunGap = 11.dp.toPx()

                    // Garis trek vertikal tipis (putus di sekitar ikon matahari)
                    if (isLocked || isDraggingEv || state.proEvIndex != 0) {
                        val lineColor = accentColor.copy(alpha = 0.62f)
                        if (sunY - sunGap > topPad) {
                            drawLine(lineColor, Offset(cx, topPad), Offset(cx, sunY - sunGap), 1.3.dp.toPx(), StrokeCap.Round)
                        }
                        if (bottomPad > sunY + sunGap) {
                            drawLine(lineColor, Offset(cx, sunY + sunGap), Offset(cx, bottomPad), 1.3.dp.toPx(), StrokeCap.Round)
                        }
                    }

                    // Ikon matahari halus (lingkaran + 8 sinar)
                    val coreR = 3.8.dp.toPx()
                    drawCircle(
                        color = accentColor,
                        radius = coreR,
                        center = Offset(cx, sunY),
                        style = Stroke(width = 1.6.dp.toPx())
                    )
                    val rayInner = 6.0.dp.toPx()
                    val rayOuter = 8.4.dp.toPx()
                    for (i in 0 until 8) {
                        val rad = Math.toRadians((i * 45).toDouble())
                        val cosA = cos(rad).toFloat()
                        val sinA = sin(rad).toFloat()
                        drawLine(
                            color = accentColor,
                            start = Offset(cx + cosA * rayInner, sunY + sinA * rayInner),
                            end = Offset(cx + cosA * rayOuter, sunY + sinA * rayOuter),
                            strokeWidth = 1.5.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }

        // Timer rekaman saat merekam video
        AnimatedVisibility(
            visible = state.isRecording,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp)
        ) {
            RecordingTimerBadge(seconds = state.recordingSeconds)
        }

        // Kedipan shutter putih singkat saat mengambil foto
        if (state.showShutterFlash) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = 0.6f))
            )
        }

        // Angka hitung mundur timer foto di tengah preview
        if (state.timerCountdownSeconds > 0) {
            Text(
                text = state.timerCountdownSeconds.toString(),
                color = Color.White,
                fontSize = 72.sp,
                fontWeight = FontWeight.Light,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun ControlPanelSwitcher(
    activePanel: ActiveControlPanel,
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    AnimatedContent(
        targetState = activePanel,
        transitionSpec = {
            (fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                scaleIn(tween(260, easing = FastOutSlowInEasing), initialScale = 0.97f))
                .togetherWith(fadeOut(tween(190, easing = FastOutSlowInEasing)))
                .using(SizeTransform(clip = false))
        },
        contentAlignment = Alignment.Center,
        label = "oneUiControlPanel"
    ) { panel ->
        when (panel) {
            ActiveControlPanel.ZOOM_PILL,
            ActiveControlPanel.QUICK_SETTINGS,
            ActiveControlPanel.RATIO_SELECTOR,
            ActiveControlPanel.TIMER_SELECTOR -> {
                ZoomPillRow(
                    zoomLevel = state.zoomLevel,
                    targetZoomLevel = state.targetZoomLevel,
                    isZoomAnimating = state.isZoomAnimating,
                    presets = state.zoomPresets,
                    isNightModeActive = state.isNightModeActive,
                    isLowLight = state.isLowLight,
                    onToggleNightMode = callbacks.onToggleNightMode,
                    onZoomSelected = callbacks.onZoomSelected,
                    onToggleRotaryDial = callbacks.onToggleRotaryDial,
                    onOpenRotaryDialWithZoom = callbacks.onOpenRotaryDialWithZoom
                )
            }
            ActiveControlPanel.VIDEO_QUALITY -> {
                VideoQualitySelector(
                    options = state.availableVideoQualities,
                    currentResolution = state.videoResolution,
                    currentFps = state.videoFps,
                    onSelected = {
                        callbacks.onQuickSettingsInteract()
                        callbacks.onVideoQualitySelected(it)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ZoomPill(
    zoomLevel: Float,
    presets: List<UiZoomPreset>,
    onZoomSelected: (Float) -> Unit,
    targetZoomLevel: Float = zoomLevel,
    isZoomAnimating: Boolean = false,
    onActivePresetRetap: () -> Unit = {},
    onPresetLongPress: (Float) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val highlightRef = if (isZoomAnimating) targetZoomLevel else zoomLevel
    val activeIdx = remember(highlightRef, presets) {
        presets.indices.minByOrNull { abs(presets[it].ratio - highlightRef) } ?: 0
    }

    val itemSize = 38.dp
    val itemGap = 2.dp
    val pillScale by animateFloatAsState(
        targetValue = if (isZoomAnimating) 1.04f else 1.0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
        label = "zoomPillScale"
    )
    // Lingkaran indikator bergeser mulus bergaya kamera iPhone
    val indicatorOffsetX by animateDpAsState(
        targetValue = (itemSize + itemGap) * activeIdx,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "zoomIndicatorOffset"
    )

    Box(
        modifier = modifier
            .scale(pillScale)
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .background(OneUiPillBg)
            .border(0.6.dp, Color.White.copy(alpha = if (isZoomAnimating) 0.22f else 0.12f), RoundedCornerShape(50))
            .padding(horizontal = 4.dp, vertical = 3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        // Indikator lingkaran aktif yang meluncur halus antar preset
        Box(
            modifier = Modifier
                .offset(x = indicatorOffsetX)
                .size(itemSize)
                .clip(CircleShape)
                .background(OneUiActiveCircle)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(itemGap)
        ) {
            presets.forEachIndexed { idx, preset ->
                val isActive = idx == activeIdx
                val textScale by animateFloatAsState(
                    targetValue = if (isActive) 1.0f else 0.90f,
                    animationSpec = spring(dampingRatio = 0.75f, stiffness = 420f),
                    label = "zoomTextScale"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isActive) {
                        if (isZoomAnimating) OneUiYellow else Color.White
                    } else {
                        Color.White.copy(alpha = 0.84f)
                    },
                    animationSpec = tween(180),
                    label = "zoomTextColor"
                )
                val label = if (isActive) {
                    if (!isZoomAnimating && abs(zoomLevel - preset.ratio) < 0.08f) {
                        preset.activeLabel
                    } else if (isZoomAnimating && abs(zoomLevel - preset.ratio) < 0.04f) {
                        preset.activeLabel
                    } else {
                        String.format(java.util.Locale.US, "%.1f×", zoomLevel)
                    }
                } else {
                    preset.numberLabel
                }

                Box(
                    modifier = Modifier
                        .size(itemSize)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = {
                                if (isActive) {
                                    onActivePresetRetap()
                                } else {
                                    onZoomSelected(preset.ratio)
                                }
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPresetLongPress(preset.ratio)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = if (label.length >= 4) 10.5.sp else 12.5.sp,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier.scale(textScale)
                    )
                }
            }
        }
    }
}

@Composable
private fun NightModeMoonButton(
    isActive: Boolean,
    isLowLight: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor by animateColorAsState(
        targetValue = if (isActive) OneUiYellow.copy(alpha = 0.16f) else OneUiPillBg,
        animationSpec = tween(180),
        label = "moonBtnBg"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isActive -> OneUiYellow.copy(alpha = 0.50f)
            isLowLight -> OneUiYellow.copy(alpha = 0.30f)
            else -> Color.White.copy(alpha = 0.14f)
        },
        animationSpec = tween(180),
        label = "moonBtnBorder"
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            isActive -> OneUiYellow
            isLowLight -> OneUiYellow.copy(alpha = 0.72f)
            else -> Color.White
        },
        animationSpec = tween(180),
        label = "moonBtnTint"
    )
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(0.8.dp, borderColor, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = OneUiIcons.CrescentMoon,
            contentDescription = "Mode Malam",
            tint = iconTint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun ZoomPillRow(
    zoomLevel: Float,
    presets: List<UiZoomPreset>,
    onZoomSelected: (Float) -> Unit,
    onToggleRotaryDial: () -> Unit,
    onOpenRotaryDialWithZoom: (Float) -> Unit,
    isNightModeActive: Boolean = false,
    isLowLight: Boolean = false,
    onToggleNightMode: () -> Unit = {},
    targetZoomLevel: Float = zoomLevel,
    isZoomAnimating: Boolean = false
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        // Tengah: Kapsul zoom cepat (.5  1×  2  3) — tahan preset untuk membuka Rotary Dial di angka tsb.
        ZoomPill(
            zoomLevel = zoomLevel,
            targetZoomLevel = targetZoomLevel,
            isZoomAnimating = isZoomAnimating,
            presets = presets,
            onZoomSelected = onZoomSelected,
            onActivePresetRetap = onToggleRotaryDial,
            onPresetLongPress = onOpenRotaryDialWithZoom
        )

        // Kanan: Tombol Mode Malam (Bulan) sejajar di kanan atas tombol flip kamera
        NightModeMoonButton(
            isActive = isNightModeActive,
            isLowLight = isLowLight,
            onClick = onToggleNightMode,
            modifier = Modifier.align(Alignment.CenterEnd)
        )
    }
}

@Composable
private fun QuickSettingTextItem(
    text: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (highlighted) OneUiYellow else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun RatioSelector(
    mode: UiCameraMode,
    selected: UiAspectRatio,
    onSelected: (UiAspectRatio) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = if (mode == UiCameraMode.VIDEO) {
        UiAspectRatio.VIDEO_OPTIONS
    } else {
        UiAspectRatio.PHOTO_OPTIONS
    }

    Row(
        modifier = modifier
            .width(222.dp)
            .height(36.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0xD6141418))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelected(option) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = option.label,
                    color = if (isSelected) OneUiYellow else Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun TimerOptionIcon(
    seconds: Int,
    tint: Color,
    sizeDp: androidx.compose.ui.unit.Dp = 26.dp
) {
    Box(
        modifier = Modifier.size(sizeDp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 1.75.dp.toPx()
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h * 0.56f
            val r = minOf(w, h) * 0.36f

            // Garis tutup atas stopwatch
            drawLine(
                color = tint,
                start = Offset(cx - r * 0.38f, cy - r * 1.28f),
                end = Offset(cx + r * 0.38f, cy - r * 1.28f),
                strokeWidth = strokePx,
                cap = StrokeCap.Round
            )

            // Lingkaran stopwatch (celah kecil di kiri atas agar menyerupai One UI)
            drawArc(
                color = tint,
                startAngle = -58f,
                sweepAngle = 296f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )

            if (seconds <= 0) {
                // Jarum penunjuk & titik tengah saat timer mati (Off)
                drawCircle(
                    color = tint,
                    radius = strokePx * 0.58f,
                    center = Offset(cx, cy)
                )
                drawLine(
                    color = tint,
                    start = Offset(cx, cy),
                    end = Offset(cx - r * 0.44f, cy - r * 0.44f),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round
                )
            }
        }
        if (seconds > 0) {
            Text(
                text = seconds.toString(),
                color = tint,
                fontSize = if (seconds >= 10) 9.sp else 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 2.5.dp)
            )
        }
    }
}

@Composable
fun TimerSelector(
    selectedSeconds: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = listOf(0, 2, 5, 10)
    Row(
        modifier = modifier
            .width(196.dp)
            .height(36.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0xD6141418))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        options.forEach { sec ->
            val isSelected = selectedSeconds == sec
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelected(sec) },
                contentAlignment = Alignment.Center
            ) {
                TimerOptionIcon(
                    seconds = sec,
                    tint = if (isSelected) OneUiYellow else Color.White,
                    sizeDp = 19.dp
                )
            }
        }
    }
}

@Composable
private fun VideoQualitySelector(
    options: List<VideoQualityOption>,
    currentResolution: String,
    currentFps: Int,
    onSelected: (VideoQualityOption) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .height(54.dp)
            .clip(RoundedCornerShape(50))
            .background(OneUiPillStrongBg)
            .border(0.6.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        options.forEach { opt ->
            val isSelected = opt.resolutionLabel == currentResolution && opt.fps == currentFps
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .clickable { onSelected(opt) },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = opt.resolutionLabel,
                        color = if (isSelected) OneUiYellow else Color.White,
                        fontSize = 11.5.sp,
                        lineHeight = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                    )
                    Text(
                        text = opt.fps.toString(),
                        color = if (isSelected) OneUiYellow else Color.White.copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        lineHeight = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
fun ShutterRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks,
    overlayOnPreview: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var decodedThumb by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(state.lastThumbnailUri) {
        val uri: Uri? = state.lastThumbnailUri
        decodedThumb = if (uri != null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, bounds)
                    }
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                    var sample = 1
                    while (maxDim / (sample * 2) >= 180) sample *= 2

                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val rawBmp = resolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, opts)
                    } ?: return@runCatching null

                    val exifOri = runCatching {
                        resolver.openInputStream(uri)?.use { stream ->
                            androidx.exifinterface.media.ExifInterface(stream).getAttributeInt(
                                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                            )
                        } ?: androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                    }.getOrDefault(androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL)

                    val matrix = android.graphics.Matrix()
                    val changed = when (exifOri) {
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> {
                            matrix.postRotate(90f); true
                        }
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> {
                            matrix.postRotate(180f); true
                        }
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> {
                            matrix.postRotate(270f); true
                        }
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                            matrix.postScale(-1f, 1f); true
                        }
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                            matrix.postScale(1f, -1f); true
                        }
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                            matrix.postRotate(90f); matrix.postScale(-1f, 1f); true
                        }
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                            matrix.postRotate(270f); matrix.postScale(-1f, 1f); true
                        }
                        else -> false
                    }
                    if (changed) {
                        Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true).also {
                            if (it !== rawBmp) rawBmp.recycle()
                        }
                    } else {
                        rawBmp
                    }
                }.getOrNull()
            }
        } else null
    }

    val shownBitmap = state.lastThumbnailBitmap ?: decodedThumb

    // Animasi scale 0.9 saat shutter ditekan
    val shutterInteraction = remember { MutableInteractionSource() }
    val isShutterPressed by shutterInteraction.collectIsPressedAsState()
    val shutterScale by animateFloatAsState(
        targetValue = if (isShutterPressed) 0.90f else 1.0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "shutterScale"
    )

    val isProMode = state.mode == UiCameraMode.PRO
    val showVideoShutter = state.mode == UiCameraMode.VIDEO || (isProMode && state.isProVideoMode)

    // Animasi morph lingkaran merah-oranye -> kotak bulat saat merekam
    val recordDotSize by animateDpAsState(
        targetValue = if (state.isRecording) 26.dp else if (isProMode) 68.dp else 30.dp,
        animationSpec = tween(160),
        label = "recordDotSize"
    )
    val recordDotRadius by animateDpAsState(
        targetValue = if (state.isRecording) 8.dp else if (isProMode) 34.dp else 15.dp,
        animationSpec = tween(160),
        label = "recordDotRadius"
    )

    // Animasi rotasi 180° saat tombol flip kamera ditekan
    var flipTargetAngle by remember { mutableFloatStateOf(0f) }
    val flipRotation by animateFloatAsState(
        targetValue = flipTargetAngle,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "flipRotation"
    )

    val buttonDarkBg = if (overlayOnPreview) OneUiPillBg else Color(0xFF262629)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp)
            .height(92.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Kiri: Thumbnail terakhir (±64dp)
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = if (overlayOnPreview) 0.72f else 1f))
                .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                .clickable(onClick = callbacks.onThumbnailClick),
            contentAlignment = Alignment.Center
        ) {
            if (shownBitmap != null) {
                Image(
                    bitmap = shownBitmap.asImageBitmap(),
                    contentDescription = "Buka Galeri",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (state.processingCount > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Tengah: Tombol shutter besar (±86dp)
        Box(
            modifier = Modifier
                .size(86.dp)
                .scale(shutterScale)
                .clip(CircleShape)
                .background(Color.White)
                .clickable(
                    interactionSource = shutterInteraction,
                    indication = null,
                    onClick = callbacks.onShutterClick
                ),
            contentAlignment = Alignment.Center
        ) {
            if (showVideoShutter) {
                Box(
                    modifier = Modifier
                        .size(recordDotSize)
                        .clip(RoundedCornerShape(recordDotRadius))
                        .background(OneUiRecordRed)
                )
            }
        }

        // Kanan: Di PRO toggle Foto/Video; di PHOTO/VIDEO tombol flip kamera
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(if (isProMode) Color.Transparent else buttonDarkBg)
                .border(
                    width = if (isProMode) 0.dp else 0.6.dp,
                    color = if (isProMode) Color.Transparent else Color.White.copy(alpha = 0.14f),
                    shape = CircleShape
                )
                .clickable(enabled = !state.isRecording) {
                    if (isProMode) {
                        callbacks.onToggleProSubMode()
                    } else {
                        flipTargetAngle += 180f
                        callbacks.onFlipCameraClick()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (isProMode) {
                AnimatedContent(
                    targetState = state.isProVideoMode,
                    transitionSpec = {
                        (fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.8f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.8f))
                    },
                    label = "proRightIcon"
                ) { isVideoSub ->
                    Icon(
                        imageVector = if (isVideoSub) OneUiIcons.PhotoCamera else OneUiIcons.VideoCamera,
                        contentDescription = if (isVideoSub) "Ubah ke Foto Pro" else "Ubah ke Video Pro",
                        tint = if (state.isRecording) Color.White.copy(alpha = 0.4f) else Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
            } else {
                Icon(
                    imageVector = OneUiIcons.FlipCamera,
                    contentDescription = "Ganti Kamera",
                    tint = if (state.isRecording) Color.White.copy(alpha = 0.4f) else Color.White,
                    modifier = Modifier
                        .size(28.dp)
                        .rotate(flipRotation)
                )
            }
        }
    }
}

/**
 * ModeSelector dengan 3 posisi tetap (tidak bergeser): "PHOTO   VIDEO   PRO".
 * Mendukung ketuk langsung maupun swipe horizontal untuk berpindah mode.
 */
@Composable
fun ModeSelector(
    activeMode: UiCameraMode,
    enabled: Boolean,
    onModeSelected: (UiCameraMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val modes = UiCameraMode.entries
    val activeIndex = modes.indexOf(activeMode).coerceAtLeast(0)
    val itemWidthDp = 88.dp

    var accumulatedDrag by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .height(40.dp)
            .pointerInput(activeIndex, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { accumulatedDrag = 0f },
                    onHorizontalDrag = { _, dragAmount ->
                        accumulatedDrag += dragAmount
                    },
                    onDragEnd = {
                        val threshold = 48f
                        when {
                            accumulatedDrag < -threshold && activeIndex < modes.lastIndex -> {
                                onModeSelected(modes[activeIndex + 1])
                            }
                            accumulatedDrag > threshold && activeIndex > 0 -> {
                                onModeSelected(modes[activeIndex - 1])
                            }
                        }
                        accumulatedDrag = 0f
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            modes.forEach { mode ->
                val isSelected = mode == activeMode
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) Color.White else OneUiInactiveText,
                    animationSpec = tween(180),
                    label = "modeTextColor"
                )
                Box(
                    modifier = Modifier
                        .width(itemWidthDp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onModeSelected(mode) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.label,
                        color = textColor,
                        fontSize = 12.5.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun RecordingTimerBadge(seconds: Long) {
    val mm = seconds / 60
    val ss = seconds % 60
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(OneUiRecordRed)
        )
        Text(
            text = String.format(java.util.Locale.US, "%02d:%02d", mm, ss),
            color = Color.White,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

// =====================================================================
// PANEL KONTROL PRO (WB · F · S · ISO · EV · LENS) + TICK SLIDER RULER
// =====================================================================

private fun formatProShutterLabel(ns: Long): String {
    if (ns >= 1_000_000_000L) {
        val sec = ns / 1_000_000_000f
        return String.format(java.util.Locale.US, "%.1f", sec).removeSuffix(".0") + '"'
    }
    val denom = (1_000_000_000.0 / ns.coerceAtLeast(1L)).roundToInt().coerceAtLeast(1)
    return "1/$denom"
}

private fun formatProEvLabel(index: Int, step: Float): String {
    val ev = index * step
    if (abs(ev) < 0.05f) return "0"
    val sign = if (ev > 0f) "+" else ""
    return String.format(java.util.Locale.US, "$sign%.1f", ev).replace(".0", "")
}

@Composable
fun ProControlPanel(
    state: CameraUiState,
    callbacks: CameraUiCallbacks,
    modifier: Modifier = Modifier
) {
    val activeTab = state.activeProTab

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(OneUiBlack)
    ) {
        // Baris slider / preset tepat di atas strip 6 kolom
        androidx.compose.animation.AnimatedVisibility(
            visible = activeTab != null,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(120))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xD9050507))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                when (activeTab) {
                    ProTab.WB -> ProWbControlRow(state = state, callbacks = callbacks)
                    ProTab.FOCUS -> ProFocusRulerRow(state = state, callbacks = callbacks)
                    ProTab.SHUTTER -> ProShutterRulerRow(state = state, callbacks = callbacks)
                    ProTab.ISO -> ProIsoRulerRow(state = state, callbacks = callbacks)
                    ProTab.EV -> ProEvRulerRow(state = state, callbacks = callbacks)
                    ProTab.LENS -> ProLensControlRow(state = state, callbacks = callbacks)
                    null -> Unit
                }
            }
        }

        // Garis tipis pemisah antara area ruler dan strip 6 parameter
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(Color.White.copy(alpha = 0.22f))
        )

        // Strip 6 kolom tetap: WB | F | S | ISO | EV | LENS
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val wbIcon = when (state.proWbPreset) {
                WbPreset.AUTO -> null
                WbPreset.INCANDESCENT -> OneUiIcons.WbBulb
                WbPreset.DAYLIGHT -> OneUiIcons.WbSun
                WbPreset.FLUORESCENT -> OneUiIcons.WbFluorescent
                WbPreset.CLOUDY -> OneUiIcons.WbCloud
                WbPreset.CUSTOM -> OneUiIcons.WbSliders
            }
            ProParamTabItem(
                title = "WB",
                valueText = if (state.proWbPreset == WbPreset.AUTO) "A" else null,
                valueIcon = wbIcon,
                selected = activeTab == ProTab.WB,
                onClick = {
                    callbacks.onSelectProTab(if (activeTab == ProTab.WB) null else ProTab.WB)
                },
                modifier = Modifier.weight(1f)
            )
            ProParamTabItem(
                title = "F",
                valueText = null,
                valueIcon = OneUiIcons.MacroFlower,
                selected = activeTab == ProTab.FOCUS,
                onClick = {
                    callbacks.onSelectProTab(if (activeTab == ProTab.FOCUS) null else ProTab.FOCUS)
                },
                modifier = Modifier.weight(1f)
            )
            ProParamTabItem(
                title = "S",
                valueText = if (state.proShutterAuto) "AUTO" else formatProShutterLabel(state.proShutterSpeedNs),
                selected = activeTab == ProTab.SHUTTER,
                onClick = {
                    callbacks.onSelectProTab(if (activeTab == ProTab.SHUTTER) null else ProTab.SHUTTER)
                },
                modifier = Modifier.weight(1f)
            )
            ProParamTabItem(
                title = "ISO",
                valueText = if (state.proIsoAuto) "AUTO" else state.proIsoValue.toString(),
                selected = activeTab == ProTab.ISO,
                onClick = {
                    callbacks.onSelectProTab(if (activeTab == ProTab.ISO) null else ProTab.ISO)
                },
                modifier = Modifier.weight(1f)
            )
            ProParamTabItem(
                title = "EV",
                valueText = formatProEvLabel(state.proEvIndex, state.proEvStep),
                selected = activeTab == ProTab.EV,
                onClick = {
                    callbacks.onSelectProTab(if (activeTab == ProTab.EV) null else ProTab.EV)
                },
                modifier = Modifier.weight(1f)
            )
            ProParamTabItem(
                title = "LENS",
                valueText = state.proActiveLensLabel,
                selected = activeTab == ProTab.LENS,
                onClick = {
                    callbacks.onSelectProTab(if (activeTab == ProTab.LENS) null else ProTab.LENS)
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ProParamTabItem(
    title: String,
    valueText: String?,
    valueIcon: ImageVector? = null,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeColor = if (selected) OneUiYellow else Color.White
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = title,
            color = activeColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            maxLines = 1
        )
        Box(
            modifier = Modifier.height(17.dp),
            contentAlignment = Alignment.Center
        ) {
            if (valueIcon != null) {
                Icon(
                    imageVector = valueIcon,
                    contentDescription = title,
                    tint = activeColor,
                    modifier = Modifier.size(16.dp)
                )
            } else if (valueText != null) {
                Text(
                    text = valueText,
                    color = activeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun ProAutoBadgeButton(
    isAuto: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(if (isAuto) OneUiYellow else Color.White)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "A",
            color = OneUiBlack,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun ProTickRuler(
    fraction: Float,
    tickCount: Int,
    majorStep: Int,
    centerHighlight: Boolean = false,
    onFractionChange: (Float) -> Unit,
    onDragActiveChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val clamped = fraction.coerceIn(0f, 1f)
    var widthPx by remember { mutableFloatStateOf(1f) }
    val haptics = LocalHapticFeedback.current
    var lastTickIdx by remember { mutableStateOf((clamped * tickCount).roundToInt()) }

    Box(
        modifier = modifier
            .height(26.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(tickCount) {
                detectHorizontalDragGestures(
                    onDragStart = { onDragActiveChange(true) },
                    onDragEnd = { onDragActiveChange(false) },
                    onDragCancel = { onDragActiveChange(false) }
                ) { change, _ ->
                    change.consume()
                    val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                    val tickIdx = (f * tickCount).roundToInt()
                    if (tickIdx != lastTickIdx) {
                        lastTickIdx = tickIdx
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onFractionChange(f)
                }
            }
            .pointerInput(tickCount) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onDragActiveChange(true)
                    try {
                        val f = (down.position.x / widthPx).coerceIn(0f, 1f)
                        lastTickIdx = (f * tickCount).roundToInt()
                        onFractionChange(f)
                        do {
                            val event = awaitPointerEvent()
                        } while (event.changes.any { it.pressed })
                    } finally {
                        onDragActiveChange(false)
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cy = size.height / 2f
            for (i in 0..tickCount) {
                val x = (i.toFloat() / tickCount.toFloat()) * size.width
                val isMajor = (i % majorStep == 0)
                val isCenter = centerHighlight && i == tickCount / 2
                val halfH = if (isCenter) 10.dp.toPx() else if (isMajor) 6.5.dp.toPx() else 4.dp.toPx()
                drawLine(
                    color = if (isCenter) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.88f),
                    start = Offset(x, cy - halfH),
                    end = Offset(x, cy + halfH),
                    strokeWidth = if (isMajor) 2.2.dp.toPx() else 1.4.dp.toPx()
                )
            }
            // Jarum indikator kuning statis/dinamis
            val indX = clamped * size.width
            drawLine(
                color = OneUiYellow,
                start = Offset(indX, cy - 11.dp.toPx()),
                end = Offset(indX, cy + 11.dp.toPx()),
                strokeWidth = 2.8.dp.toPx()
            )
        }
    }
}

@Composable
private fun ProEvRulerRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    val span = (state.proEvMax - state.proEvMin).coerceAtLeast(1)
    val fraction = ((state.proEvIndex - state.proEvMin).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    val labels = listOf("-4.0", "-2.0", "0", "+2.0", "+4.0")

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            labels.forEach { text ->
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        ProTickRuler(
            fraction = fraction,
            tickCount = 24,
            majorStep = 6,
            centerHighlight = true,
            onFractionChange = { f ->
                val idx = (state.proEvMin + f * span).roundToInt().coerceIn(state.proEvMin, state.proEvMax)
                callbacks.onProEvIndexChange(idx)
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ProIsoRulerRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    val minIso = state.proIsoMin.coerceAtLeast(50)
    val maxIso = state.proIsoMax.coerceAtLeast(minIso + 50)
    val logSpan = kotlin.math.ln(maxIso.toDouble() / minIso.toDouble()).coerceAtLeast(0.01)
    val curIso = state.proIsoValue.coerceIn(minIso, maxIso)
    val fraction = (kotlin.math.ln(curIso.toDouble() / minIso.toDouble()) / logSpan).toFloat().coerceIn(0f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ProAutoBadgeButton(
            isAuto = state.proIsoAuto,
            onClick = callbacks.onProIsoAutoToggle
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf("50", "250", "1250", "6400").forEach { lbl ->
                    Text(
                        text = lbl,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            ProTickRuler(
                fraction = if (state.proIsoAuto) 0f else fraction,
                tickCount = 24,
                majorStep = 8,
                onFractionChange = { f ->
                    val raw = (minIso * kotlin.math.exp(f * logSpan)).roundToInt()
                    val snapped = ((raw + 25) / 50 * 50).coerceIn(minIso, maxIso)
                    callbacks.onProIsoValueChange(snapped)
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ProShutterRulerRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    val minNs = state.proShutterMinNs.coerceAtLeast(100_000L)
    val maxNs = state.proShutterMaxNs.coerceAtLeast(minNs + 100_000L)
    val logSpan = kotlin.math.ln(maxNs.toDouble() / minNs.toDouble()).coerceAtLeast(0.01)
    val curNs = state.proShutterSpeedNs.coerceIn(minNs, maxNs)
    val fraction = (kotlin.math.ln(curNs.toDouble() / minNs.toDouble()) / logSpan).toFloat().coerceIn(0f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ProAutoBadgeButton(
            isAuto = state.proShutterAuto,
            onClick = callbacks.onProShutterAutoToggle
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf("1/4000", "1/800", "1/160", "1/30").forEach { lbl ->
                    Text(
                        text = lbl,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            ProTickRuler(
                fraction = if (state.proShutterAuto) 0f else fraction,
                tickCount = 24,
                majorStep = 8,
                onFractionChange = { f ->
                    val ns = (minNs * kotlin.math.exp(f * logSpan)).toLong().coerceIn(minNs, maxNs)
                    callbacks.onProShutterSpeedChange(ns)
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ProFocusRulerRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ProAutoBadgeButton(
            isAuto = state.proFocusAuto,
            onClick = callbacks.onProFocusAutoToggle
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = OneUiIcons.MacroFlower,
                    contentDescription = "Makro",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Icon(
                    imageVector = OneUiIcons.FocusMountain,
                    contentDescription = "Infinity",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
            ProTickRuler(
                fraction = if (state.proFocusAuto) 0f else state.proFocusFraction,
                tickCount = 32,
                majorStep = 32,
                onFractionChange = callbacks.onProFocusFractionChange,
                onDragActiveChange = callbacks.onProFocusDragActiveChange,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ProWbControlRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (state.proWbPreset == WbPreset.CUSTOM) {
            val kFraction = ((state.proWbKelvin - 2400).toFloat() / 5600f).coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "2400K", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
                    Text(
                        text = "${state.proWbKelvin}K",
                        color = OneUiYellow,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(text = "8000K", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
                }
                ProTickRuler(
                    fraction = kFraction,
                    tickCount = 28,
                    majorStep = 7,
                    onFractionChange = { f ->
                        val k = (2400 + (f * 5600f)).roundToInt()
                        val snapped = ((k + 50) / 100 * 100).coerceIn(2400, 8000)
                        callbacks.onProWbKelvinChange(snapped)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Auto A
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(if (state.proWbPreset == WbPreset.AUTO) OneUiYellow else Color.White)
                    .clickable { callbacks.onProWbPresetSelected(WbPreset.AUTO) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "A",
                    color = OneUiBlack,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            // 2..6 WB preset icons
            listOf(
                WbPreset.INCANDESCENT to OneUiIcons.WbBulb,
                WbPreset.DAYLIGHT to OneUiIcons.WbSun,
                WbPreset.FLUORESCENT to OneUiIcons.WbFluorescent,
                WbPreset.CLOUDY to OneUiIcons.WbCloud,
                WbPreset.CUSTOM to OneUiIcons.WbSliders
            ).forEach { (preset, icon) ->
                val isSel = state.proWbPreset == preset
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable { callbacks.onProWbPresetSelected(preset) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = preset.label,
                        tint = if (isSel) OneUiYellow else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ProLensControlRow(
    state: CameraUiState,
    callbacks: CameraUiCallbacks
) {
    val activeIdx = remember(state.zoomLevel, state.zoomPresets) {
        state.zoomPresets.indices.minByOrNull { abs(state.zoomPresets[it].ratio - state.zoomLevel) } ?: 0
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        state.zoomPresets.forEachIndexed { idx, preset ->
            val lensName = when {
                preset.ratio < 0.9f -> "UW"
                preset.ratio <= 1.2f -> "WIDE"
                else -> "TELE ${preset.numberLabel}×"
            }
            val selected = idx == activeIdx
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) OneUiYellow.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { callbacks.onZoomSelected(preset.ratio) }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = lensName,
                    color = if (selected) OneUiYellow else Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = preset.activeLabel,
                    color = if (selected) OneUiYellow.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.65f),
                    fontSize = 10.sp
                )
            }
        }
    }
}
