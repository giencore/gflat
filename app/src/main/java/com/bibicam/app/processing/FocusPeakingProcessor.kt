package com.bibicam.app.processing

import android.media.Image

/**
 * Analisator histogram luminansi real-time 64-bin dari stream YUV preview.
 * Catatan: Deteksi & render Focus Peaking telah dipindahkan sepenuhnya ke GPU
 * melalui shader OpenGL ES 3.0 di [FocusPeakingGlView] & [PreviewGlRenderer].
 */
class FocusPeakingProcessor {

    private val histogramBins = IntArray(64)

    fun computeLumaHistogram(image: Image): IntArray {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val buf = yPlane.buffer
        val limit = buf.limit()
        histogramBins.fill(0)

        for (y in 0 until h step 2) {
            val rowOffset = y * rowStride
            for (x in 0 until w step 2) {
                val pos = rowOffset + x * pixelStride
                if (pos < limit) {
                    val luma = buf.get(pos).toInt() and 0xFF
                    histogramBins[luma shr 2]++
                }
            }
        }
        return histogramBins.clone()
    }
}
