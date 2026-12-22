package com.bibicam.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.LayoutInflater
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bibicam.app.BibiCamApp
import com.bibicam.app.MainActivity
import com.bibicam.app.camera.AspectRatioOption
import com.bibicam.app.camera.CameraController
import com.bibicam.app.camera.CameraControllerListener
import com.bibicam.app.camera.CameraDescriptor
import com.bibicam.app.camera.CameraMode
import com.bibicam.app.camera.FlashMode
import com.bibicam.app.camera.OrientationHelper
import com.bibicam.app.camera.ProCapabilities
import com.bibicam.app.processing.BokehConfig
import com.bibicam.app.processing.BokehStyle
import com.bibicam.app.processing.FlatFieldProfile
import com.bibicam.app.processing.FocusPeakingGlView
import com.bibicam.app.ui.compose.CameraScreen
import com.bibicam.app.ui.compose.CameraUiCallbacks
import com.bibicam.app.ui.compose.CameraUiState
import com.bibicam.app.ui.compose.ProTab
import com.bibicam.app.ui.compose.TapFocusPoint
import com.bibicam.app.ui.compose.UiAspectRatio
import com.bibicam.app.ui.compose.UiCameraMode
import com.bibicam.app.ui.compose.UiFlashMode
import com.bibicam.app.ui.compose.UiZoomPreset
import com.bibicam.app.ui.compose.VideoQualityOption
import com.bibicam.app.ui.compose.WbPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host Fragment tipis yang menghubungkan mesin Camera2 ([CameraController])
 * dengan lapisan UI Jetpack Compose Material3 ([CameraScreen]) bergaya Samsung One UI.
 *
 * Seluruh logika preview / capture / record / Flat Field / Focus Peaking / Denoise
 * tetap berada di CameraController dan terhubung hanya lewat [uiState] + [uiCallbacks].
 */
class CameraFragment : Fragment(), CameraControllerListener, FlatFieldDialogFragment.HostCallback {

    private lateinit var orientationHelper: OrientationHelper
    private lateinit var controller: CameraController

    private var glPreviewView: FocusPeakingGlView? = null
    private var focusOverlay: FocusOverlayView? = null
    private var histogramView: HistogramView? = null
    private var freezeFrameView: ImageView? = null
    private var rotaryDialView: RotaryZoomDialView? = null

    private var currentFacing = CameraCharacteristics.LENS_FACING_BACK
    private var lastSavedUri: Uri? = null
    private var isCoveredByOverlay = false
    private var isRecording = false
    private var timerJob: Job? = null
    private var recordingClockJob: Job? = null
    private var recordingStartMs = 0L
    private var focusTokenSeq = 0L
    private var activeProCaps: ProCapabilities? = null

    private val uiState = MutableStateFlow(CameraUiState())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val cameraGranted = grants[Manifest.permission.CAMERA] == true || hasCameraPermission()
        if (cameraGranted) {
            openCameraIfReady()
        } else {
            Toast.makeText(
                requireContext(),
                "Izin kamera diperlukan agar BibiCam dapat digunakan.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val app = requireActivity().application as BibiCamApp

        orientationHelper = OrientationHelper(requireContext()) { _, _ ->
            // Orientasi JPEG tetap diperbarui otomatis oleh CameraController
        }

        controller = CameraController(
            context = requireContext(),
            settings = app.settings,
            flatFieldRepo = app.flatFieldRepository,
            mediaRepo = app.mediaRepository,
            orientationHelper = orientationHelper,
            listener = this
        )
        controller.currentFlash = FlashMode.OFF
        controller.flatFieldEnabled = app.settings.flatFieldEnabled
        controller.bokehConfig = BokehConfig(
            style = BokehStyle.fromStored(app.settings.bokehStyle),
            intensity = app.settings.bokehIntensity,
            focusRadius = app.settings.bokehFocusRadius
        )
        controller.proState = controller.proState.copy(saveRawDng = app.settings.saveRawDng)
        controller.displayRotationDegrees = OrientationHelper.surfaceRotationToDegrees(getDisplayRotation())

        syncInitialUiState(app)

        val callbacks = buildUiCallbacks(app)

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val state by uiState.collectAsState()
                CameraScreen(
                    state = state,
                    callbacks = callbacks,
                    previewContent = {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                FrameLayout(ctx).apply {
                                    val glView = FocusPeakingGlView(ctx).also { view ->
                                        glPreviewView = view
                                        view.surfaceCallback = glSurfaceCallback
                                        view.setFlatFieldEnabled(app.settings.flatFieldEnabled)
                                        view.setFlatFieldProfile(resolveActiveFlatFieldProfile(app))
                                        view.updatePeakingParams(
                                            enabled = app.settings.focusPeakingEnabled,
                                            opacity = uiState.value.focusPeakingEffectiveOpacity,
                                            colorArgb = app.settings.focusPeakingColorArgb,
                                            level = app.settings.focusPeakingLevelInt
                                        )
                                        view.updateBokehParams(controller.bokehConfig)
                                    }
                                    val ivFreeze = ImageView(ctx).also { img ->
                                        freezeFrameView = img
                                        img.scaleType = ImageView.ScaleType.CENTER_CROP
                                        img.visibility = View.GONE
                                    }
                                    addView(
                                        glView,
                                        FrameLayout.LayoutParams(
                                            FrameLayout.LayoutParams.MATCH_PARENT,
                                            FrameLayout.LayoutParams.MATCH_PARENT
                                        )
                                    )
                                    addView(
                                        ivFreeze,
                                        FrameLayout.LayoutParams(
                                            FrameLayout.LayoutParams.MATCH_PARENT,
                                            FrameLayout.LayoutParams.MATCH_PARENT
                                        )
                                    )
                                }
                            },
                            update = { _ ->
                                val glView = glPreviewView ?: return@AndroidView
                                glView.setFlatFieldEnabled(state.isFlatFieldEnabled)
                                glView.updatePeakingParams(
                                    enabled = state.isFocusPeakingEnabled,
                                    opacity = state.focusPeakingEffectiveOpacity,
                                    colorArgb = app.settings.focusPeakingColorArgb,
                                    level = app.settings.focusPeakingLevelInt
                                )
                                glView.updateBokehParams(
                                    BokehConfig(
                                        style = BokehStyle.fromStored(state.bokehStyle),
                                        intensity = state.bokehIntensity,
                                        focusRadius = state.bokehFocusRadius,
                                        focusX = state.bokehFocusX,
                                        focusY = state.bokehFocusY
                                    )
                                )
                                glView.updatePreviewGeometry(
                                    bufferWidth = controller.previewSize.width,
                                    bufferHeight = controller.previewSize.height,
                                    displayRotationDegrees = controller.displayRotationDegrees
                                )
                            }
                        )
                    },
                    overlayContent = {
                        Box(modifier = Modifier.fillMaxSize()) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    FocusOverlayView(ctx).also { view ->
                                        focusOverlay = view
                                        // Grid 1dp dirender langsung oleh Compose agar tidak double
                                        view.showGrid = false
                                    }
                                }
                            )
                            if (app.settings.histogramEnabled) {
                                AndroidView(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(12.dp)
                                        .size(width = 112.dp, height = 56.dp),
                                    factory = { ctx ->
                                        HistogramView(ctx).also { view ->
                                            histogramView = view
                                        }
                                    }
                                )
                            }
                        }
                    },
                    rotaryDialContent = {
                        val isFullOverlay = state.mode == UiCameraMode.VIDEO ||
                            state.aspectRatio == UiAspectRatio.RATIO_9_16 ||
                            state.aspectRatio == UiAspectRatio.FULL
                        AndroidView(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp),
                            factory = { ctx ->
                                RotaryZoomDialView(ctx).also { dial ->
                                    rotaryDialView = dial
                                    dial.visibility = View.GONE
                                    dial.alpha = 0f
                                    dial.setSeamlessScrimMode(isFullOverlay)
                                    controller.activeDescriptor?.let { desc ->
                                        dial.configure(
                                            desc.minZoom,
                                            desc.maxZoom,
                                            desc.zoomPresets,
                                            controller.currentZoom
                                        )
                                    }
                                    dial.onZoomChanged = { ratio ->
                                        controller.setZoom(ratio)
                                        uiState.update {
                                            it.copy(
                                                zoomLevel = controller.currentZoom,
                                                targetZoomLevel = controller.currentZoom,
                                                isZoomAnimating = false,
                                                proActiveLensLabel = resolveLensLabel(controller.currentZoom)
                                            )
                                        }
                                    }
                                    dial.onVisibilityAutoChanged = { visible ->
                                        uiState.update { it.copy(isRotaryDialOpen = visible) }
                                    }
                                }
                            },
                            update = { dial ->
                                dial.setSeamlessScrimMode(isFullOverlay)
                            }
                        )
                    }
                )
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        refreshLatestThumbnail()
        requestNeededPermissions()
    }

    private fun syncInitialUiState(app: BibiCamApp) {
        val initialRatio = when (app.settings.aspectRatio) {
            AspectRatioOption.RATIO_4_3 -> UiAspectRatio.RATIO_3_4
            AspectRatioOption.RATIO_16_9 -> UiAspectRatio.RATIO_9_16
            AspectRatioOption.RATIO_1_1 -> UiAspectRatio.RATIO_1_1
            AspectRatioOption.MAX_SENSOR -> UiAspectRatio.FULL
        }
        val resLabel = if (app.settings.videoResolutionHeight >= 2160) "UHD" else "FHD"
        val fps = if (app.settings.videoFps >= 60) 60 else 30
        uiState.update {
            it.copy(
                mode = UiCameraMode.PHOTO,
                flashMode = UiFlashMode.OFF,
                aspectRatio = initialRatio,
                timerSeconds = app.settings.timerSeconds,
                videoResolution = resLabel,
                videoFps = fps,
                gridEnabled = app.settings.gridEnabled,
                isStabilizationEnabled = app.settings.videoStabilization,
                isFlatFieldEnabled = app.settings.flatFieldEnabled,
                isFocusPeakingEnabled = app.settings.focusPeakingEnabled,
                focusPeakingColor = app.settings.focusPeakingColorName,
                focusPeakingLevel = app.settings.focusPeakingLevel,
                focusPeakingManualOnly = app.settings.focusPeakingManualOnly,
                bokehStyle = app.settings.bokehStyle,
                bokehIntensity = app.settings.bokehIntensity,
                bokehFocusRadius = app.settings.bokehFocusRadius
            )
        }
    }

    private fun buildUiCallbacks(app: BibiCamApp): CameraUiCallbacks {
        return CameraUiCallbacks(
            onModeSelected = { newMode ->
                if (isRecording) return@CameraUiCallbacks
                val prev = uiState.value.mode
                if (prev == newMode) return@CameraUiCallbacks

                val mappedCameraMode = when (newMode) {
                    UiCameraMode.VIDEO -> CameraMode.VIDEO
                    UiCameraMode.PRO -> CameraMode.PRO
                    UiCameraMode.PHOTO -> CameraMode.PHOTO
                }
                val modeDefaultRatio = if (newMode == UiCameraMode.VIDEO) {
                    UiAspectRatio.RATIO_9_16
                } else {
                    when (app.settings.aspectRatio) {
                        AspectRatioOption.RATIO_4_3 -> UiAspectRatio.RATIO_3_4
                        AspectRatioOption.RATIO_16_9 -> UiAspectRatio.RATIO_9_16
                        AspectRatioOption.RATIO_1_1 -> UiAspectRatio.RATIO_1_1
                        AspectRatioOption.MAX_SENSOR -> UiAspectRatio.FULL
                    }
                }
                uiState.update {
                    it.copy(
                        mode = newMode,
                        isProModeActive = newMode == UiCameraMode.PRO,
                        aspectRatio = modeDefaultRatio,
                        isQuickSettingsOpen = false,
                        isRatioSelectorOpen = false,
                        isTimerSelectorOpen = false,
                        isVideoQualityOpen = false,
                        isBokehPanelOpen = false,
                        isAeAfLocked = false,
                        tapFocusPoint = null,
                        isZoomAnimating = false,
                        targetZoomLevel = controller.currentZoom
                    )
                }
                controller.cancelZoomAnimation()
                controller.unlockAeAf()
                if (controller.currentMode != mappedCameraMode) {
                    controller.currentMode = mappedCameraMode
                    showFreezeFrameCover()
                    glPreviewView?.getCameraInputSurfaceTexture()?.let { controller.recreateSession(it) }
                }
            },
            onFlashCycle = {
                val next = when (uiState.value.flashMode) {
                    UiFlashMode.OFF -> UiFlashMode.ON
                    UiFlashMode.ON -> UiFlashMode.AUTO
                    UiFlashMode.AUTO -> UiFlashMode.OFF
                }
                controller.currentFlash = when (next) {
                    UiFlashMode.OFF -> FlashMode.OFF
                    UiFlashMode.ON -> FlashMode.ON
                    UiFlashMode.AUTO -> FlashMode.AUTO
                }
                uiState.update { it.copy(flashMode = next) }
                controller.applyAllRequestParameters()
            },
            onTimerCycle = {
                val next = when (app.settings.timerSeconds) {
                    0 -> 2
                    2 -> 5
                    5 -> 10
                    else -> 0
                }
                app.settings.timerSeconds = next
                uiState.update { it.copy(timerSeconds = next) }
            },
            onToggleTimerSelector = { open ->
                if (open) rotaryDialView?.hideAnimated()
                uiState.update {
                    it.copy(
                        isTimerSelectorOpen = open,
                        isRatioSelectorOpen = false,
                        isVideoQualityOpen = false,
                        quickSettingsInteractionTick = if (open) it.quickSettingsInteractionTick + 1L else it.quickSettingsInteractionTick
                    )
                }
            },
            onTimerSelected = { seconds ->
                app.settings.timerSeconds = seconds
                uiState.update {
                    it.copy(
                        timerSeconds = seconds,
                        isTimerSelectorOpen = false,
                        isQuickSettingsOpen = false
                    )
                }
            },
            onToggleQuickSettings = { open ->
                if (open) rotaryDialView?.hideAnimated()
                uiState.update {
                    it.copy(
                        isQuickSettingsOpen = open,
                        isRatioSelectorOpen = false,
                        isTimerSelectorOpen = false,
                        isVideoQualityOpen = false,
                        isBokehPanelOpen = if (!open) false else it.isBokehPanelOpen,
                        quickSettingsInteractionTick = if (open) it.quickSettingsInteractionTick + 1L else it.quickSettingsInteractionTick
                    )
                }
            },
            onToggleRatioSelector = { open ->
                if (open) rotaryDialView?.hideAnimated()
                uiState.update {
                    it.copy(
                        isRatioSelectorOpen = open,
                        isTimerSelectorOpen = false,
                        isVideoQualityOpen = false,
                        quickSettingsInteractionTick = if (open) it.quickSettingsInteractionTick + 1L else it.quickSettingsInteractionTick
                    )
                }
            },
            onToggleVideoQualitySelector = { open ->
                if (open) rotaryDialView?.hideAnimated()
                uiState.update {
                    it.copy(
                        isVideoQualityOpen = open,
                        isRatioSelectorOpen = false,
                        isTimerSelectorOpen = false,
                        quickSettingsInteractionTick = if (open) it.quickSettingsInteractionTick + 1L else it.quickSettingsInteractionTick
                    )
                }
            },
            onAspectRatioSelected = { chosen ->
                val engineRatio = when (chosen) {
                    UiAspectRatio.RATIO_3_4 -> AspectRatioOption.RATIO_4_3
                    UiAspectRatio.RATIO_9_16, UiAspectRatio.RATIO_16_9 -> AspectRatioOption.RATIO_16_9
                    UiAspectRatio.RATIO_1_1 -> AspectRatioOption.RATIO_1_1
                    UiAspectRatio.FULL -> AspectRatioOption.MAX_SENSOR
                }
                if (uiState.value.mode != UiCameraMode.VIDEO) {
                    app.settings.aspectRatio = engineRatio
                }
                uiState.update {
                    it.copy(
                        aspectRatio = chosen,
                        isRatioSelectorOpen = false
                    )
                }
                showFreezeFrameCover()
                glPreviewView?.getCameraInputSurfaceTexture()?.let { controller.recreateSession(it) }
            },
            onVideoQualitySelected = { option ->
                app.settings.videoResolutionHeight = option.height
                app.settings.videoFps = option.fps
                uiState.update {
                    it.copy(
                        videoResolution = option.resolutionLabel,
                        videoFps = option.fps,
                        isVideoQualityOpen = false
                    )
                }
                if (controller.currentMode == CameraMode.VIDEO) {
                    showFreezeFrameCover()
                    glPreviewView?.getCameraInputSurfaceTexture()?.let { controller.recreateSession(it) }
                }
            },
            onZoomSelected = { ratio ->
                val isVideoZoom = uiState.value.mode == UiCameraMode.VIDEO ||
                    (uiState.value.mode == UiCameraMode.PRO && uiState.value.isProVideoMode)
                if (isVideoZoom) {
                    val target = controller.activeDescriptor?.let {
                        ratio.coerceIn(it.minZoom, it.maxZoom)
                    } ?: ratio
                    uiState.update {
                        it.copy(
                            targetZoomLevel = target,
                            isZoomAnimating = true
                        )
                    }
                    controller.animateZoomTo(
                        targetRatio = target,
                        onProgress = { steppedZoom ->
                            activity?.runOnUiThread {
                                if (!isAdded) return@runOnUiThread
                                uiState.update {
                                    it.copy(
                                        zoomLevel = steppedZoom,
                                        proActiveLensLabel = resolveLensLabel(steppedZoom)
                                    )
                                }
                                rotaryDialView?.setZoomExternal(steppedZoom, showDial = false)
                            }
                        },
                        onComplete = { finalZoom ->
                            activity?.runOnUiThread {
                                if (!isAdded) return@runOnUiThread
                                uiState.update {
                                    it.copy(
                                        zoomLevel = finalZoom,
                                        targetZoomLevel = finalZoom,
                                        isZoomAnimating = false,
                                        proActiveLensLabel = resolveLensLabel(finalZoom)
                                    )
                                }
                                rotaryDialView?.setZoomExternal(finalZoom, showDial = false)
                            }
                        }
                    )
                } else {
                    controller.setZoom(ratio)
                    uiState.update {
                        it.copy(
                            zoomLevel = controller.currentZoom,
                            targetZoomLevel = controller.currentZoom,
                            isZoomAnimating = false,
                            proActiveLensLabel = resolveLensLabel(controller.currentZoom)
                        )
                    }
                    rotaryDialView?.setZoomExternal(controller.currentZoom, showDial = false)
                }
            },
            onPinchZoomChange = { ratio ->
                controller.setZoom(ratio)
                uiState.update {
                    it.copy(
                        zoomLevel = controller.currentZoom,
                        targetZoomLevel = controller.currentZoom,
                        isZoomAnimating = false,
                        proActiveLensLabel = resolveLensLabel(controller.currentZoom)
                    )
                }
                rotaryDialView?.setZoomExternal(controller.currentZoom, showDial = true)
            },
            onTapFocus = { xFraction, yFraction ->
                focusTokenSeq++
                val nextBokeh = controller.bokehConfig.copy(focusX = xFraction, focusY = yFraction)
                controller.bokehConfig = nextBokeh
                glPreviewView?.updateBokehParams(nextBokeh)
                uiState.update {
                    it.copy(
                        isAeAfLocked = false,
                        tapFocusPoint = TapFocusPoint(xFraction, yFraction, focusTokenSeq, isLocked = false),
                        bokehFocusX = xFraction,
                        bokehFocusY = yFraction
                    )
                }
                controller.triggerTapFocusAndExpose(xFraction, yFraction)
            },
            onLongPressAeAfLock = { xFraction, yFraction ->
                focusTokenSeq++
                controller.lockAeAf(xFraction, yFraction)
                uiState.update {
                    it.copy(
                        isAeAfLocked = true,
                        tapFocusPoint = TapFocusPoint(xFraction, yFraction, focusTokenSeq, isLocked = true)
                    )
                }
                Toast.makeText(requireContext(), "AE/AF terkunci", Toast.LENGTH_SHORT).show()
            },
            onUnlockAeAf = {
                controller.unlockAeAf()
                uiState.update {
                    it.copy(
                        isAeAfLocked = false,
                        tapFocusPoint = null
                    )
                }
            },
            onExposureIndexChange = { evIdx ->
                val clamped = controller.setExposureCompensationIndex(evIdx)
                uiState.update { it.copy(proEvIndex = clamped) }
            },
            onShutterClick = {
                (activity as? MainActivity)?.resetScreenIdleTimer()
                val shouldRecordVideo = uiState.value.mode == UiCameraMode.VIDEO ||
                    (uiState.value.mode == UiCameraMode.PRO && uiState.value.isProVideoMode)
                if (shouldRecordVideo) {
                    val st = glPreviewView?.getCameraInputSurfaceTexture() ?: return@CameraUiCallbacks
                    if (isRecording) {
                        controller.stopVideoRecording(st)
                    } else {
                        val hasAudio = ContextCompat.checkSelfPermission(
                            requireContext(), Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        controller.startVideoRecording(st, hasAudio)
                    }
                } else {
                    triggerShutterWithOptionalTimer(app.settings.timerSeconds)
                }
            },
            onConcurrentSnapshotClick = {
                if (isRecording) {
                    flashShutterFeedback()
                    controller.takePhoto()
                }
            },
            onFlipCameraClick = {
                if (isRecording) return@CameraUiCallbacks
                showFreezeFrameCover()
                currentFacing = if (currentFacing == CameraCharacteristics.LENS_FACING_BACK) {
                    CameraCharacteristics.LENS_FACING_FRONT
                } else {
                    CameraCharacteristics.LENS_FACING_BACK
                }
                uiState.update {
                    it.copy(
                        isAeAfLocked = false,
                        tapFocusPoint = null,
                        isZoomAnimating = false
                    )
                }
                controller.cancelZoomAnimation()
                controller.closeCamera()
                openCameraIfReady()
            },
            onThumbnailClick = {
                (activity as? MainActivity)?.openViewer(lastSavedUri?.toString())
            },
            onOpenSettingsClick = {
                (activity as? MainActivity)?.openSettings()
            },
            onToggleMotionPhoto = {
                uiState.update { it.copy(isMotionPhotoEnabled = !it.isMotionPhotoEnabled) }
            },
            onToggleFilter = {
                uiState.update { it.copy(isFilterActive = !it.isFilterActive) }
            },
            onToggleAutoFraming = {
                val next = !uiState.value.isAutoFramingEnabled
                controller.autoFramingEnabled = next
                if (!next) {
                    controller.resetAutoFramingState()
                }
                uiState.update { it.copy(isAutoFramingEnabled = next) }
                controller.applyAllRequestParameters()
                Toast.makeText(
                    requireContext(),
                    if (next) "Auto Framing aktif (pelacakan subjek)" else "Auto Framing nonaktif",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onToggleStabilization = {
                val next = !app.settings.videoStabilization
                app.settings.videoStabilization = next
                uiState.update { it.copy(isStabilizationEnabled = next) }
                controller.applyAllRequestParameters()
            },
            onToggleFocusPeaking = {
                val next = !app.settings.focusPeakingEnabled
                app.settings.focusPeakingEnabled = next
                uiState.update {
                    it.copy(
                        isFocusPeakingEnabled = next,
                        isFocusPeakingPanelOpen = if (!next) false else it.isFocusPeakingPanelOpen
                    )
                }
                glPreviewView?.updatePeakingParams(
                    enabled = next,
                    opacity = if (next && !app.settings.focusPeakingManualOnly) 1f else uiState.value.focusPeakingEffectiveOpacity,
                    colorArgb = app.settings.focusPeakingColorArgb,
                    level = app.settings.focusPeakingLevelInt
                )
                Toast.makeText(
                    requireContext(),
                    if (next) "Focus Peaking GPU aktif" else "Focus Peaking nonaktif",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onToggleFocusPeakingPanel = { open ->
                uiState.update {
                    it.copy(
                        isFocusPeakingPanelOpen = open,
                        isRatioSelectorOpen = false,
                        isTimerSelectorOpen = false,
                        isVideoQualityOpen = false,
                        quickSettingsInteractionTick = if (open) it.quickSettingsInteractionTick + 1L else it.quickSettingsInteractionTick
                    )
                }
            },
            onFocusPeakingColorSelected = { colorName ->
                app.settings.focusPeakingColorName = colorName
                uiState.update { it.copy(focusPeakingColor = colorName) }
                glPreviewView?.updatePeakingParams(
                    enabled = app.settings.focusPeakingEnabled,
                    opacity = uiState.value.focusPeakingEffectiveOpacity,
                    colorArgb = app.settings.focusPeakingColorArgb,
                    level = app.settings.focusPeakingLevelInt
                )
            },
            onFocusPeakingLevelSelected = { levelKey ->
                app.settings.focusPeakingLevel = levelKey
                uiState.update { it.copy(focusPeakingLevel = levelKey) }
                glPreviewView?.updatePeakingParams(
                    enabled = app.settings.focusPeakingEnabled,
                    opacity = uiState.value.focusPeakingEffectiveOpacity,
                    colorArgb = app.settings.focusPeakingColorArgb,
                    level = app.settings.focusPeakingLevelInt
                )
            },
            onFocusPeakingManualOnlyChanged = { manualOnly ->
                app.settings.focusPeakingManualOnly = manualOnly
                uiState.update { it.copy(focusPeakingManualOnly = manualOnly) }
            },
            onProFocusDragActiveChange = { dragging ->
                uiState.update { it.copy(isFocusSliderDragging = dragging) }
            },
            onFocusPeakingOpacityChanged = { opacity ->
                uiState.update { it.copy(focusPeakingEffectiveOpacity = opacity) }
                glPreviewView?.updatePeakingParams(
                    enabled = app.settings.focusPeakingEnabled,
                    opacity = opacity,
                    colorArgb = app.settings.focusPeakingColorArgb,
                    level = app.settings.focusPeakingLevelInt
                )
            },
            onToggleFocusTracking = {
                uiState.update { it.copy(isFocusTrackingEnabled = !it.isFocusTrackingEnabled) }
            },
            onToggleBokehPanel = { open ->
                uiState.update {
                    it.copy(
                        isBokehPanelOpen = open,
                        isFocusPeakingPanelOpen = if (open) false else it.isFocusPeakingPanelOpen,
                        isRatioSelectorOpen = false,
                        isTimerSelectorOpen = false,
                        isVideoQualityOpen = false,
                        quickSettingsInteractionTick = if (open) it.quickSettingsInteractionTick + 1L else it.quickSettingsInteractionTick
                    )
                }
            },
            onBokehStyleSelected = { styleName ->
                val style = BokehStyle.fromStored(styleName)
                app.settings.bokehStyle = style.name
                val nextBokeh = controller.bokehConfig.copy(style = style)
                controller.bokehConfig = nextBokeh
                glPreviewView?.updateBokehParams(nextBokeh)
                uiState.update {
                    it.copy(
                        bokehStyle = style.name,
                        quickSettingsInteractionTick = it.quickSettingsInteractionTick + 1L
                    )
                }
                Toast.makeText(
                    requireContext(),
                    if (style.isActive) "Bokeh: ${style.label}" else "Bokeh nonaktif",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onBokehIntensityChange = { value ->
                val clamped = value.coerceIn(0.05f, 1f)
                app.settings.bokehIntensity = clamped
                val nextBokeh = controller.bokehConfig.copy(intensity = clamped)
                controller.bokehConfig = nextBokeh
                glPreviewView?.updateBokehParams(nextBokeh)
                uiState.update {
                    it.copy(
                        bokehIntensity = clamped,
                        quickSettingsInteractionTick = it.quickSettingsInteractionTick + 1L
                    )
                }
            },
            onBokehFocusRadiusChange = { value ->
                val clamped = value.coerceIn(0.12f, 0.52f)
                app.settings.bokehFocusRadius = clamped
                val nextBokeh = controller.bokehConfig.copy(focusRadius = clamped)
                controller.bokehConfig = nextBokeh
                glPreviewView?.updateBokehParams(nextBokeh)
                uiState.update {
                    it.copy(
                        bokehFocusRadius = clamped,
                        quickSettingsInteractionTick = it.quickSettingsInteractionTick + 1L
                    )
                }
            },
            onBokehCenterReset = {
                val nextBokeh = controller.bokehConfig.copy(focusX = 0.5f, focusY = 0.5f)
                controller.bokehConfig = nextBokeh
                glPreviewView?.updateBokehParams(nextBokeh)
                uiState.update {
                    it.copy(
                        bokehFocusX = 0.5f,
                        bokehFocusY = 0.5f,
                        quickSettingsInteractionTick = it.quickSettingsInteractionTick + 1L
                    )
                }
            },
            onToggleNightMode = {
                val next = !uiState.value.isNightModeActive
                controller.nightModeEnabled = next
                uiState.update { it.copy(isNightModeActive = next) }
                controller.applyAllRequestParameters()
                Toast.makeText(
                    requireContext(),
                    if (next) "Mode Malam aktif (Foto & Video)" else "Mode Malam nonaktif",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onToggleFlatField = {
                controller.flatFieldEnabled = !controller.flatFieldEnabled
                app.settings.flatFieldEnabled = controller.flatFieldEnabled
                glPreviewView?.setFlatFieldEnabled(controller.flatFieldEnabled)
                uiState.update { it.copy(isFlatFieldEnabled = controller.flatFieldEnabled) }
            },
            onOpenFlatFieldLab = {
                openFlatFieldDialog()
            },
            onToggleProMode = {
                val next = !uiState.value.isProModeActive
                uiState.update { it.copy(isProModeActive = next) }
                controller.currentMode = if (next) CameraMode.PRO else CameraMode.PHOTO
                showFreezeFrameCover()
                glPreviewView?.getCameraInputSurfaceTexture()?.let { controller.recreateSession(it) }
            },
            onToggleProSubMode = {
                if (isRecording) return@CameraUiCallbacks
                uiState.update { it.copy(isProVideoMode = !it.isProVideoMode) }
            },
            onToggleRotaryDial = {
                uiState.update {
                    it.copy(
                        isQuickSettingsOpen = false,
                        isRatioSelectorOpen = false,
                        isVideoQualityOpen = false
                    )
                }
                rotaryDialView?.toggleVisibility()
            },
            onOpenRotaryDialWithZoom = { ratio ->
                controller.setZoom(ratio)
                uiState.update {
                    it.copy(
                        zoomLevel = controller.currentZoom,
                        isQuickSettingsOpen = false,
                        isRatioSelectorOpen = false,
                        isVideoQualityOpen = false
                    )
                }
                rotaryDialView?.setZoomExternal(controller.currentZoom, showDial = true)
            },
            onQuickSettingsInteract = {
                uiState.update {
                    it.copy(quickSettingsInteractionTick = it.quickSettingsInteractionTick + 1L)
                }
            },
            // === Kontrol PRO (tersambung langsung ke Camera2 ProState) ===
            onSelectProTab = { tab ->
                uiState.update { it.copy(activeProTab = tab) }
            },
            onProWbPresetSelected = { preset ->
                val isAuto = preset == WbPreset.AUTO
                controller.proState = controller.proState.copy(
                    wbAuto = isAuto,
                    wbKelvin = if (preset == WbPreset.CUSTOM) controller.proState.wbKelvin else preset.kelvin
                )
                uiState.update {
                    it.copy(
                        proWbPreset = preset,
                        proWbKelvin = controller.proState.wbKelvin
                    )
                }
                controller.applyAllRequestParameters()
            },
            onProWbKelvinChange = { kelvin ->
                controller.proState = controller.proState.copy(
                    wbAuto = false,
                    wbKelvin = kelvin.coerceIn(2400, 8000)
                )
                uiState.update {
                    it.copy(
                        proWbPreset = WbPreset.CUSTOM,
                        proWbKelvin = controller.proState.wbKelvin
                    )
                }
                controller.applyAllRequestParameters()
            },
            onProFocusAutoToggle = {
                val nextAuto = !controller.proState.focusAuto
                controller.proState = controller.proState.copy(focusAuto = nextAuto)
                uiState.update { it.copy(proFocusAuto = nextAuto) }
                controller.applyAllRequestParameters()
            },
            onProFocusFractionChange = { fraction ->
                val clamped = fraction.coerceIn(0f, 1f)
                val minDist = activeProCaps?.minFocusDistance ?: 0f
                // 0f (ikon bunga/makro kiri) = minFocusDistance, 1f (ikon gunung/infinity kanan) = 0f diopter
                val diopter = (1f - clamped) * minDist
                controller.proState = controller.proState.copy(
                    focusAuto = false,
                    focusDistance = diopter
                )
                uiState.update {
                    it.copy(
                        proFocusAuto = false,
                        proFocusFraction = clamped
                    )
                }
                controller.applyAllRequestParameters()
            },
            onProShutterAutoToggle = {
                val nextAuto = !controller.proState.shutterAuto
                controller.proState = controller.proState.copy(shutterAuto = nextAuto)
                uiState.update { it.copy(proShutterAuto = nextAuto) }
                controller.applyAllRequestParameters()
            },
            onProShutterSpeedChange = { speedNs ->
                controller.proState = controller.proState.copy(
                    shutterAuto = false,
                    shutterSpeedNs = speedNs
                )
                uiState.update {
                    it.copy(
                        proShutterAuto = false,
                        proShutterSpeedNs = speedNs
                    )
                }
                controller.applyAllRequestParameters()
            },
            onProIsoAutoToggle = {
                val nextAuto = !controller.proState.isoAuto
                controller.proState = controller.proState.copy(isoAuto = nextAuto)
                uiState.update { it.copy(proIsoAuto = nextAuto) }
                controller.applyAllRequestParameters()
            },
            onProIsoValueChange = { iso ->
                controller.proState = controller.proState.copy(
                    isoAuto = false,
                    isoValue = iso
                )
                uiState.update {
                    it.copy(
                        proIsoAuto = false,
                        proIsoValue = iso
                    )
                }
                controller.applyAllRequestParameters()
            },
            onProEvIndexChange = { evIdx ->
                val caps = activeProCaps
                val clamped = if (caps != null) {
                    evIdx.coerceIn(caps.evRange.lower, caps.evRange.upper)
                } else evIdx
                controller.proState = controller.proState.copy(evIndex = clamped)
                uiState.update { it.copy(proEvIndex = clamped) }
                controller.applyAllRequestParameters()
            }
        )
    }

    private fun resolveLensLabel(zoom: Float): String {
        return when {
            zoom < 0.9f -> "UW"
            zoom <= 1.2f -> "WIDE"
            else -> {
                val r = kotlin.math.round(zoom * 10f) / 10f
                if (r == r.toInt().toFloat()) "${r.toInt()}×" else String.format(java.util.Locale.US, "%.1f×", r)
            }
        }
    }

    private val glSurfaceCallback = object : FocusPeakingGlView.GlSurfaceCallback {
        override fun onCameraSurfaceReady(surfaceTexture: SurfaceTexture, viewWidth: Int, viewHeight: Int) {
            updateGlGeometry()
            if (hasCameraPermission() && !isCoveredByOverlay) {
                openCameraIfReady()
            }
        }

        override fun onCameraSurfaceSizeChanged(viewWidth: Int, viewHeight: Int) {
            updateGlGeometry()
        }

        override fun onCameraSurfaceDestroyed() {
            // Tutup sesi kamera secara sinkron SEBELUM SurfaceTexture OES dilepas oleh GL thread
            // agar tidak pernah muncul error "surface was abandoned".
            controller.closeCamera()
        }
    }

    private fun hideFreezeFrameCoverSmoothly() {
        val img = freezeFrameView ?: return
        if (img.visibility == View.VISIBLE) {
            img.animate().cancel()
            img.animate()
                .alpha(0f)
                .setDuration(160)
                .withEndAction {
                    img.visibility = View.GONE
                    img.alpha = 1f
                }
                .start()
        }
    }

    private fun triggerShutterWithOptionalTimer(seconds: Int) {
        timerJob?.cancel()
        if (seconds <= 0) {
            flashShutterFeedback()
            controller.takePhoto()
            return
        }
        timerJob = viewLifecycleOwner.lifecycleScope.launch {
            for (s in seconds downTo 1) {
                uiState.update { it.copy(timerCountdownSeconds = s) }
                delay(1000)
            }
            uiState.update { it.copy(timerCountdownSeconds = 0) }
            flashShutterFeedback()
            controller.takePhoto()
        }
    }

    private fun flashShutterFeedback() {
        viewLifecycleOwner.lifecycleScope.launch {
            uiState.update { it.copy(showShutterFlash = true) }
            delay(95)
            uiState.update { it.copy(showShutterFlash = false) }
        }
    }

    private fun showFreezeFrameCover() {
        val glView = glPreviewView ?: return
        val img = freezeFrameView ?: return
        if (!glView.isAvailable) return
        val snap = runCatching { glView.bitmap }.getOrNull() ?: return
        img.setImageBitmap(snap)
        img.alpha = 1f
        img.visibility = View.VISIBLE
    }

    private fun getDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requireActivity().display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            requireActivity().windowManager.defaultDisplay.rotation
        }
    }

    fun onHostConfigurationChanged(@Suppress("UNUSED_PARAMETER") newConfig: Configuration) {
        updateGlGeometry()
    }

    private fun updateGlGeometry() {
        val deg = OrientationHelper.surfaceRotationToDegrees(getDisplayRotation())
        controller.displayRotationDegrees = deg
        glPreviewView?.updatePreviewGeometry(
            bufferWidth = controller.previewSize.width,
            bufferHeight = controller.previewSize.height,
            displayRotationDegrees = deg
        )
    }

    fun onCoveredByOverlay() {
        isCoveredByOverlay = true
        (activity as? MainActivity)?.setLiveViewKeepAwake(active = false)
        showFreezeFrameCover()
        controller.closeCamera()
    }

    fun onReturnedToForeground() {
        isCoveredByOverlay = false
        val app = requireActivity().application as BibiCamApp
        controller.flatFieldEnabled = app.settings.flatFieldEnabled
        controller.proState = controller.proState.copy(saveRawDng = app.settings.saveRawDng)
        glPreviewView?.setFlatFieldEnabled(app.settings.flatFieldEnabled)
        glPreviewView?.setFlatFieldProfile(resolveActiveFlatFieldProfile(app))
        glPreviewView?.updatePeakingParams(
            enabled = app.settings.focusPeakingEnabled,
            opacity = uiState.value.focusPeakingEffectiveOpacity,
            colorArgb = app.settings.focusPeakingColorArgb,
            level = app.settings.focusPeakingLevelInt
        )
        histogramView?.visibility = if (app.settings.histogramEnabled) View.VISIBLE else View.GONE
        syncInitialUiState(app)
        refreshLatestThumbnail()
        (activity as? MainActivity)?.setLiveViewKeepAwake(active = true, forceAlwaysOn = isRecording)
        if (hasCameraPermission()) {
            openCameraIfReady()
        }
    }

    fun refreshLatestThumbnail() {
        val app = requireActivity().application as BibiCamApp
        viewLifecycleOwner.lifecycleScope.launch {
            val latest = withContext(Dispatchers.IO) { app.mediaRepository.loadAppMedia().firstOrNull() }
            lastSavedUri = latest?.uri
            val thumb = if (latest != null) {
                withContext(Dispatchers.IO) { app.mediaRepository.loadThumbnail(latest, 180) }
            } else null
            uiState.update {
                it.copy(
                    lastThumbnailUri = latest?.uri,
                    lastThumbnailBitmap = thumb
                )
            }
        }
    }

    private fun openCameraIfReady() {
        val glView = glPreviewView ?: return
        if (!glView.isCameraSurfaceReady) return
        val st = glView.getCameraInputSurfaceTexture() ?: return
        controller.openCamera(st, preferredFacing = currentFacing)
    }

    private fun openFlatFieldDialog() {
        if (childFragmentManager.findFragmentByTag(FlatFieldDialogFragment.TAG) == null) {
            FlatFieldDialogFragment().show(childFragmentManager, FlatFieldDialogFragment.TAG)
        }
    }

    // === CameraControllerListener ===

    override fun onCameraReady(descriptor: CameraDescriptor, previewSize: Size, proCaps: ProCapabilities) {
        activeProCaps = proCaps
        val presets = if (descriptor.zoomPresets.isNotEmpty()) {
            descriptor.zoomPresets.map { p ->
                val num = UiZoomPreset.formatRatio(p.ratio)
                UiZoomPreset(ratio = p.ratio, numberLabel = num, activeLabel = "${num}×")
            }
        } else {
            UiZoomPreset.DEFAULT_PRESETS
        }
        val isoMin = proCaps.isoRange?.lower ?: 50
        val isoMax = proCaps.isoRange?.upper ?: 6400
        val shutterMin = proCaps.exposureTimeRangeNs?.lower ?: 250_000L
        val shutterMax = (proCaps.exposureTimeRangeNs?.upper ?: 33_333_333L).coerceAtMost(1_000_000_000L)
        uiState.update {
            it.copy(
                minZoom = descriptor.minZoom,
                maxZoom = descriptor.maxZoom,
                zoomLevel = controller.currentZoom,
                targetZoomLevel = controller.currentZoom,
                isZoomAnimating = false,
                zoomPresets = presets,
                supportsConcurrentSnapshot = descriptor.supportsConcurrentStillInVideo,
                proActiveLensLabel = resolveLensLabel(controller.currentZoom),
                proSupportsManualSensor = proCaps.isoRange != null && proCaps.exposureTimeRangeNs != null,
                proSupportsManualFocus = proCaps.minFocusDistance > 0f,
                proSupportsManualWb = proCaps.supportsManualWb,
                proIsoMin = isoMin,
                proIsoMax = isoMax,
                proShutterMinNs = shutterMin,
                proShutterMaxNs = shutterMax,
                proEvMin = proCaps.evRange.lower,
                proEvMax = proCaps.evRange.upper,
                proEvStep = proCaps.evStep,
                proEvIndex = controller.proState.evIndex.coerceIn(proCaps.evRange.lower, proCaps.evRange.upper)
            )
        }
        activity?.runOnUiThread {
            val isFullOverlay = uiState.value.mode == UiCameraMode.VIDEO ||
                uiState.value.aspectRatio == UiAspectRatio.RATIO_9_16 ||
                uiState.value.aspectRatio == UiAspectRatio.FULL
            rotaryDialView?.setSeamlessScrimMode(isFullOverlay)
            rotaryDialView?.configure(
                descriptor.minZoom,
                descriptor.maxZoom,
                descriptor.zoomPresets,
                controller.currentZoom
            )
            updateGlGeometry()
            viewLifecycleOwner.lifecycleScope.launch {
                delay(180)
                hideFreezeFrameCoverSmoothly()
            }
        }
    }

    override fun onCameraMessage(message: String) {
        activity?.runOnUiThread {
            if (isAdded) Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onQuickThumbnailReady(thumbnail: Bitmap) {
        uiState.update { it.copy(lastThumbnailBitmap = thumbnail) }
    }

    override fun onProcessingQueueChanged(activeCount: Int) {
        uiState.update { it.copy(processingCount = activeCount) }
    }

    override fun onMediaSaved(uri: Uri, isVideo: Boolean, message: String) {
        lastSavedUri = uri
        uiState.update { it.copy(lastThumbnailUri = uri) }
        activity?.runOnUiThread {
            if (!isAdded) return@runOnUiThread
            Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
            (activity as? MainActivity)?.notifyMediaChanged()
        }
    }

    override fun onVideoRecordingChanged(isRecording: Boolean) {
        this.isRecording = isRecording
        (activity as? MainActivity)?.setLiveViewKeepAwake(active = !isCoveredByOverlay, forceAlwaysOn = isRecording)
        uiState.update { it.copy(isRecording = isRecording, recordingSeconds = 0L) }
        recordingClockJob?.cancel()
        if (isRecording) {
            recordingStartMs = SystemClock.elapsedRealtime()
            recordingClockJob = viewLifecycleOwner.lifecycleScope.launch {
                while (this@CameraFragment.isRecording) {
                    val elapsedSec = (SystemClock.elapsedRealtime() - recordingStartMs) / 1000L
                    uiState.update { it.copy(recordingSeconds = elapsedSec) }
                    delay(500)
                }
            }
        }
    }

    override fun onCalibrationProgress(captured: Int, total: Int) {
        activity?.runOnUiThread {
            (childFragmentManager.findFragmentByTag(FlatFieldDialogFragment.TAG) as? FlatFieldDialogFragment)
                ?.updateCalibrationProgress(captured, total)
        }
    }

    override fun onCalibrationCompleted(profile: FlatFieldProfile) {
        activity?.runOnUiThread {
            (childFragmentManager.findFragmentByTag(FlatFieldDialogFragment.TAG) as? FlatFieldDialogFragment)
                ?.onCalibrationDone(profile)
            glPreviewView?.setFlatFieldProfile(profile)
            uiState.update { it.copy(isFlatFieldEnabled = controller.flatFieldEnabled) }
        }
    }

    override fun onCalibrationFailed(reason: String) {
        activity?.runOnUiThread {
            (childFragmentManager.findFragmentByTag(FlatFieldDialogFragment.TAG) as? FlatFieldDialogFragment)
                ?.onCalibrationError(reason)
        }
    }

    override fun onAnalysisResult(peakingBitmap: Bitmap?, histogramBins: IntArray?) {
        activity?.runOnUiThread {
            if (histogramBins != null && histogramView?.visibility == View.VISIBLE) {
                histogramView?.updateBins(histogramBins)
            }
        }
    }

    override fun onLowLightChanged(isLowLight: Boolean) {
        uiState.update { it.copy(isLowLight = isLowLight) }
    }

    override fun onIsoChanged(iso: Int) {
        glPreviewView?.updateIso(iso)
    }

    // === FlatFieldDialogFragment.HostCallback ===

    override fun onRequestStartCalibration(profileName: String) {
        controller.startFlatFieldCalibration(profileName)
    }

    override fun onCaptureSamplePreviewBitmap(): Bitmap? {
        val glView = glPreviewView ?: return null
        return if (glView.isAvailable) runCatching { glView.bitmap }.getOrNull() else null
    }

    override fun onFlatFieldProfileChanged() {
        val app = requireActivity().application as BibiCamApp
        glPreviewView?.setFlatFieldProfile(resolveActiveFlatFieldProfile(app))
        uiState.update { it.copy(isFlatFieldEnabled = controller.flatFieldEnabled) }
    }

    private fun resolveActiveFlatFieldProfile(app: BibiCamApp): FlatFieldProfile? {
        val camId = controller.activeDescriptor?.cameraId ?: "0"
        return app.flatFieldRepository.getActiveProfile(camId, app.settings.aspectRatio.name)
    }

    override fun getActiveCameraIdForCalibration(): String {
        return controller.activeDescriptor?.cameraId ?: "0"
    }

    // === Lifecycle & Permissions ===

    override fun onResume() {
        super.onResume()
        orientationHelper.enable()
        controller.startBackgroundThread()
        if (!isCoveredByOverlay) {
            (activity as? MainActivity)?.setLiveViewKeepAwake(active = true, forceAlwaysOn = isRecording)
            if (hasCameraPermission()) {
                openCameraIfReady()
            }
        }
    }

    override fun onPause() {
        (activity as? MainActivity)?.setLiveViewKeepAwake(active = false)
        orientationHelper.disable()
        timerJob?.cancel()
        recordingClockJob?.cancel()
        controller.cancelZoomAnimation()
        controller.closeCamera()
        controller.stopBackgroundThread()
        super.onPause()
    }

    override fun onDestroyView() {
        glPreviewView?.surfaceCallback = null
        glPreviewView = null
        focusOverlay = null
        histogramView = null
        freezeFrameView = null
        rotaryDialView = null
        super.onDestroyView()
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            requireContext(), Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
