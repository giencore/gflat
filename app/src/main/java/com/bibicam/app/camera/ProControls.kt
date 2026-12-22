package com.bibicam.app.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.util.Range
import kotlin.math.ln
import kotlin.math.pow

data class ProCapabilities(
    val isoRange: Range<Int>?,
    val exposureTimeRangeNs: Range<Long>?,
    val minFocusDistance: Float,
    val evRange: Range<Int>,
    val evStep: Float,
    val supportsManualWb: Boolean,
    val supportsRaw: Boolean
)

data class ProState(
    val enabled: Boolean = false,
    val isoAuto: Boolean = true,
    val isoValue: Int = 200,
    val shutterAuto: Boolean = true,
    val shutterSpeedNs: Long = 1_000_000_000L / 125L,
    val wbAuto: Boolean = true,
    val wbKelvin: Int = 5500,
    val focusAuto: Boolean = true,
    val focusDistance: Float = 0.0f, // 0.0 = infinity
    val evIndex: Int = 0,
    val saveRawDng: Boolean = false
)

object ProControls {

    fun inspectCapabilities(chars: CameraCharacteristics): ProCapabilities {
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val manualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val isoRange = if (manualSensor) {
            chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        } else null
        val expRange = if (manualSensor) {
            chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        } else null
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val afOffSupported = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true
        val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
        val evStepRational = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
        val evStep = evStepRational?.toFloat() ?: 0.33f
        val awbOffSupported = chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ?.contains(CameraMetadata.CONTROL_AWB_MODE_OFF) == true
        val rawSupported = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)

        return ProCapabilities(
            isoRange = isoRange,
            exposureTimeRangeNs = expRange,
            minFocusDistance = if (afOffSupported) minFocus else 0f,
            evRange = evRange,
            evStep = evStep,
            supportsManualWb = awbOffSupported,
            supportsRaw = rawSupported
        )
    }

    fun applyToRequest(
        builder: CaptureRequest.Builder,
        state: ProState,
        caps: ProCapabilities,
        isVideoMode: Boolean
    ) {
        if (!state.enabled) {
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (isVideoMode) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            if (caps.evRange.lower != caps.evRange.upper) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    state.evIndex.coerceIn(caps.evRange.lower, caps.evRange.upper)
                )
            }
            return
        }

        // Manual ISO / Shutter Speed
        val useManualExposure = (!state.isoAuto || !state.shutterAuto) &&
            caps.isoRange != null && caps.exposureTimeRangeNs != null
        if (useManualExposure) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            val safeIso = state.isoValue.coerceIn(caps.isoRange!!.lower, caps.isoRange.upper)
            val safeExp = state.shutterSpeedNs.coerceIn(
                caps.exposureTimeRangeNs!!.lower,
                caps.exposureTimeRangeNs.upper.coerceAtMost(2_000_000_000L)
            )
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, safeIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, safeExp)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            if (caps.evRange.lower != caps.evRange.upper) {
                builder.set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    state.evIndex.coerceIn(caps.evRange.lower, caps.evRange.upper)
                )
            }
        }

        // Manual Focus
        if (!state.focusAuto && caps.minFocusDistance > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                state.focusDistance.coerceIn(0f, caps.minFocusDistance)
            )
        } else {
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (isVideoMode) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }

        // Manual White Balance (Kelvin -> RggbChannelVector)
        if (!state.wbAuto && caps.supportsManualWb) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_MODE,
                CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
            )
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, kelvinToRggbGains(state.wbKelvin))
            builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, IDENTITY_TRANSFORM)
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }
    }

    /**
     * Konversi suhu warna Kelvin (2400K-8000K) ke RggbChannelVector menggunakan
     * pendekatan Tanner Helland yang distabilkan untuk Camera2 pipeline.
     */
    fun kelvinToRggbGains(kelvin: Int): RggbChannelVector {
        val temp = kelvin.coerceIn(2400, 8000) / 100.0
        val red = if (temp <= 66.0) {
            255.0
        } else {
            (329.698727446 * (temp - 60.0).pow(-0.1332047592)).coerceIn(0.0, 255.0)
        }
        val green = if (temp <= 66.0) {
            (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(0.0, 255.0)
        } else {
            (288.1221695283 * (temp - 60.0).pow(-0.0755148492)).coerceIn(0.0, 255.0)
        }
        val blue = when {
            temp >= 66.0 -> 255.0
            temp <= 19.0 -> 0.0
            else -> (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(0.0, 255.0)
        }

        // Gain kompensasi terhadap warna lampu (invers ternormalisasi ke kanal hijau)
        val rGain = (red / green.coerceAtLeast(1.0)).toFloat().coerceIn(0.6f, 2.8f)
        val bGain = (blue / green.coerceAtLeast(1.0)).toFloat().coerceIn(0.6f, 2.8f)
        return RggbChannelVector(rGain, 1.0f, 1.0f, bGain)
    }

    fun formatShutterSpeed(ns: Long): String {
        if (ns <= 0L) return "Auto"
        val sec = ns / 1_000_000_000.0
        return if (sec >= 0.5) {
            String.format("%.1fs", sec)
        } else {
            val denom = (1.0 / sec).toInt().coerceAtLeast(1)
            "1/${denom}s"
        }
    }

    private val IDENTITY_TRANSFORM = ColorSpaceTransform(
        intArrayOf(1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1)
    )
}
