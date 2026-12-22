package com.bibicam.app.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.view.OrientationEventListener
import android.view.Surface
import kotlin.math.abs

/**
 * Menjaga akurasi orientasi foto/video serta animasi rotasi ikon UI
 * menggunakan OrientationEventListener dengan hysteresis agar tidak bergetar.
 */
class OrientationHelper(
    context: Context,
    private val onUiRotationChanged: (uiRotationDegrees: Float, deviceOrientation: Int) -> Unit
) {
    @Volatile
    var deviceOrientationDegrees: Int = 0
        private set

    private var lastReportedUiAngle: Float = 0f

    private val listener = object : OrientationEventListener(context.applicationContext) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            val snapped = snapOrientation(orientation, deviceOrientationDegrees)
            if (snapped != deviceOrientationDegrees) {
                deviceOrientationDegrees = snapped
                val uiAngle = when (snapped) {
                    90 -> 270f
                    180 -> 180f
                    270 -> 90f
                    else -> 0f
                }
                if (uiAngle != lastReportedUiAngle) {
                    lastReportedUiAngle = uiAngle
                    onUiRotationChanged(uiAngle, snapped)
                }
            }
        }
    }

    fun enable() {
        if (listener.canDetectOrientation()) {
            listener.enable()
        }
    }

    fun disable() {
        listener.disable()
    }

    /**
     * Menghitung JPEG_ORIENTATION / MediaRecorder orientationHint berdasarkan
     * sensorOrientation dan lensFacing (rumus resmi Android Camera2).
     */
    fun computeJpegOrientation(characteristics: CameraCharacteristics): Int {
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
            ?: CameraCharacteristics.LENS_FACING_BACK
        val device = deviceOrientationDegrees
        return if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation - device + 360) % 360
        } else {
            (sensorOrientation + device) % 360
        }
    }

    companion object {
        private const val HYSTERESIS_DEG = 12

        fun snapOrientation(raw: Int, current: Int): Int {
            val dist = minAngularDist(raw, current)
            if (dist < 45 + HYSTERESIS_DEG) return current
            return ((raw + 45) / 90 * 90) % 360
        }

        private fun minAngularDist(a: Int, b: Int): Int {
            val diff = abs(a - b) % 360
            return if (diff > 180) 360 - diff else diff
        }

        fun surfaceRotationToDegrees(surfaceRotation: Int): Int = when (surfaceRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }
}
