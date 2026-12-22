package com.bibicam.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.OverScroller
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.ViewCompat

class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    private val baseMatrix = Matrix()
    private val supportMatrix = Matrix()
    private val combinedMatrix = Matrix()
    private val displayRect = RectF()
    private val matrixValues = FloatArray(9)

    private var currentScale = 1f
    private val minScale = 1f
    private val minOverScale = 0.85f
    private val maxScale = 4.5f
    private val doubleTapScale = 2.6f

    private val lastTouch = PointF()
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var isDragging = false
    private var isZoomAnimating = false
    private var justDoubleTapped = false

    private val scroller = OverScroller(context, DecelerateInterpolator(1.2f))
    private var zoomAnimator: ValueAnimator? = null
    private var lastFlingX = 0
    private var lastFlingY = 0

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelAnimations()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (factor.isNaN() || factor.isInfinite() || factor <= 0f) return false
                val targetScale = (currentScale * factor).coerceIn(minOverScale, maxScale)
                val applied = targetScale / currentScale
                currentScale = targetScale
                supportMatrix.postScale(applied, applied, detector.focusX, detector.focusY)
                applyCombinedMatrix(constrain = currentScale >= minScale)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (currentScale < minScale) {
                    animateSupportReset()
                }
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                cancelAnimations()
                justDoubleTapped = true
                parent?.requestDisallowInterceptTouchEvent(true)
                if (currentScale > 1.25f) {
                    animateSupportReset()
                } else {
                    animateZoomTo(doubleTapScale, e.x, e.y)
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (currentScale <= 1.02f || scaleDetector.isInProgress) return false
                val rect = computeDisplayRect() ?: return false
                val vw = width.toFloat()
                val vh = height.toFloat()

                val maxX = ((rect.width() - vw).coerceAtLeast(0f)).toInt()
                val maxY = ((rect.height() - vh).coerceAtLeast(0f)).toInt()
                val startX = (-rect.left).coerceIn(0f, maxX.toFloat()).toInt()
                val startY = (-rect.top).coerceIn(0f, maxY.toFloat()).toInt()

                lastFlingX = startX
                lastFlingY = startY
                scroller.fling(
                    startX, startY,
                    (-velocityX).toInt(), (-velocityY).toInt(),
                    0, maxX,
                    0, maxY,
                    0, 0
                )
                ViewCompat.postInvalidateOnAnimation(this@ZoomableImageView)
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
        isFocusable = true
        cropToPadding = true
        outlineProvider = ViewOutlineProvider.BOUNDS
        clipToOutline = true
        scaleDetector.isQuickScaleEnabled = false
    }

    override fun onDraw(canvas: Canvas) {
        val saveCount = canvas.save()
        canvas.clipRect(0, 0, width, height)
        super.onDraw(canvas)
        canvas.restoreToCount(saveCount)
    }

    override fun setImageBitmap(bm: android.graphics.Bitmap?) {
        super.setImageBitmap(bm)
        fitImageToCenter()
    }

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        fitImageToCenter()
    }

    fun resetZoom(animate: Boolean = false) {
        cancelAnimations()
        if (animate && currentScale > 1.02f) {
            animateSupportReset()
            return
        }
        currentScale = 1f
        supportMatrix.reset()
        applyCombinedMatrix(constrain = false)
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun animateZoomTo(targetScale: Float, focusX: Float, focusY: Float) {
        val startScale = currentScale.coerceAtLeast(0.5f)
        var prevScale = startScale
        isZoomAnimating = true
        zoomAnimator?.cancel()
        zoomAnimator = ValueAnimator.ofFloat(startScale, targetScale).apply {
            duration = 260L
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { anim ->
                val s = anim.animatedValue as Float
                val factor = s / prevScale
                prevScale = s
                currentScale = s
                supportMatrix.postScale(factor, factor, focusX, focusY)
                applyCombinedMatrix(constrain = true)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    isZoomAnimating = false
                }
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    isZoomAnimating = false
                }
            })
            start()
        }
        parent?.requestDisallowInterceptTouchEvent(targetScale > 1.02f)
    }

    private fun animateSupportReset() {
        val startVals = FloatArray(9)
        supportMatrix.getValues(startVals)
        val endVals = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val workVals = FloatArray(9)
        isZoomAnimating = true
        zoomAnimator?.cancel()
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                for (i in 0..8) {
                    workVals[i] = startVals[i] + (endVals[i] - startVals[i]) * t
                }
                supportMatrix.setValues(workVals)
                currentScale = workVals[Matrix.MSCALE_X].coerceAtLeast(1f)
                applyCombinedMatrix(constrain = false)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    isZoomAnimating = false
                }
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    isZoomAnimating = false
                }
            })
            start()
        }
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun cancelAnimations() {
        isZoomAnimating = false
        zoomAnimator?.cancel()
        zoomAnimator = null
        if (!scroller.isFinished) scroller.forceFinished(true)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val dx = (lastFlingX - scroller.currX).toFloat()
            val dy = (lastFlingY - scroller.currY).toFloat()
            lastFlingX = scroller.currX
            lastFlingY = scroller.currY
            supportMatrix.postTranslate(dx, dy)
            applyCombinedMatrix(constrain = true)
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        fitImageToCenter()
    }

    private fun fitImageToCenter() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return

        val scale = minOf(vw / dw, vh / dh)
        val dx = (vw - dw * scale) * 0.5f
        val dy = (vh - dh * scale) * 0.5f
        baseMatrix.reset()
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate(dx, dy)
        applyCombinedMatrix(constrain = currentScale > 1.01f)
    }

    private fun computeDisplayRect(): RectF? {
        val d = drawable ?: return null
        displayRect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        combinedMatrix.set(baseMatrix)
        combinedMatrix.postConcat(supportMatrix)
        combinedMatrix.mapRect(displayRect)
        return displayRect
    }

    private fun applyCombinedMatrix(constrain: Boolean) {
        combinedMatrix.set(baseMatrix)
        combinedMatrix.postConcat(supportMatrix)
        if (constrain && drawable != null && width > 0 && height > 0) {
            val d = drawable!!
            displayRect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
            combinedMatrix.mapRect(displayRect)
            val vw = width.toFloat()
            val vh = height.toFloat()

            var deltaX = 0f
            var deltaY = 0f
            if (displayRect.width() <= vw) {
                deltaX = (vw - displayRect.width()) * 0.5f - displayRect.left
            } else if (displayRect.left > 0f) {
                deltaX = -displayRect.left
            } else if (displayRect.right < vw) {
                deltaX = vw - displayRect.right
            }

            if (displayRect.height() <= vh) {
                deltaY = (vh - displayRect.height()) * 0.5f - displayRect.top
            } else if (displayRect.top > 0f) {
                deltaY = -displayRect.top
            } else if (displayRect.bottom < vh) {
                deltaY = vh - displayRect.bottom
            }

            if (deltaX != 0f || deltaY != 0f) {
                supportMatrix.postTranslate(deltaX, deltaY)
                combinedMatrix.set(baseMatrix)
                combinedMatrix.postConcat(supportMatrix)
            }
        }
        imageMatrix = combinedMatrix
    }

    private fun canPanHorizontally(dx: Float): Boolean {
        if (currentScale <= 1.02f) return false
        val rect = computeDisplayRect() ?: return false
        val vw = width.toFloat()
        if (rect.width() <= vw + 2f) return false
        return if (dx > 0f) rect.left < -1.5f else rect.right > vw + 1.5f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)

        // Deteksi double-tap & pinch SEBELUM memanggil cancelAnimations pada ACTION_DOWN kedua
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            justDoubleTapped = false
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (!justDoubleTapped) {
                    if (!scroller.isFinished) scroller.forceFinished(true)
                }
                activePointerId = event.getPointerId(0)
                lastTouch.set(event.x, event.y)
                isDragging = true
                // Tahan intercept selama pointer lebih dari 1, sedang zoom, atau baru saja double-tap
                parent?.requestDisallowInterceptTouchEvent(
                    currentScale > 1.02f || isZoomAnimating || justDoubleTapped || event.pointerCount > 1
                )
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelAnimations()
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1 || scaleDetector.isInProgress) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                val ptrIdx = event.findPointerIndex(activePointerId)
                if (ptrIdx >= 0 && isDragging && !justDoubleTapped) {
                    val x = event.getX(ptrIdx)
                    val y = event.getY(ptrIdx)
                    val dx = x - lastTouch.x
                    val dy = y - lastTouch.y
                    if (currentScale > 1.02f) {
                        // Lepaskan lock ke ViewPager2 otomatis bila user menggeser melewati tepi kiri/kanan foto!
                        val keepIntercept = kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.4f || canPanHorizontally(dx)
                        parent?.requestDisallowInterceptTouchEvent(keepIntercept)
                        if (keepIntercept) {
                            supportMatrix.postTranslate(dx, dy)
                            applyCombinedMatrix(constrain = true)
                        }
                    } else {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    lastTouch.set(x, y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = event.actionIndex
                val pointerId = event.getPointerId(pointerIndex)
                if (pointerId == activePointerId) {
                    val newIdx = if (pointerIndex == 0) 1 else 0
                    activePointerId = event.getPointerId(newIdx)
                    lastTouch.set(event.getX(newIdx), event.getY(newIdx))
                }
                parent?.requestDisallowInterceptTouchEvent(currentScale > 1.02f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                // KRITIS: jangan batalkan animasi double-tap zoom yang baru dimulai pada ACTION_DOWN kedua!
                if (!justDoubleTapped && !isZoomAnimating && currentScale <= 1.02f && currentScale != 1f) {
                    resetZoom(animate = true)
                }
                justDoubleTapped = false
            }
        }
        return true
    }

    fun getCurrentScale(): Float {
        supportMatrix.getValues(matrixValues)
        return currentScale
    }
}
