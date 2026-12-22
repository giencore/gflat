package com.bibicam.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

class HistogramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bins: IntArray = IntArray(64)
    private val path = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 245, 158, 11)
        style = Paint.Style.FILL
    }
    private val bgPaint = Paint().apply {
        color = Color.argb(120, 10, 12, 16)
    }

    fun updateBins(newBins: IntArray) {
        bins = newBins
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRoundRect(0f, 0f, w, h, 10f, 10f, bgPaint)

        val maxVal = (bins.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
        val stepX = w / (bins.size - 1).coerceAtLeast(1)

        path.reset()
        path.moveTo(0f, h)
        for (i in bins.indices) {
            val x = i * stepX
            val y = h - (bins[i] / maxVal) * (h - 6f)
            path.lineTo(x, y)
        }
        path.lineTo(w, h)
        path.close()
        canvas.drawPath(path, fillPaint)
    }
}
