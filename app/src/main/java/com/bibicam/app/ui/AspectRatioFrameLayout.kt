package com.bibicam.app.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * Container viewfinder yang mengunci rasio lebar:tinggi secara presisi di dalam area
 * layar di antara bar atas dan dock bawah. Mencegah preview TextureView maupun grid 3x3
 * tertarik (stretch) di layar tinggi 20:9.
 */
class AspectRatioFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var ratioWidth = 0
    private var ratioHeight = 0

    fun setAspectRatio(width: Int, height: Int) {
        if (width < 0 || height < 0) return
        if (ratioWidth == width && ratioHeight == height) return
        ratioWidth = width
        ratioHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val parentW = MeasureSpec.getSize(widthMeasureSpec)
        val parentH = MeasureSpec.getSize(heightMeasureSpec)

        if (ratioWidth == 0 || ratioHeight == 0 || parentW == 0 || parentH == 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }

        val targetW: Int
        val targetH: Int
        if (parentW.toLong() * ratioHeight <= parentH.toLong() * ratioWidth) {
            targetW = parentW
            targetH = (parentW.toLong() * ratioHeight / ratioWidth).toInt()
        } else {
            targetH = parentH
            targetW = (parentH.toLong() * ratioWidth / ratioHeight).toInt()
        }

        super.onMeasure(
            MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY)
        )
    }
}
