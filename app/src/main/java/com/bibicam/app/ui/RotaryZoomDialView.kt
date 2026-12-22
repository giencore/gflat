package com.bibicam.app.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import com.bibicam.app.camera.ZoomPreset
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Rotary Zoom Dial custom View berbasis Canvas (tanpa Jetpack Compose):
 * - Busur hitam semi-transparan di bawah viewfinder
 * - Skala logaritmik dengan major tick di setiap preset & minor tick di antaranya
 * - Indikator segitiga kuning statis di tengah atas + teks nilai format koma ("10,6x")
 * - Label preset berputar beserta focal length ekuivalen 35mm dari CameraCharacteristics
 * - Inersia fling (OverScroller), haptic feedback tiap tick, magnetic snap ke preset, dan auto-hide
 */
class RotaryZoomDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onZoomChanged: ((ratio: Float) -> Unit)? = null
    var onVisibilityAutoChanged: ((visible: Boolean) -> Unit)? = null

    private var minZoom = 0.6f
    private var maxZoom = 10f
    private var currentZoom = 1.0f
    private var currentU = 0.2f // posisi normalisasi log [0f..1f]
    private var presets: List<ZoomPreset> = emptyList()
    private var seamlessScrimMode = false

    fun setSeamlessScrimMode(enabled: Boolean) {
        if (seamlessScrimMode == enabled) return
        seamlessScrimMode = enabled
        arcFillPaint.color = if (enabled) Color.parseColor("#8C121820") else Color.parseColor("#A8121820")
        invalidate()
    }

    private val density = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private val arcFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9C121820")
        style = Paint.Style.FILL
    }
    private val arcStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#18FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
    }
    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val minorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66FFFFFF")
        strokeWidth = 1.0f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFC107")
        style = Paint.Style.FILL
    }
    private val readoutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFC107")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 15f * sp
    }
    private val labelZoomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 12.5f * sp
    }
    private val labelFocalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#80FFFFFF")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textSize = 9.0f * sp
    }

    private val trianglePath = Path()
    private val arcFillPath = Path()
    private val arcStrokePath = Path()
    private val arcOval = RectF()
    private val idLocale = Locale.forLanguageTag("id-ID")

    private val totalMinorSubdivisions = 56
    private var lastTickIndex = -1
    private var isDragging = false
    private var lastDragX = 0f
    private var velocityTracker: VelocityTracker? = null
    private val scroller = OverScroller(context, DecelerateInterpolator(1.35f))
    private var lastFlingX = 0
    private var snapAnimator: ValueAnimator? = null

    private val autoHideDelayMs = 2300L
    private val hideRunnable = Runnable { hideAnimated() }

    private val spanMultiplier: Float
        get() = (presets.size.coerceAtLeast(3) * 0.32f).coerceIn(1.15f, 1.85f)

    private val pxPerUnit: Float
        get() = maxOf(width.toFloat() * spanMultiplier, 260f * density)

    fun configure(minZ: Float, maxZ: Float, zoomPresets: List<ZoomPreset>, initialZoom: Float) {
        minZoom = minZ.coerceAtLeast(0.3f)
        maxZoom = maxZ.coerceAtLeast(minZoom + 0.1f)
        presets = zoomPresets.sortedBy { it.ratio }
        setZoomExternal(initialZoom, showDial = false)
        invalidate()
    }

    fun setZoomExternal(ratio: Float, showDial: Boolean = false) {
        val clamped = ratio.coerceIn(minZoom, maxZoom)
        currentZoom = clamped
        currentU = zoomToLogU(clamped)
        lastTickIndex = (currentU * totalMinorSubdivisions).roundToInt()
        if (showDial) {
            showAndResetAutoHide()
        }
        invalidate()
    }

    fun showAndResetAutoHide() {
        removeCallbacks(hideRunnable)
        if (visibility != VISIBLE || alpha < 0.99f) {
            visibility = VISIBLE
            animate().cancel()
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
                .start()
            onVisibilityAutoChanged?.invoke(true)
        }
        postDelayed(hideRunnable, autoHideDelayMs)
    }

    fun hideAnimated() {
        if (isDragging || visibility != VISIBLE) return
        removeCallbacks(hideRunnable)
        animate().cancel()
        animate()
            .alpha(0f)
            .translationY(14f * density)
            .setDuration(200L)
            .withEndAction {
                visibility = GONE
                onVisibilityAutoChanged?.invoke(false)
            }
            .start()
    }

    fun toggleVisibility() {
        if (visibility == VISIBLE && alpha > 0.5f) {
            hideAnimated()
        } else {
            showAndResetAutoHide()
        }
    }

    private fun zoomToLogU(z: Float): Float {
        val safeMin = minZoom.coerceAtLeast(0.1f)
        val safeMax = maxZoom.coerceAtLeast(safeMin + 0.05f)
        val clamped = z.coerceIn(safeMin, safeMax)
        return (ln(clamped / safeMin) / ln(safeMax / safeMin)).coerceIn(0f, 1f)
    }

    private fun logUToZoom(u: Float): Float {
        val safeMin = minZoom.coerceAtLeast(0.1f)
        val safeMax = maxZoom.coerceAtLeast(safeMin + 0.05f)
        val clamped = u.coerceIn(0f, 1f)
        return (safeMin * exp(clamped * ln(safeMax / safeMin))).coerceIn(safeMin, safeMax)
    }

    private fun formatCommaZoom(z: Float): String {
        return String.format(idLocale, "%.1fx", z)
    }

    private fun formatPresetShort(z: Float): String {
        return if (abs(z - z.roundToInt()) < 0.05f) {
            "${z.roundToInt()}"
        } else {
            String.format(idLocale, "%.1f", z)
        }
    }

    private fun applyLogU(newU: Float, triggerHaptic: Boolean) {
        val clampedU = newU.coerceIn(0f, 1f)
        currentU = clampedU
        currentZoom = logUToZoom(clampedU)
        val tickIdx = (clampedU * totalMinorSubdivisions).roundToInt()
        if (triggerHaptic && tickIdx != lastTickIndex) {
            lastTickIndex = tickIdx
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        onZoomChanged?.invoke(currentZoom)
        invalidate()
    }

    private fun snapToNearestPresetIfClose() {
        if (presets.isEmpty()) return
        var bestU = currentU
        var bestDist = Float.MAX_VALUE
        for (p in presets) {
            val pu = zoomToLogU(p.ratio)
            val d = abs(pu - currentU)
            if (d < bestDist) {
                bestDist = d
                bestU = pu
            }
        }
        // Snap magnetis jika jarak <= 4,5% rentang log
        if (bestDist <= 0.045f && bestDist > 0.002f) {
            val startU = currentU
            snapAnimator?.cancel()
            snapAnimator = ValueAnimator.ofFloat(startU, bestU).apply {
                duration = 160L
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { anim ->
                    applyLogU(anim.animatedValue as Float, triggerHaptic = false)
                }
                start()
            }
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val currX = scroller.currX
            val dx = (currX - lastFlingX).toFloat()
            lastFlingX = currX
            val nextU = currentU - (dx / pxPerUnit)
            applyLogU(nextU, triggerHaptic = true)
            if (nextU <= 0f || nextU >= 1f) {
                scroller.forceFinished(true)
                snapToNearestPresetIfClose()
            } else {
                ViewCompat.postInvalidateOnAnimation(this)
            }
            if (scroller.isFinished) {
                snapToNearestPresetIfClose()
                removeCallbacks(hideRunnable)
                postDelayed(hideRunnable, autoHideDelayMs)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val currentPxPerUnit = pxPerUnit
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                snapAnimator?.cancel()
                if (!scroller.isFinished) scroller.forceFinished(true)
                removeCallbacks(hideRunnable)
                showAndResetAutoHide()
                isDragging = true
                lastDragX = event.x
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - lastDragX
                lastDragX = event.x
                // Geser kiri = zoom masuk (angka makin besar), geser kanan = zoom keluar
                applyLogU(currentU - dx / currentPxPerUnit, triggerHaptic = true)
                return true
            }
            MotionEvent.ACTION_UP -> {
                isDragging = false
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000, 4800f)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (abs(vx) > 180f) {
                    lastFlingX = 0
                    scroller.fling(0, 0, vx.toInt(), 0, -4000, 4000, 0, 0)
                    ViewCompat.postInvalidateOnAnimation(this)
                } else {
                    snapToNearestPresetIfClose()
                    removeCallbacks(hideRunnable)
                    postDelayed(hideRunnable, autoHideDelayMs)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = null
                removeCallbacks(hideRunnable)
                postDelayed(hideRunnable, autoHideDelayMs)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Geometri busur rendah selebar layar; titik pusat lingkaran berada di sekitar tengah tombol shutter
        val arcTopY = 2f * density
        val sagitta = (h - arcTopY).coerceAtLeast(52f * density)
        val halfW = w * 0.5f
        val radius = (halfW * halfW + sagitta * sagitta) / (2f * sagitta)
        val cx = halfW
        val cy = arcTopY + radius
        val halfChordRad = asin((halfW / radius).coerceIn(-0.999f, 0.999f))
        val halfChordDeg = (halfChordRad * 180.0 / PI).toFloat()
        val spanDeg = halfChordDeg * 2f * spanMultiplier
        val startSweepDeg = -90f - halfChordDeg
        val sweepDeg = halfChordDeg * 2f
        val visibleEdgeDeg = halfChordDeg * 0.94f

        arcOval.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // 1. Kubah setengah lingkaran translucent bersih hingga tepi bawah
        arcFillPath.reset()
        arcFillPath.moveTo(0f, h)
        arcFillPath.arcTo(arcOval, startSweepDeg, sweepDeg, false)
        arcFillPath.lineTo(w, h)
        arcFillPath.close()
        canvas.drawPath(arcFillPath, arcFillPaint)

        // Garis tepi super halus agar lengkungan tetap tegas di background terang
        arcStrokePath.reset()
        arcStrokePath.arcTo(arcOval, startSweepDeg, sweepDeg, true)
        canvas.drawPath(arcStrokePath, arcStrokePaint)

        // Klip seluruh tick & label agar tetap rapi di dalam kubah
        canvas.save()
        canvas.clipPath(arcFillPath)

        // 2. Minor ticks radial di dalam tepi atas kubah
        val presetUs = presets.map { zoomToLogU(it.ratio) }
        for (i in 0..totalMinorSubdivisions) {
            val u = i.toFloat() / totalMinorSubdivisions.toFloat()
            if (presetUs.any { abs(it - u) < 0.015f }) continue
            val angleDeg = (u - currentU) * spanDeg
            if (abs(angleDeg) > visibleEdgeDeg) continue
            val edgeFade = ((1f - abs(angleDeg) / visibleEdgeDeg) / 0.18f).coerceIn(0f, 1f)
            minorTickPaint.alpha = (105f * edgeFade).toInt()
            val rad = (angleDeg - 90f) * (PI / 180.0)
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val rOuter = radius - 3f * density
            val rInner = rOuter - 8.5f * density
            canvas.drawLine(
                cx + cosA * rOuter,
                cy + sinA * rOuter,
                cx + cosA * rInner,
                cy + sinA * rInner,
                minorTickPaint
            )
        }

        // 3. Major ticks + label zoom & focal length (XX MM) memudar halus di tengah & tepi
        for (preset in presets) {
            val u = zoomToLogU(preset.ratio)
            val angleDeg = (u - currentU) * spanDeg
            if (abs(angleDeg) > visibleEdgeDeg) continue

            val edgeFade = ((1f - abs(angleDeg) / visibleEdgeDeg) / 0.18f).coerceIn(0f, 1f)
            val centerFade = ((abs(angleDeg) - 8f) / 10f).coerceIn(0f, 1f)

            canvas.save()
            canvas.rotate(angleDeg, cx, cy)
            majorTickPaint.color = Color.WHITE
            majorTickPaint.alpha = (230f * edgeFade).toInt()
            val topTickY = arcTopY + 3f * density
            canvas.drawLine(cx, topTickY, cx, topTickY + 13f * density, majorTickPaint)

            val textAlpha = edgeFade * centerFade
            if (textAlpha > 0.04f) {
                labelZoomPaint.alpha = (245f * textAlpha).toInt()
                canvas.drawText(formatPresetShort(preset.ratio), cx, topTickY + 29f * density, labelZoomPaint)

                labelFocalPaint.alpha = (130f * textAlpha).toInt()
                canvas.drawText("${preset.equivalentFocalMm} MM", cx, topTickY + 41f * density, labelFocalPaint)
            }
            canvas.restore()
        }

        canvas.restore()

        // 4. Penunjuk segitiga kuning kecil tepat di puncak tengah (pointing downward)
        val triW = 3.6f * density
        val triH = 8.5f * density
        val triTopY = arcTopY + 3f * density
        trianglePath.reset()
        trianglePath.moveTo(cx - triW, triTopY)
        trianglePath.lineTo(cx + triW, triTopY)
        trianglePath.lineTo(cx, triTopY + triH)
        trianglePath.close()
        canvas.drawPath(trianglePath, indicatorPaint)

        // 5. Angka zoom aktif berwarna kuning bersih di bawah jarum (tanpa pill/kotak)
        val valueText = formatCommaZoom(currentZoom)
        canvas.drawText(valueText, cx, arcTopY + 34f * density, readoutTextPaint)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideRunnable)
        snapAnimator?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}
