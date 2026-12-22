package com.bibicam.app.processing

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pemroses Bokeh optik untuk hasil JPEG agar hasil tangkapan selaras dengan live preview GPU.
 * Bekerja pada resolusi kerja yang di-downsample aman agar cepat dan bebas OOM, lalu di-blend
 * halus ke bitmap resolusi penuh menggunakan mask radial dari titik fokus pengguna.
 */
object BokehProcessor {

    private data class KernelSample(val dx: Float, val dy: Float, val weight: Float, val highlightBoost: Float)

    private const val MAX_WORK_SIDE = 960

    fun applyBokehInPlace(bitmap: Bitmap, config: BokehConfig) {
        if (!config.isActive) return
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return

        val maxSide = max(w, h)
        val scale = if (maxSide > MAX_WORK_SIDE) MAX_WORK_SIDE.toFloat() / maxSide.toFloat() else 1f
        val workW = (w * scale).roundToInt().coerceAtLeast(32)
        val workH = (h * scale).roundToInt().coerceAtLeast(32)

        val smallSrc = if (scale < 0.999f) {
            Bitmap.createScaledBitmap(bitmap, workW, workH, true)
        } else {
            bitmap
        }

        val srcPixels = IntArray(workW * workH)
        smallSrc.getPixels(srcPixels, 0, workW, 0, 0, workW, workH)
        val blurPixels = IntArray(workW * workH)

        val intensity = config.intensity.coerceIn(0f, 1f)
        val baseRadiusPx = (min(workW, workH) * (0.008f + intensity * 0.026f)).coerceIn(2f, 26f)
        val aspect = workW.toFloat() / workH.toFloat()

        // Kernel pola titik sesuai gaya bokeh
        val kernel = buildKernelSamples(config.style)

        val fx = config.focusX.coerceIn(0f, 1f)
        val fy = config.focusY.coerceIn(0f, 1f)
        val innerR = config.focusRadius.coerceIn(0.10f, 0.55f)
        val outerR = (innerR + 0.30f).coerceAtMost(0.95f)

        val isDreamy = config.style == BokehStyle.DREAMY
        val isSwirly = config.style == BokehStyle.SWIRLY

        for (y in 0 until workH) {
            val v = y.toFloat() / (workH - 1).coerceAtLeast(1)
            val dyNorm = v - fy
            val rowOff = y * workW
            for (x in 0 until workW) {
                val u = x.toFloat() / (workW - 1).coerceAtLeast(1)
                val dxNorm = (u - fx) * aspect
                val dist = sqrt(dxNorm * dxNorm + dyNorm * dyNorm)

                val mask = smoothstep(innerR, outerR, dist)
                if (mask <= 0.01f && !isDreamy) {
                    blurPixels[rowOff + x] = srcPixels[rowOff + x]
                    continue
                }

                // Pada Dreamy, beri sentuhan halation lembut bahkan di area fokus
                val effMask = if (isDreamy) (mask * 0.85f + 0.15f) else mask
                val radius = baseRadiusPx * effMask

                // Sudut tangensial untuk efek swirly ala lensa Petzval/Helios
                val swirlAngle = if (isSwirly) {
                    kotlin.math.atan2(dyNorm, dxNorm).toFloat() + (PI.toFloat() * 0.5f)
                } else 0f
                val cosS = if (isSwirly) cos(swirlAngle) else 1f
                val sinS = if (isSwirly) sin(swirlAngle) else 0f

                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var sumW = 0f

                for (i in kernel.indices) {
                    val s = kernel[i]
                    var sxOff = s.dx * radius
                    var syOff = s.dy * radius

                    if (isSwirly) {
                        // Regangkan elips searah tangensial & pipihkan ke arah radial di pinggir frame
                        val stretch = 1f + mask * 1.15f
                        val tx = sxOff * stretch
                        val ty = syOff * (0.48f + (1f - mask) * 0.4f)
                        sxOff = tx * cosS - ty * sinS
                        syOff = tx * sinS + ty * cosS
                    }

                    val sx = (x + sxOff).roundToInt().coerceIn(0, workW - 1)
                    val sy = (y + syOff).roundToInt().coerceIn(0, workH - 1)
                    val px = srcPixels[sy * workW + sx]

                    val pr = (px ushr 16) and 0xFF
                    val pg = (px ushr 8) and 0xFF
                    val pb = px and 0xFF

                    val luma = (0.2126f * pr + 0.7152f * pg + 0.0722f * pb) / 255f
                    val hlBoost = 1f + s.highlightBoost * smoothstep(0.62f, 0.98f, luma) * luma
                    val wgt = s.weight * hlBoost

                    sumR += pr * wgt
                    sumG += pg * wgt
                    sumB += pb * wgt
                    sumW += wgt
                }

                val invW = if (sumW > 1e-4f) 1f / sumW else 1f
                var outR = sumR * invW
                var outG = sumG * invW
                var outB = sumB * invW

                if (isDreamy) {
                    // Campur soft bloom/glow halus khas efek dreamy/mist
                    val orig = srcPixels[rowOff + x]
                    val or = ((orig ushr 16) and 0xFF).toFloat()
                    val og = ((orig ushr 8) and 0xFF).toFloat()
                    val ob = (orig and 0xFF).toFloat()
                    val glowStrength = 0.24f * intensity
                    outR = (outR * (1f - glowStrength) + min(255f, max(or, outR) * (1f + 0.14f * intensity)) * glowStrength)
                    outG = (outG * (1f - glowStrength) + min(255f, max(og, outG) * (1f + 0.12f * intensity)) * glowStrength)
                    outB = (outB * (1f - glowStrength) + min(255f, max(ob, outB) * (1f + 0.10f * intensity)) * glowStrength)
                }

                val rInt = outR.roundToInt().coerceIn(0, 255)
                val gInt = outG.roundToInt().coerceIn(0, 255)
                val bInt = outB.roundToInt().coerceIn(0, 255)
                blurPixels[rowOff + x] = (0xFF shl 24) or (rInt shl 16) or (gInt shl 8) or bInt
            }
        }

        val smallBlur = Bitmap.createBitmap(blurPixels, workW, workH, Bitmap.Config.ARGB_8888)
        val fullBlur = if (workW != w || workH != h) {
            Bitmap.createScaledBitmap(smallBlur, w, h, true).also { smallBlur.recycle() }
        } else {
            smallBlur
        }
        if (smallSrc !== bitmap) {
            smallSrc.recycle()
        }

        // Blend hasil blur ke bitmap resolusi penuh secara baris-demi-baris agar hemat memori
        val rowOrig = IntArray(w)
        val rowBlur = IntArray(w)
        for (y in 0 until h) {
            val v = y.toFloat() / (h - 1).coerceAtLeast(1)
            val dyNorm = v - fy
            bitmap.getPixels(rowOrig, 0, w, 0, y, w, 1)
            fullBlur.getPixels(rowBlur, 0, w, 0, y, w, 1)

            for (x in 0 until w) {
                val u = x.toFloat() / (w - 1).coerceAtLeast(1)
                val dxNorm = (u - fx) * aspect
                val dist = sqrt(dxNorm * dxNorm + dyNorm * dyNorm)
                var mask = smoothstep(innerR, outerR, dist)
                if (isDreamy) {
                    mask = (mask * 0.85f + 0.18f * intensity).coerceIn(0f, 1f)
                }
                if (mask <= 0.004f) continue
                if (mask >= 0.996f) {
                    rowOrig[x] = rowBlur[x]
                    continue
                }
                val inv = 1f - mask
                val o = rowOrig[x]
                val b = rowBlur[x]
                val r = (((o ushr 16) and 0xFF) * inv + ((b ushr 16) and 0xFF) * mask).roundToInt()
                val g = (((o ushr 8) and 0xFF) * inv + ((b ushr 8) and 0xFF) * mask).roundToInt()
                val bl = ((o and 0xFF) * inv + (b and 0xFF) * mask).roundToInt()
                rowOrig[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
            bitmap.setPixels(rowOrig, 0, w, 0, y, w, 1)
        }
        fullBlur.recycle()
    }

    private fun buildKernelSamples(style: BokehStyle): List<KernelSample> {
        val list = ArrayList<KernelSample>(32)
        val goldenAngle = 2.3999632f

        when (style) {
            BokehStyle.BUBBLE -> {
                // Cincin tepi tegas (soap-bubble bokeh) + sedikit pusat agar transisi tetap halus
                list.add(KernelSample(0f, 0f, 0.35f, 0.2f))
                val ringCount = 16
                for (i in 0 until ringCount) {
                    val a = (2f * PI.toFloat() * i) / ringCount
                    list.add(KernelSample(cos(a) * 0.95f, sin(a) * 0.95f, 1.35f, 3.6f))
                }
                val innerCount = 8
                for (i in 0 until innerCount) {
                    val a = (2f * PI.toFloat() * i) / innerCount + 0.39f
                    list.add(KernelSample(cos(a) * 0.55f, sin(a) * 0.55f, 0.45f, 0.4f))
                }
            }
            BokehStyle.HEXAGON -> {
                // Pola 6-sisi aperture klasik
                list.add(KernelSample(0f, 0f, 1.0f, 1.8f))
                for (i in 0 until 6) {
                    val a0 = (2f * PI.toFloat() * i) / 6f
                    val a1 = (2f * PI.toFloat() * (i + 1)) / 6f
                    val x0 = cos(a0)
                    val y0 = sin(a0)
                    val x1 = cos(a1)
                    val y1 = sin(a1)
                    // Sudut & titik tengah sisi luar
                    list.add(KernelSample(x0, y0, 1.0f, 2.8f))
                    list.add(KernelSample((x0 + x1) * 0.5f, (y0 + y1) * 0.5f, 1.0f, 2.6f))
                    // Cincin dalam
                    list.add(KernelSample(x0 * 0.55f, y0 * 0.55f, 0.9f, 1.6f))
                }
            }
            BokehStyle.ANAMORPHIC -> {
                // Disk elips horizontal 2.1:1 khas lensa bioskop
                list.add(KernelSample(0f, 0f, 1.0f, 1.2f))
                for (i in 1..20) {
                    val r = sqrt(i / 20f)
                    val a = i * goldenAngle
                    list.add(KernelSample(cos(a) * r * 1.55f, sin(a) * r * 0.62f, 1.0f, 2.2f))
                }
            }
            BokehStyle.DREAMY -> {
                // Soft wide Gaussian disk dengan bobot highlight tinggi
                list.add(KernelSample(0f, 0f, 1.6f, 1.5f))
                for (i in 1..20) {
                    val r = sqrt(i / 20f)
                    val a = i * goldenAngle
                    val w = 1.2f - r * 0.55f
                    list.add(KernelSample(cos(a) * r, sin(a) * r, w, 2.6f))
                }
            }
            BokehStyle.SWIRLY -> {
                // Titik disk yang akan diputar tangensial per piksel
                list.add(KernelSample(0f, 0f, 0.8f, 1.0f))
                for (i in 1..18) {
                    val r = sqrt(i / 18f)
                    val a = i * goldenAngle
                    list.add(KernelSample(cos(a) * r, sin(a) * r, 0.95f, 2.4f))
                }
            }
            BokehStyle.CREAMY, BokehStyle.OFF -> {
                // Golden-angle Vogel disk merata & lembut (creamy)
                list.add(KernelSample(0f, 0f, 1.3f, 0.8f))
                for (i in 1..20) {
                    val r = sqrt(i / 20f)
                    val a = i * goldenAngle
                    val w = 1.15f - r * 0.35f
                    list.add(KernelSample(cos(a) * r, sin(a) * r, w, 1.4f))
                }
            }
        }
        return list
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val denom = (edge1 - edge0).coerceAtLeast(1e-4f)
        val t = ((x - edge0) / denom).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
