package com.bibicam.app.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Hasil Peta Gain G berukuran sh x SW x 3 (SW = 96, baris 0 = ATAS foto).
 * Seluruh kalkulasi dilakukan di ruang sRGB biasa (tanpa framebuffer sRGB / konversi linear).
 */
class GainMapGrid(
    val width: Int,
    val height: Int,
    val data: FloatArray, // flattened [y * width * 3 + x * 3 + ch]
    val isIdentity: Boolean
)

object GainMapBuilder {

    const val SW = 96
    private const val SAMPLE_WIDTH = 64
    private const val AUTO_WIDTH = 48

    fun computeGridHeight(photoWidth: Int, photoHeight: Int): Int {
        val safeW = photoWidth.coerceAtLeast(1)
        val safeH = photoHeight.coerceAtLeast(1)
        return max(8, ((SW.toDouble() * safeH) / safeW).roundToInt())
    }

    /**
     * A1. Membuat gain_small dari foto sampel (dilakukan SEKALI saat sampel dipilih).
     * - Terapkan EXIF orientation pada sampel, convert RGB.
     * - Resize ke lebar 64 (rata-rata kotak/BOX, tinggi proporsional).
     * - Gaussian blur radius ~1.5.
     * - Normalisasi ke 0..1, minimum 0.02.
     * - gain_small = rata-rata_per_kanal(sampel) / sampel (per piksel, per kanal).
     */
    fun buildGainSmallFromStream(streamProvider: () -> InputStream?): GainSmallSample? {
        val orientation = streamProvider()?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL

        val rawBmp = streamProvider()?.use { BitmapFactory.decodeStream(it) } ?: return null
        val oriented = applyExifOrientation(rawBmp, orientation)
        if (oriented !== rawBmp) rawBmp.recycle()

        val result = buildGainSmallFromBitmap(oriented)
        oriented.recycle()
        return result
    }

    fun buildGainSmallFromBitmap(sampleRgb: Bitmap): GainSmallSample {
        val srcW = sampleRgb.width.coerceAtLeast(1)
        val srcH = sampleRgb.height.coerceAtLeast(1)
        val dstW = SAMPLE_WIDTH
        val dstH = max(8, ((dstW.toDouble() * srcH) / srcW).roundToInt())

        // 1. Box-average resize ke lebar 64
        val boxed = boxResizeToRgbFloat(sampleRgb, dstW, dstH)

        // 2. Gaussian blur radius ~1.5 (separable kernel 7-tap)
        val blurred = gaussianBlurRgb(boxed, dstW, dstH, sigma = 1.5f)

        // 3. Normalisasi ke 0..1, minimum 0.02
        var meanR = 0.0
        var meanG = 0.0
        var meanB = 0.0
        val count = dstW * dstH
        for (i in 0 until count) {
            val base = i * 3
            val r = (blurred[base] / 255f).coerceIn(0.02f, 1f)
            val g = (blurred[base + 1] / 255f).coerceIn(0.02f, 1f)
            val b = (blurred[base + 2] / 255f).coerceIn(0.02f, 1f)
            blurred[base] = r
            blurred[base + 1] = g
            blurred[base + 2] = b
            meanR += r
            meanG += g
            meanB += b
        }
        val mR = (meanR / count).toFloat()
        val mG = (meanG / count).toFloat()
        val mB = (meanB / count).toFloat()

        // 4. gain_small = rata-rata_per_kanal / sampel
        val gainSmall = FloatArray(count * 3)
        for (i in 0 until count) {
            val base = i * 3
            gainSmall[base] = mR / blurred[base]
            gainSmall[base + 1] = mG / blurred[base + 1]
            gainSmall[base + 2] = mB / blurred[base + 2]
        }
        return GainSmallSample(dstW, dstH, gainSmall)
    }

    /**
     * Membangun Peta Gain G lengkap (A + B + C).
     * Aturan: bila semua koreksi mati, kembalikan isIdentity = true agar shader melewati perkalian.
     */
    fun buildFullGainMap(
        photoBitmap: Bitmap?,
        photoWidth: Int,
        photoHeight: Int,
        sliders: FlatFieldSliders,
        gainSmall: GainSmallSample?,
        flatFieldEnabled: Boolean,
        autoCleanEnabled: Boolean
    ): GainMapGrid {
        val p = sliders.toParams()
        val sh = computeGridHeight(photoWidth, photoHeight)
        val total = SW * sh

        val hasSample = flatFieldEnabled && gainSmall != null && p.ffStr > 0.0001f
        val cR = p.cr / 100f + p.cl / 100f
        val cG = p.cg / 100f + p.cl / 100f
        val cB = p.cb / 100f + p.cl / 100f
        val hasCenter = (cR != 0f || cG != 0f || cB != 0f)

        val eR = p.er / 100f + p.ed / 100f
        val eG = p.eg / 100f + p.ed / 100f
        val eB = p.eb / 100f + p.ed / 100f
        val hasEdge = (eR != 0f || eG != 0f || eB != 0f)

        val hasAuto = autoCleanEnabled && photoBitmap != null && p.af > 0.0001f

        val gData = FloatArray(total * 3) { 1.0f }
        if (!hasSample && !hasCenter && !hasEdge && !hasAuto) {
            return GainMapGrid(SW, sh, gData, isIdentity = true)
        }

        // === A2. Flat Field dari gain_small ===
        if (hasSample && gainSmall != null) {
            val rotated = orientGainSmall(gainSmall, photoWidth, photoHeight, p.rot)
            val resized = bicubicResizeRgbFloat(rotated.data, rotated.width, rotated.height, SW, sh)

            for (i in 0 until total) {
                val b = i * 3
                var r = resized[b].coerceIn(0.5f, 3.0f)
                var g = resized[b + 1].coerceIn(0.5f, 3.0f)
                var bl = resized[b + 2].coerceIn(0.5f, 3.0f)

                if (p.mode == 0) {
                    // Warna saja (default): bagi dengan luma Rec.709
                    val lum = (0.2126f * r + 0.7152f * g + 0.0722f * bl).coerceAtLeast(1e-4f)
                    r /= lum
                    g /= lum
                    bl /= lum
                }

                gData[b] = r.coerceAtLeast(1e-4f).pow(p.ffStr)
                gData[b + 1] = g.coerceAtLeast(1e-4f).pow(p.ffStr)
                gData[b + 2] = bl.coerceAtLeast(1e-4f).pow(p.ffStr)
            }
        }

        // === B. Pusat (hotspot) dan Tepi ===
        if (hasCenter || hasEdge) {
            val halfW = SW * 0.5f
            val halfH = sh * 0.5f
            val cA = max(p.cs - p.cw, 0f)
            val cB = p.cs + p.cw
            val eA = p.es - p.ew
            val eB = p.es + p.ew

            for (y in 0 until sh) {
                val ny = (y + 0.5f - halfH) / halfH
                for (x in 0 until SW) {
                    val nx = (x + 0.5f - halfW) / halfW
                    val d = sqrt(nx * nx + ny * ny) / 1.414f
                    val idx = (y * SW + x) * 3

                    if (hasCenter) {
                        val mask = 1f - smoothstep(d, cA, cB)
                        gData[idx] *= (1f + mask * cR)
                        gData[idx + 1] *= (1f + mask * cG)
                        gData[idx + 2] *= (1f + mask * cB)
                    }
                    if (hasEdge) {
                        val mask = smoothstep(d, eA, eB)
                        gData[idx] *= (1f + mask * eR)
                        gData[idx + 1] *= (1f + mask * eG)
                        gData[idx + 2] *= (1f + mask * eB)
                    }
                }
            }
        }

        // === C. "Bersihkan Warna Otomatis" (IRLS 8 iterasi, polinomial 9 suku) ===
        if (hasAuto && photoBitmap != null) {
            applyAutoColorCleanupIrls(photoBitmap, gData, SW, sh, p.af)
        }

        return GainMapGrid(SW, sh, gData, isIdentity = false)
    }

    private fun orientGainSmall(
        src: GainSmallSample,
        photoW: Int,
        photoH: Int,
        rotMode: Int
    ): GainSmallSample {
        val beda = (src.height > src.width) != (photoH > photoW)
        return when (rotMode) {
            0 -> if (beda) rotate90Cw(src) else src        // Otomatis (CW / np.rot90 k=-1)
            1 -> if (beda) rotate90Ccw(src) else src       // Otomatis terbalik (CCW / np.rot90 k=+1)
            2 -> src                                       // Tanpa putar
            3 -> rotate180(src)                            // Putar 180°
            else -> if (beda) rotate90Cw(src) else src
        }
    }

    private fun rotate90Cw(src: GainSmallSample): GainSmallSample {
        val nw = src.height
        val nh = src.width
        val out = FloatArray(nw * nh * 3)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val nx = src.height - 1 - y
                val ny = x
                val si = (y * src.width + x) * 3
                val di = (ny * nw + nx) * 3
                out[di] = src.data[si]
                out[di + 1] = src.data[si + 1]
                out[di + 2] = src.data[si + 2]
            }
        }
        return GainSmallSample(nw, nh, out)
    }

    private fun rotate90Ccw(src: GainSmallSample): GainSmallSample {
        val nw = src.height
        val nh = src.width
        val out = FloatArray(nw * nh * 3)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val nx = y
                val ny = src.width - 1 - x
                val si = (y * src.width + x) * 3
                val di = (ny * nw + nx) * 3
                out[di] = src.data[si]
                out[di + 1] = src.data[si + 1]
                out[di + 2] = src.data[si + 2]
            }
        }
        return GainSmallSample(nw, nh, out)
    }

    private fun rotate180(src: GainSmallSample): GainSmallSample {
        val out = FloatArray(src.width * src.height * 3)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val si = (y * src.width + x) * 3
                val di = ((src.height - 1 - y) * src.width + (src.width - 1 - x)) * 3
                out[di] = src.data[si]
                out[di + 1] = src.data[si + 1]
                out[di + 2] = src.data[si + 2]
            }
        }
        return GainSmallSample(src.width, src.height, out)
    }

    private fun smoothstep(d: Float, a: Float, b: Float): Float {
        val t = ((d - a) / max(b - a, 1e-4f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * C. Robust IRLS (8 iterasi) polinomial 9 suku [1, u, v, u^2, u*v, v^2, u^2*v^2, u^4, v^4]
     */
    private fun applyAutoColorCleanupIrls(
        photo: Bitmap,
        gData: FloatArray,
        sw: Int,
        sh: Int,
        af: Float
    ) {
        val tw = AUTO_WIDTH
        val th = max(8, ((tw.toDouble() * photo.height) / photo.width.coerceAtLeast(1)).roundToInt())
        val thumb = boxResizeToRgbFloat(photo, tw, th)
        val gThumb = bicubicResizeRgbFloat(gData, sw, sh, tw, th)

        val n = tw * th
        val us = DoubleArray(n)
        val vs = DoubleArray(n)
        val valid = BooleanArray(n)
        val ratioR = DoubleArray(n)
        val ratioB = DoubleArray(n)
        var validCount = 0

        for (y in 0 until th) {
            val v = if (th > 1) (y.toDouble() / (th - 1)) * 2.0 - 1.0 else 0.0
            for (x in 0 until tw) {
                val u = if (tw > 1) (x.toDouble() / (tw - 1)) * 2.0 - 1.0 else 0.0
                val i = y * tw + x
                val b = i * 3
                val r = ((thumb[b] / 255f) * gThumb[b]).coerceIn(0f, 1f)
                val g = ((thumb[b + 1] / 255f) * gThumb[b + 1]).coerceIn(0f, 1f)
                val bl = ((thumb[b + 2] / 255f) * gThumb[b + 2]).coerceIn(0f, 1f)

                us[i] = u
                vs[i] = v
                val minC = min(r, min(g, bl))
                val maxC = max(r, max(g, bl))
                if (minC > 0.06f && maxC < 0.97f) {
                    valid[i] = true
                    val denom = max(g.toDouble(), 0.02)
                    ratioR[i] = r.toDouble() / denom
                    ratioB[i] = bl.toDouble() / denom
                    validCount++
                }
            }
        }
        if (validCount < 40) return

        val gainRSmall = fitIrlsChannelGain(us, vs, ratioR, valid, tw, th)
        val gainBSmall = fitIrlsChannelGain(us, vs, ratioB, valid, tw, th)

        val autoSmall = FloatArray(n * 3)
        for (i in 0 until n) {
            autoSmall[i * 3] = gainRSmall[i]
            autoSmall[i * 3 + 1] = 1.0f
            autoSmall[i * 3 + 2] = gainBSmall[i]
        }

        val autoFull = bicubicResizeRgbFloat(autoSmall, tw, th, sw, sh)
        for (i in 0 until sw * sh) {
            val b = i * 3
            val ar = 1f + (autoFull[b].coerceIn(0.6f, 1.8f) - 1f) * af
            val ab = 1f + (autoFull[b + 2].coerceIn(0.6f, 1.8f) - 1f) * af
            gData[b] *= ar
            gData[b + 2] *= ab
        }
    }

    private fun fitIrlsChannelGain(
        us: DoubleArray,
        vs: DoubleArray,
        yVals: DoubleArray,
        valid: BooleanArray,
        tw: Int,
        th: Int
    ): FloatArray {
        val n = us.size
        val w = DoubleArray(n) { if (valid[it]) 1.0 else 0.0 }
        var coeffs = DoubleArray(9)
        val phi = DoubleArray(9)
        val absResids = ArrayList<Double>(n)

        repeat(8) {
            val ata = Array(9) { DoubleArray(9) }
            val aty = DoubleArray(9)

            for (i in 0 until n) {
                if (!valid[i]) continue
                val wi = w[i]
                basis9(us[i], vs[i], phi)
                val yi = yVals[i]
                for (r in 0 until 9) {
                    val pr = phi[r] * wi
                    aty[r] += pr * yi
                    for (c in r until 9) {
                        ata[r][c] += pr * phi[c]
                    }
                }
            }
            for (r in 0 until 9) {
                ata[r][r] += 1e-4 // stabilitas numerik ringan
                for (c in 0 until r) ata[r][c] = ata[c][r]
            }

            coeffs = solveLinear9(ata, aty)

            absResids.clear()
            for (i in 0 until n) {
                if (!valid[i]) continue
                basis9(us[i], vs[i], phi)
                var pred = 0.0
                for (k in 0 until 9) pred += coeffs[k] * phi[k]
                absResids.add(abs(yVals[i] - pred))
            }
            absResids.sort()
            val median = if (absResids.isEmpty()) 0.0 else absResids[absResids.size / 2]
            val sigma = 1.4826 * median + 1e-3
            val scale = 2.5 * sigma

            for (i in 0 until n) {
                if (!valid[i]) {
                    w[i] = 0.0
                    continue
                }
                basis9(us[i], vs[i], phi)
                var pred = 0.0
                for (k in 0 until 9) pred += coeffs[k] * phi[k]
                val t = (yVals[i] - pred) / scale
                w[i] = 1.0 / (1.0 + t * t)
            }
        }

        val fits = DoubleArray(n)
        var sumWeightedFit = 0.0
        var sumWeights = 0.0
        for (i in 0 until n) {
            basis9(us[i], vs[i], phi)
            var pred = 0.0
            for (k in 0 until 9) pred += coeffs[k] * phi[k]
            val f = max(pred, 0.2)
            fits[i] = f
            if (valid[i]) {
                sumWeightedFit += w[i] * f
                sumWeights += w[i]
            }
        }
        val weightedMean = if (sumWeights > 1e-6) sumWeightedFit / sumWeights else 1.0
        return FloatArray(n) { i -> (weightedMean / fits[i]).toFloat() }
    }

    private fun basis9(u: Double, v: Double, out: DoubleArray) {
        val u2 = u * u
        val v2 = v * v
        out[0] = 1.0
        out[1] = u
        out[2] = v
        out[3] = u2
        out[4] = u * v
        out[5] = v2
        out[6] = u2 * v2
        out[7] = u2 * u2
        out[8] = v2 * v2
    }

    private fun solveLinear9(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = 9
        val m = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) a[r][c] else b[r] } }
        for (col in 0 until n) {
            var pivot = col
            var maxAbs = abs(m[col][col])
            for (r in col + 1 until n) {
                if (abs(m[r][col]) > maxAbs) {
                    maxAbs = abs(m[r][col])
                    pivot = r
                }
            }
            if (pivot != col) {
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
            }
            val div = m[col][col]
            if (abs(div) < 1e-12) continue
            for (c in col..n) m[col][c] /= div
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col]
                for (c in col..n) m[r][c] -= f * m[col][c]
            }
        }
        return DoubleArray(n) { r -> m[r][n] }
    }

    private fun boxResizeToRgbFloat(bmp: Bitmap, dstW: Int, dstH: Int): FloatArray {
        val sw = bmp.width
        val sh = bmp.height
        val pixels = IntArray(sw * sh)
        bmp.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        val out = FloatArray(dstW * dstH * 3)

        val sx = sw.toFloat() / dstW
        val sy = sh.toFloat() / dstH
        for (dy in 0 until dstH) {
            val y0 = (dy * sy).toInt().coerceIn(0, sh - 1)
            val y1 = ((dy + 1) * sy).toInt().coerceIn(y0 + 1, sh)
            for (dx in 0 until dstW) {
                val x0 = (dx * sx).toInt().coerceIn(0, sw - 1)
                val x1 = ((dx + 1) * sx).toInt().coerceIn(x0 + 1, sw)
                var sr = 0f
                var sg = 0f
                var sb = 0f
                var cnt = 0
                for (y in y0 until y1) {
                    val row = y * sw
                    for (x in x0 until x1) {
                        val px = pixels[row + x]
                        sr += (px shr 16) and 0xFF
                        sg += (px shr 8) and 0xFF
                        sb += px and 0xFF
                        cnt++
                    }
                }
                val inv = 1f / cnt.coerceAtLeast(1)
                val o = (dy * dstW + dx) * 3
                out[o] = sr * inv
                out[o + 1] = sg * inv
                out[o + 2] = sb * inv
            }
        }
        return out
    }

    private fun gaussianBlurRgb(src: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
        val radius = 3
        val kernel = FloatArray(radius * 2 + 1)
        var sum = 0f
        for (k in -radius..radius) {
            val v = exp(-(k * k) / (2f * sigma * sigma))
            kernel[k + radius] = v
            sum += v
        }
        for (i in kernel.indices) kernel[i] /= sum

        val tmp = FloatArray(src.size)
        val dst = FloatArray(src.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0f; var g = 0f; var b = 0f
                for (k in -radius..radius) {
                    val sx = (x + k).coerceIn(0, w - 1)
                    val i = (y * w + sx) * 3
                    val wt = kernel[k + radius]
                    r += src[i] * wt; g += src[i + 1] * wt; b += src[i + 2] * wt
                }
                val o = (y * w + x) * 3
                tmp[o] = r; tmp[o + 1] = g; tmp[o + 2] = b
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0f; var g = 0f; var b = 0f
                for (k in -radius..radius) {
                    val sy = (y + k).coerceIn(0, h - 1)
                    val i = (sy * w + x) * 3
                    val wt = kernel[k + radius]
                    r += tmp[i] * wt; g += tmp[i + 1] * wt; b += tmp[i + 2] * wt
                }
                val o = (y * w + x) * 3
                dst[o] = r; dst[o + 1] = g; dst[o + 2] = b
            }
        }
        return dst
    }

    /**
     * Resize BIKUBIK (Catmull-Rom, a = -0.5) per kanal RGB float.
     */
    fun bicubicResizeRgbFloat(
        src: FloatArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): FloatArray {
        val out = FloatArray(dstW * dstH * 3)
        for (y in 0 until dstH) {
            val fy = if (dstH > 1) y.toFloat() * (srcH - 1) / (dstH - 1) else 0f
            val yInt = fy.toInt()
            val dy = fy - yInt
            for (x in 0 until dstW) {
                val fx = if (dstW > 1) x.toFloat() * (srcW - 1) / (dstW - 1) else 0f
                val xInt = fx.toInt()
                val dx = fx - xInt
                val dstIdx = (y * dstW + x) * 3

                for (ch in 0 until 3) {
                    var value = 0f
                    for (m in -1..2) {
                        val sy = (yInt + m).coerceIn(0, srcH - 1)
                        val wy = cubicWeight(m - dy)
                        var rowSum = 0f
                        for (n in -1..2) {
                            val sx = (xInt + n).coerceIn(0, srcW - 1)
                            val wx = cubicWeight(n - dx)
                            rowSum += src[(sy * srcW + sx) * 3 + ch] * wx
                        }
                        value += rowSum * wy
                    }
                    out[dstIdx + ch] = value
                }
            }
        }
        return out
    }

    private fun cubicWeight(t: Float): Float {
        val x = abs(t)
        val a = -0.5f
        return when {
            x <= 1f -> (a + 2f) * x * x * x - (a + 3f) * x * x + 1f
            x < 2f -> a * x * x * x - 5f * a * x * x + 8f * a * x - 4f * a
            else -> 0f
        }
    }

    private fun applyExifOrientation(bmp: Bitmap, exifOrientation: Int): Bitmap {
        val m = Matrix()
        when (exifOrientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}
