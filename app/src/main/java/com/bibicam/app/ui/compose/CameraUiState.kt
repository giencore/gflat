package com.bibicam.app.ui.compose

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable

enum class UiCameraMode(val label: String) {
    PHOTO("PHOTO"),
    VIDEO("VIDEO"),
    PRO("PRO")
}

enum class UiFlashMode {
    OFF, ON, AUTO
}

enum class UiAspectRatio(val label: String, val widthRatio: Float, val heightRatio: Float) {
    RATIO_3_4("3:4", 3f, 4f),
    RATIO_9_16("9:16", 9f, 16f),
    RATIO_1_1("1:1", 1f, 1f),
    RATIO_16_9("16:9", 16f, 9f),
    FULL("Full", 9f, 20f);

    companion object {
        val PHOTO_OPTIONS = listOf(RATIO_3_4, RATIO_9_16, RATIO_1_1, FULL)
        val VIDEO_OPTIONS = listOf(RATIO_9_16, RATIO_16_9, RATIO_1_1, FULL)
    }
}

@Immutable
data class UiZoomPreset(
    val ratio: Float,
    val numberLabel: String,
    val activeLabel: String
) {
    companion object {
        val DEFAULT_PRESETS = listOf(
            UiZoomPreset(0.5f, ".5", ".5×"),
            UiZoomPreset(1.0f, "1", "1×"),
            UiZoomPreset(2.0f, "2", "2×"),
            UiZoomPreset(3.0f, "3", "3×")
        )

        fun formatRatio(ratio: Float): String {
            return if (ratio < 1f) {
                val tenths = kotlin.math.round(ratio * 10f).toInt()
                if (tenths == 10) "1" else ".$tenths"
            } else {
                val rounded = kotlin.math.round(ratio * 10f) / 10f
                if (rounded == rounded.toInt().toFloat()) {
                    rounded.toInt().toString()
                } else {
                    String.format(java.util.Locale.US, "%.1f", rounded)
                }
            }
        }
    }
}

@Immutable
data class VideoQualityOption(
    val resolutionLabel: String,
    val height: Int,
    val fps: Int
) {
    val badgeTop: String get() = resolutionLabel
    val badgeBottom: String get() = fps.toString()

    companion object {
        val DEFAULT_OPTIONS = listOf(
            VideoQualityOption("FHD", 1080, 30),
            VideoQualityOption("FHD", 1080, 60),
            VideoQualityOption("UHD", 2160, 30),
            VideoQualityOption("UHD", 2160, 60)
        )
    }
}

@Immutable
data class TapFocusPoint(
    val xFraction: Float,
    val yFraction: Float,
    val token: Long,
    val isLocked: Boolean = false
)

enum class ProTab {
    WB, FOCUS, SHUTTER, ISO, EV, LENS
}

enum class WbPreset(val label: String, val kelvin: Int) {
    AUTO("A", 5500),
    INCANDESCENT("Bulb", 2800),
    DAYLIGHT("Sun", 5500),
    FLUORESCENT("Fluo", 4000),
    CLOUDY("Cloud", 6500),
    CUSTOM("K", 5500)
}

/**
 * State tunggal (single source of truth) untuk UI kamera Samsung One UI berbasis Compose.
 * Terpisah sepenuhnya dari logika Camera2 sehingga mudah dihubungkan ke ViewModel / CameraController.
 */
@Immutable
data class CameraUiState(
    val mode: UiCameraMode = UiCameraMode.PHOTO,
    val flashMode: UiFlashMode = UiFlashMode.OFF,
    val aspectRatio: UiAspectRatio = UiAspectRatio.RATIO_3_4,
    val zoomLevel: Float = 1.0f,
    val targetZoomLevel: Float = 1.0f,
    val isZoomAnimating: Boolean = false,
    val minZoom: Float = 0.5f,
    val maxZoom: Float = 10.0f,
    val zoomPresets: List<UiZoomPreset> = UiZoomPreset.DEFAULT_PRESETS,
    val isQuickSettingsOpen: Boolean = false,
    val isRatioSelectorOpen: Boolean = false,
    val isTimerSelectorOpen: Boolean = false,
    val isVideoQualityOpen: Boolean = false,
    val timerSeconds: Int = 0,
    val videoResolution: String = "UHD",
    val videoFps: Int = 30,
    val availableVideoQualities: List<VideoQualityOption> = VideoQualityOption.DEFAULT_OPTIONS,
    val isRecording: Boolean = false,
    val recordingSeconds: Long = 0L,
    val gridEnabled: Boolean = true,
    val isLowLight: Boolean = false,
    val isNightModeActive: Boolean = false,
    val isMotionPhotoEnabled: Boolean = false,
    val isFilterActive: Boolean = false,
    val isAutoFramingEnabled: Boolean = false,
    val isStabilizationEnabled: Boolean = true,
    val isFlatFieldEnabled: Boolean = true,
    val isFocusPeakingEnabled: Boolean = false,
    val focusPeakingColor: String = "RED",
    val focusPeakingLevel: String = "MEDIUM",
    val focusPeakingManualOnly: Boolean = false,
    val isFocusPeakingPanelOpen: Boolean = false,
    val isFocusSliderDragging: Boolean = false,
    val focusPeakingEffectiveOpacity: Float = 0f,
    val isFocusTrackingEnabled: Boolean = false,
    // State Bokeh Optik (Creamy, Dreamy, Swirly, Bubble, Hexagon, Anamorphic)
    val bokehStyle: String = "OFF",
    val bokehIntensity: Float = 0.65f,
    val bokehFocusRadius: Float = 0.28f,
    val bokehFocusX: Float = 0.5f,
    val bokehFocusY: Float = 0.5f,
    val isBokehPanelOpen: Boolean = false,
    val isRotaryDialOpen: Boolean = false,
    val quickSettingsInteractionTick: Long = 0L,
    val lastThumbnailUri: Uri? = null,
    val lastThumbnailBitmap: Bitmap? = null,
    val processingCount: Int = 0,
    val tapFocusPoint: TapFocusPoint? = null,
    val isAeAfLocked: Boolean = false,
    val timerCountdownSeconds: Int = 0,
    val showShutterFlash: Boolean = false,
    val supportsConcurrentSnapshot: Boolean = false,
    val isProModeActive: Boolean = false,
    val isProVideoMode: Boolean = true,
    // State Panel PRO (WB, F, S, ISO, EV, LENS)
    val activeProTab: ProTab? = ProTab.EV,
    val proSupportsManualSensor: Boolean = true,
    val proSupportsManualFocus: Boolean = true,
    val proSupportsManualWb: Boolean = true,
    val proIsoAuto: Boolean = true,
    val proIsoValue: Int = 200,
    val proIsoMin: Int = 50,
    val proIsoMax: Int = 6400,
    val proShutterAuto: Boolean = true,
    val proShutterSpeedNs: Long = 1_000_000_000L / 125L,
    val proShutterMinNs: Long = 250_000L,      // 1/4000s
    val proShutterMaxNs: Long = 33_333_333L,   // 1/30s
    val proFocusAuto: Boolean = true,
    val proFocusFraction: Float = 1f,          // 0f = dekat (macro), 1f = jauh (infinity)
    val proWbPreset: WbPreset = WbPreset.AUTO,
    val proWbKelvin: Int = 5500,
    val proEvIndex: Int = 0,
    val proEvMin: Int = -12,
    val proEvMax: Int = 12,
    val proEvStep: Float = 1f / 3f,
    val proActiveLensLabel: String = "WIDE"
)

/**
 * Callback event dari lapisan Compose ke ViewModel / CameraFragment / CameraController.
 */
data class CameraUiCallbacks(
    val onModeSelected: (UiCameraMode) -> Unit = {},
    val onFlashCycle: () -> Unit = {},
    val onTimerCycle: () -> Unit = {},
    val onToggleTimerSelector: (Boolean) -> Unit = {},
    val onTimerSelected: (Int) -> Unit = {},
    val onToggleQuickSettings: (Boolean) -> Unit = {},
    val onToggleRatioSelector: (Boolean) -> Unit = {},
    val onToggleVideoQualitySelector: (Boolean) -> Unit = {},
    val onAspectRatioSelected: (UiAspectRatio) -> Unit = {},
    val onVideoQualitySelected: (VideoQualityOption) -> Unit = {},
    val onZoomSelected: (Float) -> Unit = {},
    val onPinchZoomChange: (Float) -> Unit = {},
    val onTapFocus: (xFraction: Float, yFraction: Float) -> Unit = { _, _ -> },
    val onLongPressAeAfLock: (xFraction: Float, yFraction: Float) -> Unit = { _, _ -> },
    val onUnlockAeAf: () -> Unit = {},
    val onExposureIndexChange: (Int) -> Unit = {},
    val onShutterClick: () -> Unit = {},
    val onConcurrentSnapshotClick: () -> Unit = {},
    val onFlipCameraClick: () -> Unit = {},
    val onThumbnailClick: () -> Unit = {},
    val onOpenSettingsClick: () -> Unit = {},
    val onToggleMotionPhoto: () -> Unit = {},
    val onToggleFilter: () -> Unit = {},
    val onToggleAutoFraming: () -> Unit = {},
    val onToggleStabilization: () -> Unit = {},
    val onToggleFocusPeaking: () -> Unit = {},
    val onToggleFocusPeakingPanel: (Boolean) -> Unit = {},
    val onFocusPeakingColorSelected: (String) -> Unit = {},
    val onFocusPeakingLevelSelected: (String) -> Unit = {},
    val onFocusPeakingManualOnlyChanged: (Boolean) -> Unit = {},
    val onProFocusDragActiveChange: (Boolean) -> Unit = {},
    val onFocusPeakingOpacityChanged: (Float) -> Unit = {},
    val onToggleFocusTracking: () -> Unit = {},
    // Callback Bokeh Optik
    val onToggleBokehPanel: (Boolean) -> Unit = {},
    val onBokehStyleSelected: (String) -> Unit = {},
    val onBokehIntensityChange: (Float) -> Unit = {},
    val onBokehFocusRadiusChange: (Float) -> Unit = {},
    val onBokehCenterReset: () -> Unit = {},
    val onToggleNightMode: () -> Unit = {},
    val onToggleFlatField: () -> Unit = {},
    val onOpenFlatFieldLab: () -> Unit = {},
    val onToggleProMode: () -> Unit = {},
    val onToggleProSubMode: () -> Unit = {},
    val onToggleRotaryDial: () -> Unit = {},
    val onOpenRotaryDialWithZoom: (Float) -> Unit = {},
    val onQuickSettingsInteract: () -> Unit = {},
    // Callback Kontrol PRO
    val onSelectProTab: (ProTab?) -> Unit = {},
    val onProWbPresetSelected: (WbPreset) -> Unit = {},
    val onProWbKelvinChange: (Int) -> Unit = {},
    val onProFocusAutoToggle: () -> Unit = {},
    val onProFocusFractionChange: (Float) -> Unit = {},
    val onProShutterAutoToggle: () -> Unit = {},
    val onProShutterSpeedChange: (Long) -> Unit = {},
    val onProIsoAutoToggle: () -> Unit = {},
    val onProIsoValueChange: (Int) -> Unit = {},
    val onProEvIndexChange: (Int) -> Unit = {}
)
