package com.bibicam.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.media.Image
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import com.bibicam.app.processing.BokehConfig
import com.bibicam.app.processing.FlatFieldProcessor
import com.bibicam.app.processing.FlatFieldProfile
import com.bibicam.app.processing.FlatFieldRepository
import com.bibicam.app.processing.FocusPeakingProcessor
import com.bibicam.app.processing.ProcessingTimings
import com.bibicam.app.processing.applySrgbDecodeOptions
import com.bibicam.app.processing.ensureSrgbBitmap
import com.bibicam.app.processing.stripIccProfile
import com.bibicam.app.storage.AppSettings
import com.bibicam.app.storage.MediaStoreRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class CameraMode { PHOTO, VIDEO, PRO }
enum class FlashMode { AUTO, ON, OFF, TORCH }

interface CameraControllerListener {
    fun onCameraReady(descriptor: CameraDescriptor, previewSize: Size, proCaps: ProCapabilities)
    fun onCameraMessage(message: String)
    fun onQuickThumbnailReady(thumbnail: Bitmap)
    fun onMediaSaved(uri: Uri, isVideo: Boolean, message: String)
    fun onVideoRecordingChanged(isRecording: Boolean)
    fun onCalibrationProgress(captured: Int, total: Int)
    fun onCalibrationCompleted(profile: FlatFieldProfile)
    fun onCalibrationFailed(reason: String)
    fun onAnalysisResult(peakingBitmap: Bitmap?, histogramBins: IntArray?)
    fun onLowLightChanged(isLowLight: Boolean) {}
    fun onIsoChanged(iso: Int) {}
    fun onProcessingQueueChanged(activeCount: Int) {}
}

/**
 * Mesin utama Camera2 untuk BibiCam:
 * - Proteksi Semaphore(1) untuk open/close aman saat rotasi dan perpindahan Fragment.
 * - Fallback otomatis bila cameraId gagal dibuka (tidak pernah crash / "unknown camera id").
 * - Buffer ImageReader memadai (maxImages = 4) + penyimpanan async untuk shutter cepat.
 * - Menerapkan Flat Field Gain Map + koreksi warna + denoise ke foto JPEG & RAW sebelum simpan.
 */
class CameraController(
    private val context: Context,
    private val settings: AppSettings,
    private val flatFieldRepo: FlatFieldRepository,
    private val mediaRepo: MediaStoreRepository,
    private val orientationHelper: OrientationHelper,
    private val listener: CameraControllerListener
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val inventory = CameraInventory(cameraManager)

    private val openCloseLock = Semaphore(1)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Antrean background terbatas sesuai kapasitas heap agar tombol shutter langsung siap
    // sekaligus mencegah OOM saat pemotretan beruntun.
    private val maxConcurrentProcessing = (Runtime.getRuntime().maxMemory() / (1024L * 1024L) / 256L)
        .toInt().coerceIn(1, 2)
    private val processingPermit = Semaphore(maxConcurrentProcessing, true)
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeSaveCount = AtomicInteger(0)
    private val captureStartTimes = ArrayDeque<Long>()
    private val captureTimeLock = Any()
    private val fileNameTimeFormat = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var previewSurface: Surface? = null

    private var jpegImageReader: ImageReader? = null
    private var rawImageReader: ImageReader? = null
    private var analysisImageReader: ImageReader? = null

    private var mediaRecorder: MediaRecorder? = null
    private var activeVideoUri: Uri? = null
    private var activeVideoPfd: android.os.ParcelFileDescriptor? = null
    private var isRecordingVideo = AtomicBoolean(false)

    private var availableCameras: List<CameraDescriptor> = emptyList()
    var activeDescriptor: CameraDescriptor? = null
        private set
    var activeCharacteristics: CameraCharacteristics? = null
        private set
    var activeProCaps: ProCapabilities? = null
        private set
    var previewSize: Size = Size(1280, 960)
        private set
    var photoSize: Size = Size(4000, 3000)
        private set

    var currentMode: CameraMode = CameraMode.PHOTO
    var currentFlash: FlashMode = FlashMode.AUTO
    var currentZoom: Float = 1.0f
    var activePhysicalLensId: String? = null
        private set
    private var zoomRampRunnable: Runnable? = null
    private var zoomRampStartMs: Long = 0L
    private var zoomRampDurationMs: Long = 0L
    private var zoomRampStartRatio: Float = 1.0f
    private var zoomRampTargetRatio: Float = 1.0f
    @Volatile
    var isZoomAnimating: Boolean = false
        private set
    @Volatile
    var displayRotationDegrees: Int = 0
    var proState: ProState = ProState()
    var flatFieldEnabled: Boolean = true
    @Volatile
    var bokehConfig: BokehConfig = BokehConfig()
    @Volatile
    var nightModeEnabled: Boolean = false
    @Volatile
    var autoFramingEnabled: Boolean = false
    @Volatile
    var isAeAfLocked: Boolean = false
        private set
    private var lockedMeteringRegion: Array<MeteringRectangle>? = null

    // State pelacakan framing otomatis (berbasis STATISTICS_FACES Camera2)
    @Volatile
    private var framingCenterX: Float = 0.5f
    @Volatile
    private var framingCenterY: Float = 0.5f
    @Volatile
    private var framingZoom: Float = 1.0f
    @Volatile
    private var hasActiveFaceTrack: Boolean = false
    @Volatile
    private var lastFramingUpdateMs: Long = 0L
    @Volatile
    private var lastAppliedCenterX: Float = 0.5f
    @Volatile
    private var lastAppliedCenterY: Float = 0.5f
    @Volatile
    private var lastAppliedFramingZoom: Float = 1.0f

    @Volatile
    private var lastCaptureResult: TotalCaptureResult? = null
    private val rawLock = Any()
    private val pendingRawImages = ArrayDeque<Image>()
    private val pendingRawResults = ArrayDeque<TotalCaptureResult>()

    private val focusPeakingProcessor = FocusPeakingProcessor()

    // Flat Field multi-frame calibration state
    private val isCalibrating = AtomicBoolean(false)
    private val calibrationTargetFrames = 12
    private val calibrationCount = AtomicInteger(0)
    private var calibrationProfileName = "Default"
    private var calibrationAccumulator: FlatFieldProcessor.CalibrationAccumulator? = null

    fun startBackgroundThread() {
        if (cameraThread != null) return
        cameraThread = HandlerThread("BibiCamCameraThread").also { it.start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    fun stopBackgroundThread() {
        cameraThread?.quitSafely()
        try {
            cameraThread?.join(500)
        } catch (_: InterruptedException) {
        } finally {
            cameraThread = null
            cameraHandler = null
        }
    }

    fun discoverAndGetCameras(): List<CameraDescriptor> {
        availableCameras = inventory.discoverCameras()
        return availableCameras
    }

    @SuppressLint("MissingPermission")
    fun openCamera(
        surfaceTexture: SurfaceTexture,
        preferredCameraId: String? = null,
        preferredFacing: Int = CameraCharacteristics.LENS_FACING_BACK
    ) {
        if (surfaceTexture.isReleased) return
        startBackgroundThread()
        if (availableCameras.isEmpty()) {
            availableCameras = inventory.discoverCameras()
        }
        if (availableCameras.isEmpty()) {
            listener.onCameraMessage("Perangkat tidak memiliki modul kamera Camera2 yang tersedia.")
            return
        }

        val orderedCandidates = buildFallbackCandidateList(preferredCameraId, preferredFacing)
        tryOpenNextCandidate(orderedCandidates, 0, surfaceTexture)
    }

    private fun buildFallbackCandidateList(preferredId: String?, preferredFacing: Int): List<CameraDescriptor> {
        val list = mutableListOf<CameraDescriptor>()
        preferredId?.let { id ->
            availableCameras.firstOrNull { it.cameraId == id }?.let { list.add(it) }
        }
        availableCameras.filter { it.facing == preferredFacing && it !in list }.forEach { list.add(it) }
        availableCameras.filter { it !in list }.forEach { list.add(it) }
        return list
    }

    @SuppressLint("MissingPermission")
    private fun tryOpenNextCandidate(
        candidates: List<CameraDescriptor>,
        index: Int,
        surfaceTexture: SurfaceTexture
    ) {
        if (index >= candidates.size) {
            listener.onCameraMessage("Semua kamera gagal diakses. Tutup aplikasi kamera lain lalu coba lagi.")
            return
        }
        if (surfaceTexture.isReleased) return
        val target = candidates[index]
        try {
            if (!openCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS)) {
                listener.onCameraMessage("Kamera sedang sibuk, mencoba ulang...")
                return
            }
            cameraManager.openCamera(target.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    openCloseLock.release()
                    if (surfaceTexture.isReleased) {
                        runCatching { camera.close() }
                        return
                    }
                    cameraDevice = camera
                    activeDescriptor = target
                    activeCharacteristics = cameraManager.getCameraCharacteristics(target.cameraId)
                    activeProCaps = ProControls.inspectCapabilities(activeCharacteristics!!)
                    currentZoom = 1.0f.coerceIn(target.minZoom, target.maxZoom)
                    if (index > 0) {
                        listener.onCameraMessage("Kamera sebelumnya tidak tersedia, dialihkan ke kamera ID ${target.cameraId}.")
                    }
                    createCaptureSession(surfaceTexture)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    openCloseLock.release()
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    openCloseLock.release()
                    camera.close()
                    cameraDevice = null
                    tryOpenNextCandidate(candidates, index + 1, surfaceTexture)
                }
            }, cameraHandler)
        } catch (_: CameraAccessException) {
            openCloseLock.release()
            tryOpenNextCandidate(candidates, index + 1, surfaceTexture)
        } catch (_: IllegalArgumentException) {
            openCloseLock.release()
            tryOpenNextCandidate(candidates, index + 1, surfaceTexture)
        } catch (_: SecurityException) {
            openCloseLock.release()
            listener.onCameraMessage("Izin kamera belum diberikan.")
        }
    }

    fun closeCamera() {
        try {
            openCloseLock.acquire()
            if (isRecordingVideo.get()) {
                stopVideoRecordingInternal()
            }
            cancelZoomAnimation()
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            synchronized(rawLock) {
                while (pendingRawImages.isNotEmpty()) {
                    runCatching { pendingRawImages.removeFirst().close() }
                }
                pendingRawResults.clear()
            }
            runCatching { jpegImageReader?.close() }
            jpegImageReader = null
            runCatching { rawImageReader?.close() }
            rawImageReader = null
            runCatching { analysisImageReader?.close() }
            analysisImageReader = null
            runCatching { previewSurface?.release() }
            previewSurface = null
            isAeAfLocked = false
            lockedMeteringRegion = null
        } catch (_: InterruptedException) {
        } finally {
            openCloseLock.release()
        }
    }

    fun recreateSession(surfaceTexture: SurfaceTexture) {
        if (cameraDevice == null || surfaceTexture.isReleased) return
        cancelZoomAnimation()
        createCaptureSession(surfaceTexture)
    }

    private fun createCaptureSession(surfaceTexture: SurfaceTexture) {
        val device = cameraDevice ?: return
        val desc = activeDescriptor ?: return
        val chars = activeCharacteristics ?: return
        if (surfaceTexture.isReleased) return

        captureSession?.close()
        captureSession = null
        jpegImageReader?.close()
        rawImageReader?.close()
        analysisImageReader?.close()

        val aspect = settings.aspectRatio
        val chosenPhotoSize = inventory.choosePhotoSize(desc.cameraId, aspect)
        photoSize = chosenPhotoSize
        val targetRatio = if (currentMode == CameraMode.VIDEO) 16.0 / 9.0 else {
            chosenPhotoSize.width.toDouble() / chosenPhotoSize.height.toDouble()
        }
        previewSize = inventory.choosePreviewSize(desc.cameraId, targetRatio)
        try {
            surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        } catch (_: Throwable) {
            return
        }
        previewSurface?.release()
        val pSurface = try {
            Surface(surfaceTexture)
        } catch (_: Throwable) {
            return
        }
        if (!pSurface.isValid) {
            pSurface.release()
            return
        }
        previewSurface = pSurface

        val surfaces = mutableListOf<Surface>(pSurface)

        // 1. High-res JPEG ImageReader (buffer 6 + acquireNextImage agar foto sebelumnya tidak pernah terbuang saat shoot beruntun)
        jpegImageReader = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 6).apply {
            setOnImageAvailableListener({ reader ->
                while (true) {
                    val img = try {
                        reader.acquireNextImage()
                    } catch (_: Exception) {
                        null
                    } ?: break
                    handleCapturedJpegImage(img, desc.cameraId, aspect)
                }
            }, cameraHandler)
        }
        surfaces.add(jpegImageReader!!.surface)

        // 2. Optional RAW_SENSOR ImageReader saat mode Pro + RAW aktif
        val wantRaw = currentMode == CameraMode.PRO && proState.saveRawDng && desc.supportsRaw
        if (wantRaw) {
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSize = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
                ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
            if (rawSize != null) {
                rawImageReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 4).apply {
                    setOnImageAvailableListener({ reader ->
                        while (true) {
                            val img = try {
                                reader.acquireNextImage()
                            } catch (_: Exception) {
                                null
                            } ?: break
                            synchronized(rawLock) {
                                while (pendingRawImages.size >= 3) {
                                    runCatching { pendingRawImages.removeFirst().close() }
                                }
                                pendingRawImages.addLast(img)
                            }
                            trySavePendingRawIfReady(desc.cameraId, aspect)
                        }
                    }, cameraHandler)
                }
                surfaces.add(rawImageReader!!.surface)
            }
        }

        // 3. YUV ImageReader aspect-matched (sekitar 640px) untuk Focus Peaking tajam & presisi, Histogram, dan Kalibrasi Flat Field
        val analysisSize = inventory.chooseAnalysisSize(desc.cameraId, targetRatio)
        analysisImageReader = ImageReader.newInstance(
            analysisSize.width,
            analysisSize.height,
            ImageFormat.YUV_420_888,
            2
        ).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                processAnalysisFrame(img, desc.cameraId, aspect)
            }, cameraHandler)
        }
        surfaces.add(analysisImageReader!!.surface)

        try {
            val template = if (currentMode == CameraMode.VIDEO) {
                CameraDevice.TEMPLATE_RECORD
            } else {
                CameraDevice.TEMPLATE_PREVIEW
            }
            previewRequestBuilder = device.createCaptureRequest(template).apply {
                addTarget(previewSurface!!)
                addTarget(analysisImageReader!!.surface)
            }

            @Suppress("DEPRECATION")
            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null) return
                    captureSession = session
                    applyAllRequestParameters()
                    listener.onCameraReady(desc, previewSize, activeProCaps!!)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    listener.onCameraMessage("Gagal mengonfigurasi sesi preview kamera.")
                }
            }, cameraHandler)
        } catch (e: Exception) {
            listener.onCameraMessage("Kesalahan konfigurasi kamera: ${e.localizedMessage ?: "tidak diketahui"}")
        }
    }

    fun applyAllRequestParameters() {
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val desc = activeDescriptor ?: return
        val chars = activeCharacteristics ?: return
        val caps = activeProCaps ?: return

        val isProManualSensor = currentMode == CameraMode.PRO && (!proState.isoAuto || !proState.shutterAuto)
        val useDynamicFramingCrop = autoFramingEnabled && (hasActiveFaceTrack || framingZoom > currentZoom + 0.02f)

        ProControls.applyToRequest(
            builder = builder,
            state = proState.copy(enabled = currentMode == CameraMode.PRO),
            caps = caps,
            isVideoMode = currentMode == CameraMode.VIDEO
        )
        applyZoomToBuilder(
            builder = builder,
            chars = chars,
            zoom = if (useDynamicFramingCrop) framingZoom else currentZoom,
            panCenterX = if (useDynamicFramingCrop) framingCenterX else 0.5f,
            panCenterY = if (useDynamicFramingCrop) framingCenterY else 0.5f
        )
        applyFlashToBuilder(builder, desc, isCapture = false)
        applyNoiseReductionToBuilder(builder, chars, isStillCapture = false)

        if (currentMode == CameraMode.VIDEO) {
            val fps = settings.videoFps
            if (!nightModeEnabled) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
            }
            if (settings.videoStabilization && desc.supportsVideoStabilization) {
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
            }
            if (settings.videoStabilization && desc.supportsOis) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
        }

        // Terapkan Auto Framing (face detect + scene action) dan Mode Malam (Foto & Video)
        applyAutoFramingModeToBuilder(builder, chars, isProManualSensor)
        applyNightModeToBuilder(builder, chars, caps, isStillCapture = false, isProManualSensor = isProManualSensor)
        applyAeAfLockToBuilder(
            builder = builder,
            chars = chars,
            caps = caps,
            isProManualFocus = currentMode == CameraMode.PRO && !proState.focusAuto,
            isProManualSensor = isProManualSensor
        )

        try {
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, cameraHandler)
        } catch (_: Exception) {
        }
    }

    private val repeatingCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            lastCaptureResult = result
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            if (iso > 0 && kotlin.math.abs(iso - lastReportedIso) >= 15) {
                lastReportedIso = iso
                listener.onIsoChanged(iso)
            }
            val lowLightNow = iso >= 800 || expNs >= 33_333_333L
            if (lowLightNow != lastLowLightReported) {
                lastLowLightReported = lowLightNow
                listener.onLowLightChanged(lowLightNow)
            }
            if (autoFramingEnabled) {
                updateAutoFramingFromResult(result)
            }
        }
    }

    @Volatile
    private var lastLowLightReported: Boolean = false
    @Volatile
    private var lastReportedIso: Int = 0

    fun resetAutoFramingState() {
        framingCenterX = 0.5f
        framingCenterY = 0.5f
        framingZoom = currentZoom.coerceAtLeast(1.0f)
        hasActiveFaceTrack = false
        lastAppliedCenterX = 0.5f
        lastAppliedCenterY = 0.5f
        lastAppliedFramingZoom = framingZoom
    }

    private fun applyAutoFramingModeToBuilder(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        isProManualSensor: Boolean
    ) {
        val faceModes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
        if (faceModes != null) {
            val modeToUse = when {
                !autoFramingEnabled -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
                faceModes.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL) -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
                faceModes.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE) -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
                else -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
            }
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, modeToUse)
        }

        if (autoFramingEnabled && !nightModeEnabled && !isProManualSensor) {
            val scenes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
            if (scenes != null && scenes.contains(CameraMetadata.CONTROL_SCENE_MODE_ACTION)) {
                builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
                builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_ACTION)
            }
        } else if (!autoFramingEnabled && !nightModeEnabled && !isProManualSensor) {
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_DISABLED)
        }
    }

    private fun applyNightModeToBuilder(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        caps: ProCapabilities,
        isStillCapture: Boolean,
        isProManualSensor: Boolean
    ) {
        if (!nightModeEnabled) return

        // 1. Gunakan hardware SCENE_MODE_NIGHT jika didukung & tidak menimpa kontrol manual Pro
        if (!isProManualSensor) {
            val scenes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
            if (scenes != null && scenes.contains(CameraMetadata.CONTROL_SCENE_MODE_NIGHT)) {
                builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
                builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_NIGHT)
            }

            // 2. Dorong eksposur (EV boost lembut ~+0.67 EV) agar detail bayangan terangkat di foto & video
            val baseEv = if (currentMode == CameraMode.PRO) proState.evIndex else 0
            val boostedEv = (baseEv + 2).coerceIn(caps.evRange.lower, caps.evRange.upper)
            if (caps.evRange.upper > caps.evRange.lower) {
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, boostedEv)
            }
        }

        // 3. Longgarkan batas bawah FPS pada preview/video agar shutter bisa lebih panjang di kondisi gelap
        if (!isStillCapture) {
            val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            if (fpsRanges != null && fpsRanges.isNotEmpty()) {
                val maxCap = if (currentMode == CameraMode.VIDEO) settings.videoFps.coerceAtLeast(30) else 30
                val lowLightRange = fpsRanges
                    .filter { it.upper <= maxCap && it.upper >= 24 && it.lower <= 15 }
                    .minWithOrNull(compareBy<Range<Int>> { it.lower }.thenByDescending { it.upper })
                    ?: fpsRanges.minByOrNull { it.lower }
                if (lowLightRange != null) {
                    builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, lowLightRange)
                }
            }
        }

        // 4. Reduksi noise & ketajaman optimal untuk low-light
        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
        if (nrModes != null) {
            val desiredNr = if (isStillCapture && nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            } else if (nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)) {
                CameraMetadata.NOISE_REDUCTION_MODE_FAST
            } else null
            if (desiredNr != null) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, desiredNr)
        }
        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        if (edgeModes != null && isStillCapture && edgeModes.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY)) {
            builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        }
    }

    private fun updateAutoFramingFromResult(result: TotalCaptureResult) {
        val chars = activeCharacteristics ?: return
        val desc = activeDescriptor ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        if (activeArray.width() <= 0 || activeArray.height() <= 0) return

        val now = System.currentTimeMillis()
        if (now - lastFramingUpdateMs < 90L) return
        lastFramingUpdateMs = now

        val faces = result.get(CaptureResult.STATISTICS_FACES)
        val baseZoom = currentZoom.coerceAtLeast(1.0f)
        val maxFrameZoom = (desc.maxZoom).coerceAtMost(maxOf(baseZoom * 2.0f, 3.0f)).coerceAtLeast(baseZoom)

        val targetCx: Float
        val targetCy: Float
        val targetZoom: Float
        val alpha: Float

        if (faces != null && faces.isNotEmpty()) {
            var minL = Int.MAX_VALUE
            var minT = Int.MAX_VALUE
            var maxR = Int.MIN_VALUE
            var maxB = Int.MIN_VALUE
            for (f in faces) {
                val b = f.bounds
                if (b.left < minL) minL = b.left
                if (b.top < minT) minT = b.top
                if (b.right > maxR) maxR = b.right
                if (b.bottom > maxB) maxB = b.bottom
            }
            val cx = ((minL + maxR) * 0.5f - activeArray.left) / activeArray.width().toFloat()
            val cy = ((minT + maxB) * 0.5f - activeArray.top) / activeArray.height().toFloat()
            val spanW = ((maxR - minL).coerceAtLeast(1)) / activeArray.width().toFloat()
            val spanH = ((maxB - minT).coerceAtLeast(1)) / activeArray.height().toFloat()
            val maxSpan = maxOf(spanW, spanH)
            val desiredZoom = (0.34f / maxSpan.coerceAtLeast(0.08f)).coerceIn(baseZoom, maxFrameZoom)

            targetCx = cx.coerceIn(0.15f, 0.85f)
            targetCy = cy.coerceIn(0.15f, 0.85f)
            targetZoom = desiredZoom
            hasActiveFaceTrack = true
            alpha = 0.22f
        } else {
            targetCx = 0.5f
            targetCy = 0.5f
            targetZoom = baseZoom
            hasActiveFaceTrack = false
            alpha = 0.12f
        }

        framingCenterX += (targetCx - framingCenterX) * alpha
        framingCenterY += (targetCy - framingCenterY) * alpha
        framingZoom += (targetZoom - framingZoom) * alpha

        val moved = kotlin.math.abs(framingCenterX - lastAppliedCenterX) > 0.012f ||
            kotlin.math.abs(framingCenterY - lastAppliedCenterY) > 0.012f ||
            kotlin.math.abs(framingZoom - lastAppliedFramingZoom) > 0.025f
        if (!moved) return

        lastAppliedCenterX = framingCenterX
        lastAppliedCenterY = framingCenterY
        lastAppliedFramingZoom = framingZoom

        applyZoomToBuilder(
            builder = builder,
            chars = chars,
            zoom = framingZoom,
            panCenterX = framingCenterX,
            panCenterY = framingCenterY
        )
        try {
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, cameraHandler)
        } catch (_: Exception) {
        }
    }

    fun setZoom(zoomRatio: Float) {
        cancelZoomAnimation()
        val desc = activeDescriptor ?: return
        currentZoom = zoomRatio.coerceIn(desc.minZoom, desc.maxZoom)
        updateActivePhysicalLens(desc)
        if (!hasActiveFaceTrack) {
            framingZoom = currentZoom.coerceAtLeast(1.0f)
        }
        applyAllRequestParameters()
    }

    /**
     * Transisi zoom mulus bergaya kamera iPhone khusus untuk mode video.
     * Interpolasi dilakukan di ruang logaritmik agar kecepatan zoom terasa seragam
     * pada 0.5x->1x, 1x->2x, maupun 2x->4x, dan hanya memperbarui CONTROL_ZOOM_RATIO
     * / SCALER_CROP_REGION pada repeating request agar pacing frame video tetap stabil.
     */
    fun animateZoomTo(
        targetRatio: Float,
        onProgress: ((Float) -> Unit)? = null,
        onComplete: ((Float) -> Unit)? = null
    ) {
        val desc = activeDescriptor ?: return
        val handler = cameraHandler
        val clampedTarget = targetRatio.coerceIn(desc.minZoom, desc.maxZoom)
        val start = currentZoom.coerceIn(desc.minZoom, desc.maxZoom)

        if (handler == null || kotlin.math.abs(clampedTarget - start) < 0.01f) {
            setZoom(clampedTarget)
            onComplete?.invoke(currentZoom)
            return
        }

        cancelZoomAnimation()

        val logDelta = kotlin.math.abs(kotlin.math.ln(clampedTarget / start.coerceAtLeast(0.1f)))
        // Durasi proporsional: 1x->2x ~430ms, 0.5x->3x ~680ms (halus & sinematik seperti iOS)
        val durationMs = (240.0 + logDelta * 275.0).toLong().coerceIn(260L, 780L)

        zoomRampStartRatio = start
        zoomRampTargetRatio = clampedTarget
        zoomRampStartMs = android.os.SystemClock.uptimeMillis()
        zoomRampDurationMs = durationMs
        isZoomAnimating = true

        val lnStart = kotlin.math.ln(start.coerceAtLeast(0.1f).toDouble())
        val lnTarget = kotlin.math.ln(clampedTarget.coerceAtLeast(0.1f).toDouble())

        val stepRunnable = object : Runnable {
            override fun run() {
                if (zoomRampRunnable !== this) return
                val elapsed = (android.os.SystemClock.uptimeMillis() - zoomRampStartMs).coerceAtLeast(0L)
                val rawT = (elapsed.toFloat() / zoomRampDurationMs.toFloat()).coerceIn(0f, 1f)
                // Kurva halus ala AVFoundation: awal lembut, tengah responsif, berhenti sangat mulus
                val smoothStep = rawT * rawT * (3f - 2f * rawT)
                val inv = 1f - rawT
                val easeOutCubic = 1f - inv * inv * inv
                val eased = 0.35f * smoothStep + 0.65f * easeOutCubic

                val nextZoom = if (rawT >= 1f) {
                    zoomRampTargetRatio
                } else {
                    kotlin.math.exp(lnStart + (lnTarget - lnStart) * eased).toFloat()
                        .coerceIn(desc.minZoom, desc.maxZoom)
                }

                applyZoomStepOnly(nextZoom)
                onProgress?.invoke(currentZoom)

                if (rawT < 1f) {
                    cameraHandler?.postDelayed(this, 16L)
                } else {
                    zoomRampRunnable = null
                    isZoomAnimating = false
                    applyAllRequestParameters()
                    onComplete?.invoke(currentZoom)
                }
            }
        }

        zoomRampRunnable = stepRunnable
        handler.post(stepRunnable)
    }

    fun cancelZoomAnimation() {
        val existing = zoomRampRunnable ?: run {
            isZoomAnimating = false
            return
        }
        zoomRampRunnable = null
        isZoomAnimating = false
        cameraHandler?.removeCallbacks(existing)
    }

    private fun updateActivePhysicalLens(desc: CameraDescriptor) {
        // Lacak lensa fisik multi-camera aktif tanpa membuat ulang session (HAL switch via CONTROL_ZOOM_RATIO)
        if (desc.isLogicalMultiCamera && desc.zoomPresets.isNotEmpty()) {
            val matched = desc.zoomPresets
                .filter { it.physicalCameraId != null && currentZoom >= it.ratio * 0.92f }
                .maxByOrNull { it.ratio }
            activePhysicalLensId = matched?.physicalCameraId
        } else {
            activePhysicalLensId = desc.cameraId
        }
    }

    private fun applyZoomStepOnly(zoomRatio: Float) {
        val desc = activeDescriptor ?: return
        val chars = activeCharacteristics ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return

        currentZoom = zoomRatio.coerceIn(desc.minZoom, desc.maxZoom)
        updateActivePhysicalLens(desc)
        if (!hasActiveFaceTrack) {
            framingZoom = currentZoom.coerceAtLeast(1.0f)
        }
        applyZoomToBuilder(
            builder = builder,
            chars = chars,
            zoom = currentZoom,
            panCenterX = 0.5f,
            panCenterY = 0.5f
        )
        try {
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, cameraHandler)
        } catch (_: Exception) {
        }
    }

    private fun applyNoiseReductionToBuilder(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        isStillCapture: Boolean
    ) {
        val available = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: return
        val desired = when (settings.denoiseMode) {
            "OFF" -> CameraMetadata.NOISE_REDUCTION_MODE_OFF
            "STRONG" -> if (isStillCapture && available.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            } else {
                CameraMetadata.NOISE_REDUCTION_MODE_FAST
            }
            "LIGHT" -> CameraMetadata.NOISE_REDUCTION_MODE_FAST
            else -> if (isStillCapture && available.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            } else {
                CameraMetadata.NOISE_REDUCTION_MODE_FAST
            }
        }
        val modeToSet = when {
            available.contains(desired) -> desired
            available.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST) -> CameraMetadata.NOISE_REDUCTION_MODE_FAST
            available.contains(CameraMetadata.NOISE_REDUCTION_MODE_OFF) -> CameraMetadata.NOISE_REDUCTION_MODE_OFF
            else -> return
        }
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, modeToSet)
    }

    private fun applyZoomToBuilder(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        zoom: Float,
        panCenterX: Float = 0.5f,
        panCenterY: Float = 0.5f
    ) {
        val isPanned = kotlin.math.abs(panCenterX - 0.5f) > 0.005f || kotlin.math.abs(panCenterY - 0.5f) > 0.005f
        if (!isPanned && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (range != null) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.coerceIn(range.lower, range.upper))
                return
            }
        }
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val maxDigital = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4.0f
        val safeZoom = zoom.coerceIn(1.0f, maxDigital.coerceAtLeast(1.0f))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (range != null) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f.coerceIn(range.lower, range.upper))
            }
        }
        val cropW = (activeArray.width() / safeZoom).toInt().coerceIn(1, activeArray.width())
        val cropH = (activeArray.height() / safeZoom).toInt().coerceIn(1, activeArray.height())
        val desiredLeft = (panCenterX * activeArray.width() - cropW * 0.5f).toInt()
        val desiredTop = (panCenterY * activeArray.height() - cropH * 0.5f).toInt()
        val left = desiredLeft.coerceIn(0, (activeArray.width() - cropW).coerceAtLeast(0))
        val top = desiredTop.coerceIn(0, (activeArray.height() - cropH).coerceAtLeast(0))
        builder.set(
            CaptureRequest.SCALER_CROP_REGION,
            Rect(
                activeArray.left + left,
                activeArray.top + top,
                activeArray.left + left + cropW,
                activeArray.top + top + cropH
            )
        )
    }

    private fun applyFlashToBuilder(
        builder: CaptureRequest.Builder,
        desc: CameraDescriptor,
        isCapture: Boolean
    ) {
        if (!desc.supportsFlash) {
            builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            return
        }
        when (currentFlash) {
            FlashMode.OFF -> {
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            }
            FlashMode.TORCH -> {
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
            }
            FlashMode.ON -> {
                if (isCapture) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                    builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_SINGLE)
                } else {
                    builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                }
            }
            FlashMode.AUTO -> {
                if (isCapture) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
                }
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            }
        }
    }

    private fun buildMeteringRegion(
        normX: Float,
        normY: Float,
        sensorRect: Rect
    ): Array<MeteringRectangle> {
        val cx = (normX.coerceIn(0f, 1f) * sensorRect.width()).toInt()
        val cy = (normY.coerceIn(0f, 1f) * sensorRect.height()).toInt()
        val half = 150
        val rect = Rect(
            (cx - half).coerceAtLeast(0),
            (cy - half).coerceAtLeast(0),
            (cx + half).coerceAtMost(sensorRect.width()),
            (cy + half).coerceAtMost(sensorRect.height())
        )
        return arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
    }

    private fun applyAeAfLockToBuilder(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics,
        caps: ProCapabilities,
        isProManualFocus: Boolean,
        isProManualSensor: Boolean
    ) {
        if (!isProManualSensor) {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, isAeAfLocked)
        }
        if (isAeAfLocked) {
            val region = lockedMeteringRegion
            if (region != null) {
                val maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                val maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
                if (maxAfRegions > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                if (maxAeRegions > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, region)
            }
            if (!isProManualFocus) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            }
            if (!isProManualSensor && caps.evRange.lower != caps.evRange.upper) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    proState.evIndex.coerceIn(caps.evRange.lower, caps.evRange.upper)
                )
            }
        }
    }

    /**
     * Tap-to-focus & Tap-to-expose di koordinat normalisasi [0f..1f].
     * Otomatis membuka kunci AE/AF bila sebelumnya sedang terkunci.
     */
    fun triggerTapFocusAndExpose(normX: Float, normY: Float) {
        val chars = activeCharacteristics ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val sensorRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return

        isAeAfLocked = false
        lockedMeteringRegion = null
        val region = buildMeteringRegion(normX, normY, sensorRect)

        val maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAfRegions > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, region)
        if (maxAeRegions > 0) builder.set(CaptureRequest.CONTROL_AE_REGIONS, region)

        val isProManualFocus = currentMode == CameraMode.PRO && !proState.focusAuto
        val isProManualSensor = currentMode == CameraMode.PRO && (!proState.isoAuto || !proState.shutterAuto)
        if (!isProManualSensor) {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
        }
        if (!isProManualFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
        }
        if (!isProManualSensor) {
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
        }

        try {
            session.capture(builder.build(), null, cameraHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, cameraHandler)
        } catch (_: Exception) {
        }
    }

    /**
     * Kunci AE/AF (Auto Exposure & Auto Focus Lock) pada koordinat normalisasi [0f..1f]
     * saat pengguna menekan & menahan (long-press) area live view.
     */
    fun lockAeAf(normX: Float, normY: Float) {
        val chars = activeCharacteristics ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        val caps = activeProCaps ?: return
        val sensorRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return

        val region = buildMeteringRegion(normX, normY, sensorRect)
        lockedMeteringRegion = region
        isAeAfLocked = true

        val isProManualFocus = currentMode == CameraMode.PRO && !proState.focusAuto
        val isProManualSensor = currentMode == CameraMode.PRO && (!proState.isoAuto || !proState.shutterAuto)

        applyAeAfLockToBuilder(
            builder = builder,
            chars = chars,
            caps = caps,
            isProManualFocus = isProManualFocus,
            isProManualSensor = isProManualSensor
        )
        if (!isProManualFocus) {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
        }
        builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)

        try {
            session.capture(builder.build(), null, cameraHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), repeatingCaptureCallback, cameraHandler)
        } catch (_: Exception) {
        }
    }

    /**
     * Melepas kunci AE/AF dan mengembalikan autofocus & exposure ke mode kontinu otomatis.
     */
    fun unlockAeAf() {
        val hadLock = isAeAfLocked || lockedMeteringRegion != null
        isAeAfLocked = false
        lockedMeteringRegion = null
        if (!hadLock) return

        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
            session.capture(builder.build(), null, cameraHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
        } catch (_: Exception) {
        }
        applyAllRequestParameters()
    }

    /**
     * Atur kompensasi eksposur (brightness / EV) dari slider ikon matahari di live view.
     * Status kunci AE/AF tetap dipertahankan agar pengguna bisa mengatur terang/gelap saat terkunci.
     */
    fun setExposureCompensationIndex(evIdx: Int): Int {
        val caps = activeProCaps ?: return proState.evIndex
        val clamped = if (caps.evRange.lower != caps.evRange.upper) {
            evIdx.coerceIn(caps.evRange.lower, caps.evRange.upper)
        } else {
            0
        }
        proState = proState.copy(evIndex = clamped)
        applyAllRequestParameters()
        return clamped
    }

    /**
     * Mengambil foto cepat (mendukung foto biasa, Pro + RAW DNG, dan snapshot saat rekam video).
     */
    fun takePhoto() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val desc = activeDescriptor ?: return
        val chars = activeCharacteristics ?: return
        val jpegReader = jpegImageReader ?: return

        val caps = activeProCaps ?: return
        if (isRecordingVideo.get() && !desc.supportsConcurrentStillInVideo) {
            listener.onCameraMessage("Perangkat ini tidak mendukung ambil foto saat merekam video.")
            return
        }

        val queueNow = activeSaveCount.get()
        if (queueNow >= 6) {
            listener.onCameraMessage("Antrean pemrosesan penuh ($queueNow foto), tunggu sebentar...")
            return
        }

        try {
            val template = if (isRecordingVideo.get()) {
                CameraDevice.TEMPLATE_VIDEO_SNAPSHOT
            } else {
                CameraDevice.TEMPLATE_STILL_CAPTURE
            }
            val wantRawCapture = currentMode == CameraMode.PRO && proState.saveRawDng && rawImageReader != null
            val captureBuilder = device.createCaptureRequest(template).apply {
                addTarget(jpegReader.surface)
                if (wantRawCapture) {
                    addTarget(rawImageReader!!.surface)
                }
                set(CaptureRequest.JPEG_ORIENTATION, orientationHelper.computeJpegOrientation(chars))
                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }

            val isProManualSensor = currentMode == CameraMode.PRO && (!proState.isoAuto || !proState.shutterAuto)
            val useDynamicFramingCrop = autoFramingEnabled && (hasActiveFaceTrack || framingZoom > currentZoom + 0.02f)

            ProControls.applyToRequest(
                builder = captureBuilder,
                state = proState.copy(enabled = currentMode == CameraMode.PRO),
                caps = caps,
                isVideoMode = isRecordingVideo.get()
            )
            applyZoomToBuilder(
                builder = captureBuilder,
                chars = chars,
                zoom = if (useDynamicFramingCrop) framingZoom else currentZoom,
                panCenterX = if (useDynamicFramingCrop) framingCenterX else 0.5f,
                panCenterY = if (useDynamicFramingCrop) framingCenterY else 0.5f
            )
            applyFlashToBuilder(captureBuilder, desc, isCapture = true)
            applyNoiseReductionToBuilder(captureBuilder, chars, isStillCapture = true)
            applyNightModeToBuilder(captureBuilder, chars, caps, isStillCapture = true, isProManualSensor = isProManualSensor)
            applyAeAfLockToBuilder(
                builder = captureBuilder,
                chars = chars,
                caps = caps,
                isProManualFocus = currentMode == CameraMode.PRO && !proState.focusAuto,
                isProManualSensor = isProManualSensor
            )

            synchronized(captureTimeLock) {
                if (captureStartTimes.size >= 8) captureStartTimes.removeFirst()
                captureStartTimes.addLast(android.os.SystemClock.elapsedRealtime())
            }
            session.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    lastCaptureResult = result
                    if (wantRawCapture) {
                        synchronized(rawLock) {
                            while (pendingRawResults.size >= 4) {
                                pendingRawResults.removeFirst()
                            }
                            pendingRawResults.addLast(result)
                        }
                        trySavePendingRawIfReady(desc.cameraId, settings.aspectRatio)
                    }
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    listener.onCameraMessage("Pengambilan foto gagal, silakan coba lagi.")
                }
            }, cameraHandler)
        } catch (e: Exception) {
            listener.onCameraMessage("Gagal mengambil foto: ${e.localizedMessage ?: "error"}")
        }
    }

    private fun handleCapturedJpegImage(image: Image, cameraId: String, aspect: AspectRatioOption) {
        val imageReadyMs = android.os.SystemClock.elapsedRealtime()
        val captureStartMs = synchronized(captureTimeLock) {
            captureStartTimes.removeFirstOrNull() ?: imageReadyMs
        }
        val captureDurationMs = (imageReadyMs - captureStartMs).coerceAtLeast(0L)
        val imgW = image.width
        val imgH = image.height

        val rawJpegBytes = try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            bytes
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { image.close() }
        } ?: return

        val resultSnapshot = lastCaptureResult
        val applyFlatField = flatFieldEnabled
        val profile = if (applyFlatField) {
            flatFieldRepo.getActiveProfile(cameraId, aspect.name)
        } else null

        val dnMode = settings.denoiseMode
        val dnStrength = settings.denoiseStrength
        val dnActive = dnMode != "OFF" && dnStrength > 0
        val cropToSquare = aspect == AspectRatioOption.RATIO_1_1
        val outputName = "BIBI_${fileNameTimeFormat.format(Date())}.jpg"
        val tempKey = "tmp_${System.nanoTime()}"

        // 1. Daftarkan placeholder "memproses" segera di galeri + buat thumbnail cepat (<15ms)
        mediaRepo.enqueuePendingPhoto(
            tempKey = tempKey,
            displayName = outputName,
            previewBitmap = null,
            width = imgW,
            height = imgH
        )
        val pendingNow = activeSaveCount.incrementAndGet()
        listener.onProcessingQueueChanged(pendingNow)

        ioScope.launch {
            try {
                val thumbOpts = BitmapFactory.Options().apply { inSampleSize = 8 }
                val rawThumb = BitmapFactory.decodeByteArray(rawJpegBytes, 0, rawJpegBytes.size, thumbOpts)
                if (rawThumb != null) {
                    val exifOri = runCatching {
                        androidx.exifinterface.media.ExifInterface(
                            java.io.ByteArrayInputStream(rawJpegBytes)
                        ).getAttributeInt(
                            androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                            androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                        )
                    }.getOrDefault(androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL)
                    val uprightThumb = applyExifTransform(rawThumb, exifOri)
                    listener.onQuickThumbnailReady(uprightThumb)
                    mediaRepo.updatePendingPreview(tempKey, uprightThumb)
                }
            } catch (_: Throwable) {
            }
        }

        // 2. Proses di background dengan batas paralel aman (Semaphore) agar shutter bebas blokir & bebas OOM
        val isoVal = resultSnapshot?.get(CaptureResult.SENSOR_SENSITIVITY)
        val expNsVal = resultSnapshot?.get(CaptureResult.SENSOR_EXPOSURE_TIME)

        saveScope.launch {
            val timings = ProcessingTimings(
                captureMs = captureDurationMs,
                width = imgW,
                height = imgH
            )
            processingPermit.acquire()
            try {
                val totalStartMs = android.os.SystemClock.elapsedRealtime()
                var processedOk = true
                val activeBokeh = bokehConfig.takeIf { it.isActive }
                val didProcessPixels = cropToSquare || profile != null || dnActive || activeBokeh != null

                val finalBytes = try {
                    FlatFieldProcessor.processJpegSinglePass(
                        rawJpegBytes = rawJpegBytes,
                        profile = profile,
                        cropToSquare = cropToSquare,
                        denoiseMode = dnMode,
                        denoiseStrength = dnStrength,
                        extraIso = isoVal,
                        extraExposureNs = expNsVal,
                        flatFieldApplied = profile != null,
                        bokehConfig = activeBokeh,
                        timings = timings
                    )
                } catch (_: OutOfMemoryError) {
                    System.gc()
                    processedOk = false
                    stripIccProfile(rawJpegBytes)
                } catch (_: Exception) {
                    processedOk = false
                    stripIccProfile(rawJpegBytes)
                }

                val tSave = android.os.SystemClock.elapsedRealtime()
                val savedUri = withContext(Dispatchers.IO) {
                    mediaRepo.saveJpeg(
                        jpegBytes = finalBytes,
                        iso = isoVal,
                        exposureNs = expNsVal,
                        flatFieldApplied = processedOk && profile != null,
                        alreadyIccStripped = true,
                        exifAlreadyStamped = processedOk && didProcessPixels,
                        fileNameOverride = outputName
                    )
                }
                timings.saveMs = android.os.SystemClock.elapsedRealtime() - tSave
                timings.totalMs = captureDurationMs + (android.os.SystemClock.elapsedRealtime() - totalStartMs)
                timings.log("BibiCamPerf")

                mediaRepo.completePendingPhoto(tempKey)

                if (savedUri != null) {
                    val tags = mutableListOf<String>()
                    if (profile != null) tags.add("Flat Field")
                    if (dnActive) tags.add("Denoise")
                    if (activeBokeh != null) tags.add("Bokeh ${activeBokeh.style.label}")
                    val msg = when {
                        !processedOk -> "Tersimpan (mode hemat memori)"
                        tags.isNotEmpty() -> "Tersimpan (${tags.joinToString(" + ")})"
                        else -> "Tersimpan"
                    }
                    listener.onMediaSaved(savedUri, isVideo = false, message = msg)
                } else {
                    listener.onCameraMessage("Gagal menyimpan foto ke penyimpanan.")
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                val fallbackUri = runCatching {
                    withContext(Dispatchers.IO) {
                        mediaRepo.saveJpeg(rawJpegBytes, null, null, false, fileNameOverride = outputName)
                    }
                }.getOrNull()
                mediaRepo.completePendingPhoto(tempKey)
                if (fallbackUri != null) {
                    listener.onMediaSaved(fallbackUri, isVideo = false, message = "Tersimpan (asli, memori terbatas)")
                } else {
                    listener.onCameraMessage("Memori penuh saat menyimpan foto.")
                }
            } catch (_: Exception) {
                val fallbackUri = runCatching {
                    withContext(Dispatchers.IO) {
                        mediaRepo.saveJpeg(rawJpegBytes, null, null, false, fileNameOverride = outputName)
                    }
                }.getOrNull()
                mediaRepo.completePendingPhoto(tempKey)
                if (fallbackUri != null) {
                    listener.onMediaSaved(fallbackUri, isVideo = false, message = "Tersimpan (asli)")
                } else {
                    listener.onCameraMessage("Gagal menyimpan foto ke penyimpanan.")
                }
            } finally {
                processingPermit.release()
                val remaining = activeSaveCount.decrementAndGet()
                listener.onProcessingQueueChanged(remaining)
            }
        }
    }

    private fun applyExifTransform(src: Bitmap, exifOrientation: Int): Bitmap {
        val matrix = android.graphics.Matrix()
        val needsTransform = when (exifOrientation) {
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
        if (!needsTransform) return src
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true).also {
            if (it !== src) src.recycle()
        }
    }

    // Crop 1:1 kini digabung langsung di FlatFieldProcessor.processJpegSinglePass
    // sehingga tidak ada lagi decode & encode JPEG ganda.

    private fun trySavePendingRawIfReady(cameraId: String, aspect: AspectRatioOption) {
        val chars = activeCharacteristics ?: return
        val pair: Pair<Image, TotalCaptureResult>? = synchronized(rawLock) {
            if (pendingRawImages.isEmpty() || pendingRawResults.isEmpty()) null
            else pendingRawImages.removeFirst() to pendingRawResults.removeFirst()
        }
        val (rawImg, result) = pair ?: return
        val profile = if (flatFieldEnabled) flatFieldRepo.getActiveProfile(cameraId, aspect.name) else null

        saveScope.launch {
            try {
                // Terapkan gain map Bayer ke buffer RAW 16-bit sebelum DngCreator menulis file
                if (profile != null) {
                    FlatFieldProcessor.applyToRawBayerImage(rawImg, chars, profile)
                }
                val dngCreator = DngCreator(chars, result)
                dngCreator.setOrientation(
                    mediaRepo.degreesToExifOrientation(orientationHelper.computeJpegOrientation(chars))
                )
                val out = ByteArrayOutputStream()
                dngCreator.writeImage(out, rawImg)
                dngCreator.close()
                mediaRepo.saveDng(out.toByteArray())
            } catch (_: Throwable) {
            } finally {
                runCatching { rawImg.close() }
            }
        }
    }

    /**
     * Memulai perekaman video dengan MediaRecorder + MediaStore output.
     */
    fun startVideoRecording(surfaceTexture: SurfaceTexture, hasAudioPermission: Boolean) {
        val device = cameraDevice ?: return
        val desc = activeDescriptor ?: return
        val chars = activeCharacteristics ?: return
        if (isRecordingVideo.get()) return

        val videoSize = inventory.getSupportedVideoSizes(desc.cameraId)
            .firstOrNull { it.height == settings.videoResolutionHeight }
            ?: inventory.getSupportedVideoSizes(desc.cameraId).firstOrNull()
            ?: Size(1920, 1080)
        val fps = settings.videoFps
        val recordAudio = settings.videoMicEnabled && hasAudioPermission

        val prepared = mediaRepo.createPendingVideoFileDescriptor() ?: run {
            listener.onCameraMessage("Gagal membuat file video di penyimpanan.")
            return
        }
        activeVideoUri = prepared.first
        activeVideoPfd = prepared.second

        try {
            mediaRecorder = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }).apply {
                if (recordAudio) setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(prepared.second.fileDescriptor)
                setVideoEncodingBitRate(if (videoSize.height >= 2160) 35_000_000 else 14_000_000)
                setVideoFrameRate(fps)
                setVideoSize(videoSize.width, videoSize.height)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (recordAudio) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(128_000)
                    setAudioSamplingRate(48_000)
                }
                setOrientationHint(orientationHelper.computeJpegOrientation(chars))
                prepare()
            }

            if (surfaceTexture.isReleased) {
                stopVideoRecordingInternal()
                return
            }
            captureSession?.close()
            captureSession = null
            surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            previewSurface?.release()
            val pSurface = Surface(surfaceTexture)
            if (!pSurface.isValid) {
                pSurface.release()
                stopVideoRecordingInternal()
                return
            }
            previewSurface = pSurface
            val recorderSurface = mediaRecorder!!.surface

            val surfaces = mutableListOf(pSurface, recorderSurface)
            // Focus Peaking kini berjalan 100% di GPU (OpenGL ES 3.0), jadi YUV analysis hanya diperlukan saat Histogram aktif.
            val attachAnalysisInVideo = analysisImageReader != null && settings.histogramEnabled
            if (attachAnalysisInVideo) {
                surfaces.add(analysisImageReader!!.surface)
            } else if (desc.supportsConcurrentStillInVideo && jpegImageReader != null) {
                surfaces.add(jpegImageReader!!.surface)
            }

            previewRequestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(previewSurface!!)
                addTarget(recorderSurface)
                if (attachAnalysisInVideo) {
                    addTarget(analysisImageReader!!.surface)
                }
            }

            @Suppress("DEPRECATION")
            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    applyAllRequestParameters()
                    try {
                        mediaRecorder?.start()
                        isRecordingVideo.set(true)
                        listener.onVideoRecordingChanged(true)
                    } catch (e: Exception) {
                        listener.onCameraMessage("Gagal memulai rekaman: ${e.localizedMessage}")
                        stopVideoRecordingInternal()
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    listener.onCameraMessage("Konfigurasi sesi video tidak didukung untuk resolusi/FPS ini.")
                    stopVideoRecordingInternal()
                }
            }, cameraHandler)
        } catch (e: Exception) {
            listener.onCameraMessage("Gagal menyiapkan perekam video: ${e.localizedMessage}")
            stopVideoRecordingInternal()
        }
    }

    fun stopVideoRecording(surfaceTexture: SurfaceTexture) {
        if (!isRecordingVideo.get()) return
        val savedUri = stopVideoRecordingInternal()
        if (savedUri != null) {
            mediaRepo.finalizePendingVideo(savedUri)
            listener.onMediaSaved(savedUri, isVideo = true, message = "Video tersimpan")
        }
        createCaptureSession(surfaceTexture)
    }

    private fun stopVideoRecordingInternal(): Uri? {
        val uri = activeVideoUri
        activeVideoUri = null
        val wasRecording = isRecordingVideo.getAndSet(false)
        try {
            if (wasRecording) mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null
        try {
            activeVideoPfd?.close()
        } catch (_: Exception) {
        }
        activeVideoPfd = null
        listener.onVideoRecordingChanged(false)
        return if (wasRecording) uri else null
    }

    /**
     * Memulai pengambilan 12 frame sampel untuk kalibrasi Flat Field.
     */
    fun startFlatFieldCalibration(profileName: String) {
        val desc = activeDescriptor
        if (desc == null) {
            listener.onCalibrationFailed("Kamera belum siap untuk kalibrasi.")
            return
        }
        calibrationProfileName = profileName.ifBlank { "Kalibrasi ${desc.cameraId}" }
        calibrationCount.set(0)
        calibrationAccumulator = FlatFieldProcessor.CalibrationAccumulator(gridW = 33, gridH = 25)
        isCalibrating.set(true)
        listener.onCalibrationProgress(0, calibrationTargetFrames)
    }

    private fun processAnalysisFrame(image: Image, cameraId: String, aspect: AspectRatioOption) {
        try {
            // 1. Jika sedang kalibrasi Flat Field, kumpulkan sampel YUV -> RGB per grid
            if (isCalibrating.get()) {
                val acc = calibrationAccumulator
                if (acc != null) {
                    acc.accumulateYuvFrame(image)
                    val done = calibrationCount.incrementAndGet()
                    listener.onCalibrationProgress(done, calibrationTargetFrames)
                    if (done >= calibrationTargetFrames) {
                        isCalibrating.set(false)
                        val name = calibrationProfileName
                        ioScope.launch {
                            val profile = acc.buildProfile(
                                name = name,
                                cameraId = cameraId,
                                aspectKey = aspect.name
                            )
                            flatFieldRepo.saveAndActivateProfile(profile)
                            listener.onCalibrationCompleted(profile)
                        }
                    }
                }
                return
            }

            // 2. Histogram luma ringan (Focus Peaking kini diproses 100% di GPU lewat OpenGL ES 3.0 shader)
            if (!settings.histogramEnabled) return
            val hist = focusPeakingProcessor.computeLumaHistogram(image)
            listener.onAnalysisResult(null, hist)
        } finally {
            image.close()
        }
    }
}
