package com.bibicam.app.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import kotlin.math.abs

enum class AspectRatioOption(val label: String, val ratio: Double) {
    RATIO_4_3("4:3", 4.0 / 3.0),
    RATIO_16_9("16:9", 16.0 / 9.0),
    RATIO_1_1("1:1", 1.0),
    MAX_SENSOR("MAX", -1.0)
}

data class ZoomPreset(
    val label: String,
    val ratio: Float,
    val physicalCameraId: String? = null,
    val equivalentFocalMm: Int = 24
)

data class CameraDescriptor(
    val cameraId: String,
    val facing: Int,
    val hardwareLevel: Int,
    val sensorOrientation: Int,
    val isLogicalMultiCamera: Boolean,
    val physicalIds: List<String>,
    val minZoom: Float,
    val maxZoom: Float,
    val zoomPresets: List<ZoomPreset>,
    val supportsRaw: Boolean,
    val supportsFlash: Boolean,
    val supportsManualSensor: Boolean,
    val supportsManualFocus: Boolean,
    val supportsVideoStabilization: Boolean,
    val supportsOis: Boolean,
    val supportsConcurrentStillInVideo: Boolean,
    val focalLengthMm: Float,
    val equivalentFocalMm: Int = 24
)

/**
 * Menginventarisasi SEMUA camera ID yang valid (logical + physical API 28+),
 * memfilter ID rusak/tidak kompatibel agar tidak pernah memunculkan "unknown camera id".
 */
class CameraInventory(private val cameraManager: CameraManager) {

    fun discoverCameras(): List<CameraDescriptor> {
        val result = mutableListOf<CameraDescriptor>()
        val ids = try {
            cameraManager.cameraIdList
        } catch (_: Exception) {
            emptyArray()
        }

        for (id in ids) {
            val descriptor = inspectCameraSafely(id)
            if (descriptor != null) {
                result.add(descriptor)
            }
        }
        return result
    }

    fun inspectCameraSafely(cameraId: String): CameraDescriptor? {
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)
            if (jpegSizes.isNullOrEmpty()) return null

            val facing = chars.get(CameraCharacteristics.LENS_FACING)
                ?: CameraCharacteristics.LENS_FACING_BACK
            val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: IntArray(0)

            val isLogical = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
            val physicalIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                chars.physicalCameraIds.toList()
            } else {
                emptyList()
            }

            val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1.0f, 1.0f)
            } else {
                val maxDigital = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f)
                    .coerceAtLeast(1.0f)
                Range(1.0f, maxDigital)
            }

            val supportsRaw = capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) &&
                !map.getOutputSizes(ImageFormat.RAW_SENSOR).isNullOrEmpty()
            val supportsFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val supportsManualSensor = capabilities.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
            )
            val minFocusDist = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            val supportsManualFocus = minFocusDist > 0f &&
                (chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true)

            val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?: IntArray(0)
            val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?: IntArray(0)
            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val focal = focalLengths?.firstOrNull() ?: 4.2f
            val baseEqFocal = computeEquivalentFocalLength35mm(chars, focal)

            val lensStops = if (isLogical && physicalIds.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                discoverLogicalLensStops(physicalIds, baseEqFocal, zoomRange.lower, zoomRange.upper)
            } else {
                emptyList()
            }

            val presets = buildZoomPresets(zoomRange.lower, zoomRange.upper, baseEqFocal, lensStops)
            val concurrentStill = hwLevel != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY

            CameraDescriptor(
                cameraId = cameraId,
                facing = facing,
                hardwareLevel = hwLevel,
                sensorOrientation = sensorOrientation,
                isLogicalMultiCamera = isLogical,
                physicalIds = physicalIds,
                minZoom = zoomRange.lower,
                maxZoom = zoomRange.upper,
                zoomPresets = presets,
                supportsRaw = supportsRaw,
                supportsFlash = supportsFlash,
                supportsManualSensor = supportsManualSensor,
                supportsManualFocus = supportsManualFocus,
                supportsVideoStabilization = videoStabModes.contains(
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                ),
                supportsOis = oisModes.contains(
                    CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                ),
                supportsConcurrentStillInVideo = concurrentStill,
                focalLengthMm = focal,
                equivalentFocalMm = baseEqFocal
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun computeEquivalentFocalLength35mm(chars: CameraCharacteristics, focalMm: Float): Int {
        val physicalSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (physicalSize != null && physicalSize.width > 0f && physicalSize.height > 0f) {
            val sensorDiag = kotlin.math.hypot(physicalSize.width.toDouble(), physicalSize.height.toDouble())
            if (sensorDiag > 0.1) {
                val eq = focalMm * (43.266615 / sensorDiag)
                return kotlin.math.round(eq).toInt().coerceIn(10, 400)
            }
        }
        return kotlin.math.round(focalMm * 5.6f).toInt().coerceIn(12, 300)
    }

    private fun discoverLogicalLensStops(
        physicalIds: List<String>,
        mainEqFocal: Int,
        minZoom: Float,
        maxZoom: Float
    ): List<ZoomPreset> {
        val out = mutableListOf<ZoomPreset>()
        val safeMain = mainEqFocal.coerceAtLeast(14)
        for (pid in physicalIds) {
            try {
                val pChars = cameraManager.getCameraCharacteristics(pid)
                val pFocal = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                val pEq = computeEquivalentFocalLength35mm(pChars, pFocal)
                val rawRatio = (pEq.toFloat() / safeMain.toFloat()).coerceIn(minZoom, maxZoom)
                val snapped = when {
                    rawRatio < 0.78f -> rawRatio.coerceAtLeast(minZoom)
                    abs(rawRatio - 1f) < 0.14f -> 1.0f
                    else -> kotlin.math.round(rawRatio * 10f) / 10f
                }
                if (out.none { abs(it.ratio - snapped) < 0.18f }) {
                    out.add(ZoomPreset(formatZoomLabel(snapped), snapped, pid, pEq))
                }
            } catch (_: Exception) {
            }
        }
        return out.sortedBy { it.ratio }
    }

    private fun buildZoomPresets(
        minZoom: Float,
        maxZoom: Float,
        baseEqFocal: Int,
        logicalStops: List<ZoomPreset>
    ): List<ZoomPreset> {
        val presets = mutableListOf<ZoomPreset>()
        if (logicalStops.size >= 2) {
            presets.addAll(logicalStops)
        }
        if (minZoom <= 0.75f && presets.none { it.ratio <= 0.75f }) {
            val uw = if (minZoom <= 0.62f) 0.6f else minZoom
            presets.add(ZoomPreset(formatZoomLabel(uw), uw, null, kotlin.math.round(baseEqFocal * uw).toInt()))
        }
        if (presets.none { abs(it.ratio - 1.0f) < 0.12f }) {
            val r = 1.0f.coerceIn(minZoom, maxZoom)
            presets.add(ZoomPreset("1x", r, null, kotlin.math.round(baseEqFocal * r).toInt()))
        }
        if (maxZoom >= 2.0f && presets.none { abs(it.ratio - 2.0f) < 0.25f }) {
            presets.add(ZoomPreset("2x", 2.0f, null, kotlin.math.round(baseEqFocal * 2.0f).toInt()))
        }
        if (maxZoom >= 5.0f && presets.none { abs(it.ratio - 5.0f) < 0.45f }) {
            presets.add(ZoomPreset("5x", 5.0f, null, kotlin.math.round(baseEqFocal * 5.0f).toInt()))
        }
        if (maxZoom >= 10.0f && presets.none { abs(it.ratio - 10.0f) < 0.8f }) {
            presets.add(ZoomPreset("10x", 10.0f, null, kotlin.math.round(baseEqFocal * 10.0f).toInt()))
        }
        return presets.sortedBy { it.ratio }.distinctBy { it.label }
    }

    private fun formatZoomLabel(value: Float): String {
        return if (abs(value - value.toInt()) < 0.05f) {
            "${value.toInt()}x"
        } else {
            String.format(java.util.Locale.forLanguageTag("id-ID"), "%.1fx", value)
        }
    }

    /**
     * Memilih ukuran foto JPEG sesuai rasio atau resolusi maksimum sensor.
     */
    fun choosePhotoSize(cameraId: String, aspect: AspectRatioOption): Size {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(1920, 1080)
        val sizes = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        if (sizes.isEmpty()) return Size(1920, 1080)

        if (aspect == AspectRatioOption.MAX_SENSOR) {
            return sizes.maxBy { it.width.toLong() * it.height.toLong() }
        }

        val matching = sizes.filter { size ->
            val r = size.width.toDouble() / size.height.toDouble()
            abs(r - aspect.ratio) <= 0.08
        }
        return (if (matching.isNotEmpty()) matching else sizes)
            .maxBy { it.width.toLong() * it.height.toLong() }
    }

    /**
     * Memilih ukuran preview yang ringan (<= 1920px) dengan rasio sedekat mungkin ke foto.
     */
    fun choosePreviewSize(cameraId: String, targetRatio: Double, maxWidth: Int = 1920): Size {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(1280, 960)
        val sizes = map.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.toList().orEmpty()
        if (sizes.isEmpty()) return Size(1280, 960)

        val bounded = sizes.filter { it.width <= maxWidth && it.height <= maxWidth }
            .ifEmpty { sizes }

        return bounded.minBy { size ->
            val r = size.width.toDouble() / size.height.toDouble()
            val ratioPenalty = abs(r - targetRatio) * 1000.0
            val resPreference = -(size.width.toDouble() * size.height.toDouble()) / 5_000_000.0
            ratioPenalty + resPreference
        }
    }

    /**
     * Memilih ukuran YUV_420_888 yang didukung perangkat dengan rasio IDENTIK ke preview
     * (mis. 640x480 untuk 4:3, 640x360 / 720x405 untuk 16:9, 640x640 / 480x480 untuk 1:1)
     * agar overlay Focus Peaking tajam dan tepat menempel pada tepi objek.
     */
    fun chooseAnalysisSize(cameraId: String, targetRatio: Double, preferredWidth: Int = 800): Size {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(800, 600)
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        if (sizes.isEmpty()) return Size(800, 600)

        val candidates = sizes.filter { it.width in 560..1024 && it.height in 360..1024 }
            .ifEmpty { sizes.filter { it.width <= 1280 } }
            .ifEmpty { sizes }

        return candidates.minBy { size ->
            val r = size.width.toDouble() / size.height.toDouble()
            val ratioPenalty = abs(r - targetRatio) * 1000.0
            val widthPenalty = abs(size.width - preferredWidth) / 200.0
            ratioPenalty + widthPenalty
        }
    }

    /**
     * Mengembalikan daftar resolusi video yang benar-benar didukung perangkat (720p/1080p/4K).
     */
    fun getSupportedVideoSizes(cameraId: String): List<Size> {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        val all = map.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        val standardHeights = listOf(2160, 1080, 720)
        val found = mutableListOf<Size>()
        for (h in standardHeights) {
            val match = all.firstOrNull { it.height == h && abs(it.width.toDouble() / it.height - 16.0 / 9.0) < 0.08 }
            if (match != null) found.add(match)
        }
        return if (found.isNotEmpty()) found else all.take(3)
    }

    fun getSupportedFpsOptions(cameraId: String): List<Int> {
        val chars = cameraManager.getCameraCharacteristics(cameraId)
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return listOf(30)
        val maxFps = ranges.maxOfOrNull { it.upper } ?: 30
        val options = mutableListOf<Int>()
        if (ranges.any { it.lower <= 24 && it.upper >= 24 }) options.add(24)
        options.add(30)
        if (maxFps >= 60) options.add(60)
        return options.distinct()
    }
}
