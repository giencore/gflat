package com.bibicam.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View

class FocusOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var peakingBitmap: Bitmap? = null
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val peakingPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        alpha = 255
        isDither = true
    }

    var showGrid: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 255, 255, 255)
        strokeWidth = 1.5f
    }

    private val focusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 158, 11)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }

    private var focusX = -1f
    private var focusY = -1f
    private var focusRingAlpha = 0

    fun updatePeakingBitmap(bitmap: Bitmap?) {
        peakingBitmap = bitmap
        invalidate()
    }

    fun showFocusRingAt(x: Float, y: Float) {
        focusX = x
        focusY = y
        focusRingAlpha = 255
        invalidate()
        removeCallbacks(hideFocusRunnable)
        postDelayed(hideFocusRunnable, 1200)
    }

    private val hideFocusRunnable = Runnable {
        focusRingAlpha = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        peakingBitmap?.let { bmp ->
            if (!bmp.isRecycled && width > 0 && height > 0) {
                // Center-crop srcRect agar overlay Focus Peaking presisi menempel di objek pada 4:3, 16:9, 1:1, MAX
                val bw = bmp.width.toFloat()
                val bh = bmp.height.toFloat()
                val viewRatio = width.toFloat() / height.toFloat()
                val bmpRatio = bw / bh
                if (bmpRatio > viewRatio) {
                    val cropW = (bh * viewRatio).toInt().coerceIn(1, bmp.width)
                    val left = (bmp.width - cropW) / 2
                    srcRect.set(left, 0, left + cropW, bmp.height)
                } else {
                    val cropH = (bw / viewRatio).toInt().coerceIn(1, bmp.height)
                    val top = (bmp.height - cropH) / 2
                    srcRect.set(0, top, bmp.width, top + cropH)
                }
                dstRect.set(0, 0, width, height)
                canvas.drawBitmap(bmp, srcRect, dstRect, peakingPaint)
            }
        }

        if (showGrid) {
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
            canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
        }

        if (focusRingAlpha > 0 && focusX >= 0f && focusY >= 0f) {
            focusRingPaint.alpha = focusRingAlpha
            canvas.drawCircle(focusX, focusY, 54f, focusRingPaint)
        }
    }
}
