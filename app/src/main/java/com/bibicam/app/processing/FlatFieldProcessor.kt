package com.bibicam.app.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.camera2.CameraCharacteristics
import android.media.Image
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.pow

/**
 * Laporan waktu tiap tahap pipeline pemrosesan foto (dalam milidetik).
 * Dicatat via Log.i("BibiCamPerf", ...) agar bottleneck mudah diukur di Logcat.
 */
data class ProcessingTimings(
    var captureMs: Long = 0L,
    var decodeMs: Long = 0L,
    var cropMs: Long = 0L,
    var flatFieldMs: Long = 0L,
    var denoiseMs: Long = 0L,
    var watermarkMs: Long = 0L,
    var encodeJpegMs: Long = 0L,
    var saveMs: Long = 0L,
    var totalMs: Long = 0L,
    var gainMapCacheHit: Boolean = false,
    var bypassedEncode: Boolean = false,
    var width: Int = 0,
    var height: Int = 0
) {
    fun formatSummary(): String =
        "[${width}x${height}] capture=${captureMs}ms decode=${decodeMs}ms crop=${cropMs}ms " +
            "flatField=${flatFieldMs}ms(cache=${if (gainMapCacheHit) "HIT" else "MISS"}) " +
            "denoise=${denoiseMs}ms watermark=${watermarkMs}ms " +
            "encode=${encodeJpegMs}ms${if (bypassedEncode) "(bypass)" else ""} " +
            "save=${saveMs}ms TOTAL=${totalMs}ms"

    fun log(tag: String = "BibiCamPerf") {
        Log.i(tag, formatSummary())
    }
}

/**
 * Mesin pemrosesan Flat Field & Denoise multi-core untuk BibiCam:
 * 1. CalibrationAccumulator: merata-ratakan 8-16 frame sampel ke grid 33x25 per channel (R, Gr, Gb, B).
 * 2. processJpegSinglePass: 1x decode (mutable sRGB), crop 1:1 opsional, Flat Field + WB paralel,
 *    denoise YCbCr paralel, watermark cache opsional, dan 1x encode JPEG + EXIF + lossless strip ICC.
 * 3. GainMapCache & WatermarkCache: cache tabel interpolasi bilinear & logo watermark agar tidak dihitung ulang.
 * 4. applyToRawBayerImage: koreksi gain map per kanal Bayer 16-bit sebelum DngCreator.
 */
object FlatFieldProcessor {

    private const val TAG = "BibiCamPerf"
    private const val MIN_GAIN = 0.65f
    private const val MAX_GAIN = 2.65f

    // Pool worker tetap di beberapa core (menyisakan 1 core untuk UI & preview kamera tetap mulus)
    private val workerCount: Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)
    private val threadCounter = AtomicInteger(0)
    private val parallelExecutor = Executors.newFixedThreadPool(workerCount) { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
            runnable.run()
        }, "BibiCam-Proc-${threadCounter.incrementAndGet()}").apply {
            isDaemon = true
        }
    }

    // Precomputed LUT sRGB <-> Linear (dihitung sekali, 0 pow() per piksel)
    private val srgbToLinearLut = FloatArray(256) { i ->
        val s = i / 255.0
        (if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)).toFloat()
    }

    private val linearToSrgbLut = IntArray(4096) { i ->
        val l = i / 4095.0
        val s = if (l <= 0.0031308) l * 12.92 else 1.055 * l.pow(1.0 / 2.4) - 0.055
        (s * 255.0 + 0.5).toInt().coerceIn(0, 255)
    }

    // Cache tabel gain map bilinear + rata-rata kanal G per (profil, resolusi)
    // Hanya puluhan KB per resolusi (aman OOM untuk 12MP–50MP) dan memangkas hitung ulang koordinat tiap piksel.
    private class CachedGainMap(
        val gridWidth: Int,
        val gridHeight: Int,
        val gainR: FloatArray,
        val gainG: FloatArray,
        val gainB: FloatArray,
        val x0: IntArray,
        val x1: IntArray,
        val fx: FloatArray,
        val y0: IntArray,
        val y1: IntArray,
        val fy: FloatArray
    )

    private val gainMapCache = object : LruCache<String, CachedGainMap>(4) {}

    // Cache logo watermark yang sudah diskala agar tidak decode/scale ulang tiap jepret
    private val watermarkCache = object : LruCache<String, Bitmap>(4) {}
    private val watermarkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun buildProfileFingerprint(profile: FlatFieldProfile, w: Int, h: Int): String {
        val mid = (profile.gridHeight / 2) * profile.gridWidth + (profile.gridWidth / 2)
        val last = (profile.gainR.size - 1).coerceAtLeast(0)
        val sig = java.lang.Float.floatToRawIntBits(profile.gainR.firstOrNull() ?: 1f) xor
            (java.lang.Float.floatToRawIntBits(profile.gainGCheck(mid)) shl 1) xor
            (java.lang.Float.floatToRawIntBits(profile.gainB.getOrElse(last) { 1f }) shl 2)
        return "${profile.cameraId}_${profile.aspectKey}_${profile.gridWidth}x${profile.gridHeight}_${w}x${h}_$sig"
    }

    private fun FlatFieldProfile.gainGCheck(idx: Int): Float {
        if (idx !in gainGr.indices || idx !in gainGb.indices) return 1f
        return 0.5f * (gainGr[idx] + gainGb[idx])
    }

    private fun getOrBuildGainMap(profile: FlatFieldProfile, w: Int, h: Int): Pair<CachedGainMap, Boolean> {
        val key = buildProfileFingerprint(profile, w, h)
        synchronized(gainMapCache) {
            gainMapCache.get(key)?.let { return it to true }
        }
        val gw = profile.gridWidth
        val gh = profile.gridHeight
        val size = gw * gh
        val gainG = FloatArray(size) { i -> 0.5f * (profile.gainGr[i] + profile.gainGb[i]) }
        val invW = (gw - 1).toFloat() / (w - 1).coerceAtLeast(1)
        val invH = (gh - 1).toFloat() / (h - 1).coerceAtLeast(1)

        val x0 = IntArray(w)
        val x1 = IntArray(w)
        val fx = FloatArray(w)
        for (x in 0 until w) {
            val gxF = x * invW
            val ix = gxF.toInt().coerceIn(0, (gw - 2).coerceAtLeast(0))
            x0[x] = ix
            x1[x] = (ix + 1).coerceAtMost(gw - 1)
            fx[x] = gxF - ix
        }

        val y0 = IntArray(h)
        val y1 = IntArray(h)
        val fy = FloatArray(h)
        for (y in 0 until h) {
            val gyF = y * invH
            val iy = gyF.toInt().coerceIn(0, (gh - 2).coerceAtLeast(0))
            y0[y] = iy
            y1[y] = (iy + 1).coerceAtMost(gh - 1)
            fy[y] = gyF - iy
        }

        val built = CachedGainMap(
            gridWidth = gw,
            gridHeight = gh,
            gainR = profile.gainR,
            gainG = gainG,
            gainB = profile.gainB,
            x0 = x0,
            x1 = x1,
            fx = fx,
            y0 = y0,
            y1 = y1,
            fy = fy
        )
        synchronized(gainMapCache) {
            gainMapCache.put(key, built)
        }
        return built to false
    }

    fun getOrCacheScaledWatermark(cacheKey: String, sourceLogo: Bitmap, targetWidth: Int): Bitmap {
        val fullKey = "${cacheKey}_w$targetWidth"
        synchronized(watermarkCache) {
            watermarkCache.get(fullKey)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val ratio = targetWidth.toFloat() / sourceLogo.width.coerceAtLeast(1)
        val targetHeight = (sourceLogo.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(sourceLogo, targetWidth, targetHeight, true)
        synchronized(watermarkCache) {
            watermarkCache.put(fullKey, scaled)
        }
        return scaled
    }

    private fun parallelForChunks(total: Int, minRowsPerChunk: Int, block: (start: Int, end: Int) -> Unit) {
        if (total < minRowsPerChunk * 2 || workerCount <= 1) {
            block(0, total)
            return
        }
        val chunkCount = minOf(workerCount, total / minRowsPerChunk).coerceAtLeast(1)
        if (chunkCount <= 1) {
            block(0, total)
            return
        }
        val chunkSize = (total + chunkCount - 1) / chunkCount
        val latch = CountDownLatch(chunkCount)
        val firstError = AtomicReference<Throwable?>(null)
        for (c in 0 until chunkCount) {
            val start = c * chunkSize
            val end = minOf(total, start + chunkSize)
            if (start >= end) {
                latch.countDown()
                continue
            }
            parallelExecutor.execute {
                try {
                    block(start, end)
                } catch (t: Throwable) {
                    firstError.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
        firstError.get()?.let { throw it }
    }

    private fun linearToByte(v: Float): Int {
        val idx = (v.coerceIn(0f, 1f) * 4095f).toInt()
        return linearToSrgbLut[idx]
    }

    class CalibrationAccumulator(
        private val gridW: Int = 33,
        private val gridH: Int = 25
    ) {
        private val size = gridW * gridH
        private val sumR = DoubleArray(size)
        private val sumGr = DoubleArray(size)
        private val sumGb = DoubleArray(size)
        private val sumB = DoubleArray(size)
        private val counts = IntArray(size)
        private var frameCount = 0

        fun accumulateYuvFrame(image: Image) {
            val w = image.width
            val h = image.height
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]

            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer
            val yRowStride = yPlane.rowStride
            val uvRowStride = uPlane.rowStride
            val uvPixelStride = uPlane.pixelStride

            val step = 2
            for (y in 0 until h step step) {
                val gy = ((y.toFloat() / h) * gridH).toInt().coerceIn(0, gridH - 1)
                val uvRow = (y shr 1) * uvRowStride
                val yRow = y * yRowStride
                for (x in 0 until w step step) {
                    val gx = ((x.toFloat() / w) * gridW).toInt().coerceIn(0, gridW - 1)
                    val yVal = (yBuf.get(yRow + x).toInt() and 0xFF)
                    val uvIndex = uvRow + (x shr 1) * uvPixelStride
                    val uVal = (uBuf.get(uvIndex).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(uvIndex).toInt() and 0xFF) - 128

                    val rByte = (yVal + 1.402f * vVal).toInt().coerceIn(1, 255)
                    val gByte = (yVal - 0.344136f * uVal - 0.714136f * vVal).toInt().coerceIn(1, 255)
                    val bByte = (yVal + 1.772f * uVal).toInt().coerceIn(1, 255)

                    val rLin = srgbToLinearLut[rByte].toDouble()
                    val gLin = srgbToLinearLut[gByte].toDouble()
                    val bLin = srgbToLinearLut[bByte].toDouble()

                    val idx = gy * gridW + gx
                    sumR[idx] += rLin
                    sumGr[idx] += gLin
                    sumGb[idx] += gLin
                    sumB[idx] += bLin
                    counts[idx]++
                }
            }
            frameCount++
        }

        fun buildProfile(name: String, cameraId: String, aspectKey: String): FlatFieldProfile {
            val avgR = FloatArray(size)
            val avgGr = FloatArray(size)
            val avgGb = FloatArray(size)
            val avgB = FloatArray(size)
            val lumaList = FloatArray(size)

            for (i in 0 until size) {
                val c = counts[i].coerceAtLeast(1).toDouble()
                avgR[i] = (sumR[i] / c).toFloat().coerceAtLeast(0.01f)
                avgGr[i] = (sumGr[i] / c).toFloat().coerceAtLeast(0.01f)
                avgGb[i] = (sumGb[i] / c).toFloat().coerceAtLeast(0.01f)
                avgB[i] = (sumB[i] / c).toFloat().coerceAtLeast(0.01f)
                lumaList[i] = 0.299f * avgR[i] + 0.587f * avgGr[i] + 0.114f * avgB[i]
            }

            // Haluskan grid dengan 2-pass separable Gaussian blur agar bebas noise & banding
            val smoothR = gaussianBlurGrid(gaussianBlurGrid(avgR, gridW, gridH), gridW, gridH)
            val smoothGr = gaussianBlurGrid(gaussianBlurGrid(avgGr, gridW, gridH), gridW, gridH)
            val smoothGb = gaussianBlurGrid(gaussianBlurGrid(avgGb, gridW, gridH), gridW, gridH)
            val smoothB = gaussianBlurGrid(gaussianBlurGrid(avgB, gridW, gridH), gridW, gridH)

            // Referensi netral: persentil ke-85 luminansi sehingga tepi terangkat & tint tengah ternetralkan
            val sortedLuma = lumaList.sortedArray()
            val targetRef = sortedLuma[(size * 0.85f).toInt().coerceIn(0, size - 1)].coerceAtLeast(0.08f)

            val gainR = FloatArray(size)
            val gainGr = FloatArray(size)
            val gainGb = FloatArray(size)
            val gainB = FloatArray(size)

            for (i in 0 until size) {
                gainR[i] = (targetRef / smoothR[i]).coerceIn(MIN_GAIN, MAX_GAIN)
                gainGr[i] = (targetRef / smoothGr[i]).coerceIn(MIN_GAIN, MAX_GAIN)
                gainGb[i] = (targetRef / smoothGb[i]).coerceIn(MIN_GAIN, MAX_GAIN)
                gainB[i] = (targetRef / smoothB[i]).coerceIn(MIN_GAIN, MAX_GAIN)
            }

            return FlatFieldProfile(
                name = name,
                cameraId = cameraId,
                aspectKey = aspectKey,
                gridWidth = gridW,
                gridHeight = gridH,
                gainR = gainR,
                gainGr = gainGr,
                gainGb = gainGb,
                gainB = gainB
            )
        }
    }

    /**
     * Pipeline tunggal bebas double-decode/double-encode:
     * 1. Bila tanpa crop 1:1, tanpa Flat Field, tanpa denoise, dan tanpa watermark:
     *    lewati decode & encode sepenuhnya (hanya lossless strip ICC).
     * 2. Jika ada pemrosesan: decode 1x (inMutable), crop in-place, Flat Field & denoise paralel
     *    multi-core, watermark dari cache, encode JPEG 1x + tulis seluruh EXIF 1x + strip ICC 1x.
     */
    fun processJpegSinglePass(
        rawJpegBytes: ByteArray,
        profile: FlatFieldProfile?,
        cropToSquare: Boolean,
        denoiseMode: String = "MEDIUM",
        denoiseStrength: Int = 55,
        extraIso: Int? = null,
        extraExposureNs: Long? = null,
        flatFieldApplied: Boolean = false,
        watermarkLogo: Bitmap? = null,
        watermarkCacheKey: String? = null,
        bokehConfig: BokehConfig? = null,
        timings: ProcessingTimings = ProcessingTimings()
    ): ByteArray {
        val effStrength = resolveDenoiseStrength(denoiseMode, denoiseStrength)
        val bokehActive = bokehConfig?.isActive == true
        val needProcessing = cropToSquare || profile != null || effStrength > 0 || watermarkLogo != null || bokehActive
        if (!needProcessing) {
            timings.bypassedEncode = true
            val tEnc = SystemClock.elapsedRealtime()
            val stripped = stripIccProfile(rawJpegBytes)
            timings.encodeJpegMs = SystemClock.elapsedRealtime() - tEnc
            return stripped
        }

        var working: Bitmap? = null
        return try {
            val originalExif = try {
                ExifInterface(ByteArrayInputStream(rawJpegBytes))
            } catch (_: Exception) {
                null
            }

            // 1. Decode 1x ke mutable sRGB Bitmap
            val tDec = SystemClock.elapsedRealtime()
            val opts = BitmapFactory.Options().apply {
                inMutable = true
                applySrgbDecodeOptions(this)
            }
            val decoded = BitmapFactory.decodeByteArray(rawJpegBytes, 0, rawJpegBytes.size, opts)
                ?: return stripIccProfile(rawJpegBytes)
            working = ensureSrgbBitmap(decoded)
            if (working !== decoded) {
                decoded.recycle()
            }
            timings.decodeMs = SystemClock.elapsedRealtime() - tDec

            // 2. Crop 1:1 langsung pada Bitmap tanpa re-encode JPEG perantara
            val tCrop = SystemClock.elapsedRealtime()
            if (cropToSquare) {
                val w0 = working.width
                val h0 = working.height
                if (w0 > 0 && h0 > 0 && abs(w0 - h0).toFloat() / maxOf(w0, h0) > 0.03f) {
                    val side = minOf(w0, h0)
                    val left = (w0 - side) / 2
                    val top = (h0 - side) / 2
                    val cropped = Bitmap.createBitmap(working, left, top, side, side)
                    if (cropped !== working) {
                        working.recycle()
                        working = cropped
                    }
                }
            }
            timings.cropMs = SystemClock.elapsedRealtime() - tCrop

            val w = working.width
            val h = working.height
            timings.width = w
            timings.height = h

            // 3. Koreksi Flat Field + WB dan Denoise pada satu IntArray yang sama (in-place + multi-core)
            if (profile != null || effStrength > 0) {
                val pixels = IntArray(w * h)
                working.getPixels(pixels, 0, w, 0, 0, w, h)

                if (profile != null) {
                    val tFf = SystemClock.elapsedRealtime()
                    val (_, cacheHit) = applyFlatFieldInPlace(pixels, w, h, profile)
                    timings.gainMapCacheHit = cacheHit
                    timings.flatFieldMs = SystemClock.elapsedRealtime() - tFf
                }

                if (effStrength > 0) {
                    val tDn = SystemClock.elapsedRealtime()
                    applyYCbCrEdgePreservingDenoise(pixels, w, h, effStrength)
                    timings.denoiseMs = SystemClock.elapsedRealtime() - tDn
                }

                if (!working.isMutable) {
                    val mutableOut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    working.recycle()
                    working = mutableOut
                }
                working.setPixels(pixels, 0, w, 0, 0, w, h)
            }

            // 3b. Bokeh optik opsional (sesuai gaya & titik fokus preview GPU)
            if (bokehActive && bokehConfig != null) {
                BokehProcessor.applyBokehInPlace(working, bokehConfig)
            }

            // 4. Watermark (opsional) dengan cache bitmap logo yang sudah diskala
            val tWm = SystemClock.elapsedRealtime()
            if (watermarkLogo != null && !watermarkLogo.isRecycled && watermarkCacheKey != null) {
                val targetW = (w * 0.14f).toInt().coerceAtLeast(64)
                val cachedLogo = getOrCacheScaledWatermark(watermarkCacheKey, watermarkLogo, targetW)
                val margin = (minOf(w, h) * 0.03f)
                Canvas(working).drawBitmap(
                    cachedLogo,
                    w - cachedLogo.width - margin,
                    h - cachedLogo.height - margin,
                    watermarkPaint
                )
            }
            timings.watermarkMs = SystemClock.elapsedRealtime() - tWm

            // 5. Encode JPEG tepat 1x di akhir + gabung seluruh EXIF 1x + lossless strip ICC 1x
            val tEnc = SystemClock.elapsedRealtime()
            val outBytes = compressWithExif(
                bitmap = working,
                estimatedSize = rawJpegBytes.size,
                originalExif = originalExif,
                extraIso = extraIso,
                extraExposureNs = extraExposureNs,
                flatFieldApplied = flatFieldApplied
            )
            working = null
            timings.encodeJpegMs = SystemClock.elapsedRealtime() - tEnc
            outBytes
        } catch (_: OutOfMemoryError) {
            System.gc()
            stripIccProfile(rawJpegBytes)
        } catch (_: Exception) {
            stripIccProfile(rawJpegBytes)
        } finally {
            working?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    /**
     * Wrapper kompatibilitas: meneruskan ke pipeline tunggal processJpegSinglePass.
     */
    fun applyToJpegBytes(
        rawJpegBytes: ByteArray,
        profile: FlatFieldProfile,
        denoiseMode: String = "MEDIUM",
        denoiseStrength: Int = 55
    ): ByteArray = processJpegSinglePass(
        rawJpegBytes = rawJpegBytes,
        profile = profile,
        cropToSquare = false,
        denoiseMode = denoiseMode,
        denoiseStrength = denoiseStrength,
        flatFieldApplied = true
    )

    /**
     * Wrapper kompatibilitas: meneruskan ke pipeline tunggal processJpegSinglePass.
     */
    fun applyDenoiseToJpegBytes(
        rawJpegBytes: ByteArray,
        denoiseMode: String,
        denoiseStrength: Int
    ): ByteArray = processJpegSinglePass(
        rawJpegBytes = rawJpegBytes,
        profile = null,
        cropToSquare = false,
        denoiseMode = denoiseMode,
        denoiseStrength = denoiseStrength,
        flatFieldApplied = false
    )

    fun resolveDenoiseStrength(mode: String, sliderStrength: Int): Int {
        if (mode == "OFF") return 0
        val base = when (mode) {
            "LIGHT" -> 0.55f
            "STRONG" -> 1.35f
            else -> 1.0f // MEDIUM
        }
        return (sliderStrength.coerceIn(0, 100) * base).toInt().coerceIn(0, 100)
    }

    private fun compressWithExif(
        bitmap: Bitmap,
        estimatedSize: Int,
        originalExif: ExifInterface?,
        extraIso: Int? = null,
        extraExposureNs: Long? = null,
        flatFieldApplied: Boolean = false
    ): ByteArray {
        val srgbBitmap = ensureSrgbBitmap(bitmap)
        val hasExifWork = originalExif != null || extraIso != null ||
            (extraExposureNs != null && extraExposureNs > 0) || flatFieldApplied

        if (!hasExifWork) {
            val outStream = ByteArrayOutputStream(estimatedSize.coerceAtLeast(16_384))
            try {
                srgbBitmap.compress(Bitmap.CompressFormat.JPEG, 95, outStream)
            } finally {
                if (srgbBitmap !== bitmap && !srgbBitmap.isRecycled) srgbBitmap.recycle()
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            return stripIccProfile(outStream.toByteArray())
        }

        var tempFile: File? = null
        return try {
            // Tulis langsung ke file sementara tanpa ByteArray perantara ganda di heap
            tempFile = File.createTempFile("bibicam_exif_", ".jpg")
            tempFile.outputStream().buffered(64 * 1024).use { fos ->
                srgbBitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos)
            }
            if (srgbBitmap !== bitmap && !srgbBitmap.isRecycled) srgbBitmap.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()

            val newExif = ExifInterface(tempFile.absolutePath)
            copyCommonExifTags(originalExif, newExif)
            if (extraIso != null) newExif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, extraIso.toString())
            if (extraExposureNs != null && extraExposureNs > 0) {
                newExif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (extraExposureNs / 1e9).toString())
            }
            if (flatFieldApplied) {
                newExif.setAttribute(ExifInterface.TAG_SOFTWARE, "BibiCam FlatField")
            }
            newExif.saveAttributes()
            stripIccProfile(tempFile.readBytes())
        } catch (_: Exception) {
            val fallback = ByteArrayOutputStream(estimatedSize.coerceAtLeast(16_384))
            if (!srgbBitmap.isRecycled) {
                srgbBitmap.compress(Bitmap.CompressFormat.JPEG, 95, fallback)
            }
            stripIccProfile(fallback.toByteArray())
        } finally {
            if (srgbBitmap !== bitmap && !srgbBitmap.isRecycled) srgbBitmap.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()
            tempFile?.delete()
        }
    }

    /**
     * Menerapkan gain map ke Bitmap (dipakai untuk preview Before/After).
     */
    fun applyToBitmap(
        source: Bitmap,
        profile: FlatFieldProfile,
        enableDenoise: Boolean,
        denoiseStrength: Int = 55
    ): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        applyFlatFieldInPlace(pixels, w, h, profile)

        if (enableDenoise && denoiseStrength > 0) {
            applyYCbCrEdgePreservingDenoise(pixels, w, h, denoiseStrength)
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun applyFlatFieldInPlace(
        pixels: IntArray,
        w: Int,
        h: Int,
        profile: FlatFieldProfile
    ): Pair<Unit, Boolean> {
        val (map, cacheHit) = getOrBuildGainMap(profile, w, h)
        val gw = map.gridWidth
        val gR = map.gainR
        val gG = map.gainG
        val gB = map.gainB
        val x0Arr = map.x0
        val x1Arr = map.x1
        val fxArr = map.fx
        val y0Arr = map.y0
        val y1Arr = map.y1
        val fyArr = map.fy

        // Pass 1: estimasi statistik Gray-World WB cepat (sampling 4x4, tabel koordinat dari cache)
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var statSamples = 0
        for (y in 0 until h step 4) {
            val gridRow0 = y0Arr[y] * gw
            val gridRow1 = y1Arr[y] * gw
            val fy = fyArr[y]
            val invFy = 1f - fy
            val rowOffset = y * w
            for (x in 0 until w step 4) {
                val fx = fxArr[x]
                val invFx = 1f - fx
                val w00 = invFx * invFy
                val w10 = fx * invFy
                val w01 = invFx * fy
                val w11 = fx * fy
                val ix0 = x0Arr[x]
                val ix1 = x1Arr[x]
                val i00 = gridRow0 + ix0
                val i10 = gridRow0 + ix1
                val i01 = gridRow1 + ix0
                val i11 = gridRow1 + ix1
                val gainR = gR[i00] * w00 + gR[i10] * w10 + gR[i01] * w01 + gR[i11] * w11
                val gainG = gG[i00] * w00 + gG[i10] * w10 + gG[i01] * w01 + gG[i11] * w11
                val gainB = gB[i00] * w00 + gB[i10] * w10 + gB[i01] * w01 + gB[i11] * w11
                val px = pixels[rowOffset + x]
                val r = srgbToLinearLut[(px shr 16) and 0xFF] * gainR
                val g = srgbToLinearLut[(px shr 8) and 0xFF] * gainG
                val b = srgbToLinearLut[px and 0xFF] * gainB
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                if (luma in 0.04f..0.92f) {
                    sumR += r
                    sumG += g
                    sumB += b
                    statSamples++
                }
            }
        }

        var wbR = 1.0f
        var wbG = 1.0f
        var wbB = 1.0f
        if (statSamples > 64) {
            val meanR = (sumR / statSamples).toFloat().coerceAtLeast(0.01f)
            val meanG = (sumG / statSamples).toFloat().coerceAtLeast(0.01f)
            val meanB = (sumB / statSamples).toFloat().coerceAtLeast(0.01f)
            val avgGray = (meanR + meanG + meanB) / 3f
            // Damping 0.45 agar tint sisa hilang tanpa membuat warna natural jadi pucat
            wbR = (1f + 0.45f * ((avgGray / meanR) - 1f)).coerceIn(0.82f, 1.22f)
            wbG = (1f + 0.45f * ((avgGray / meanG) - 1f)).coerceIn(0.88f, 1.15f)
            wbB = (1f + 0.45f * ((avgGray / meanB) - 1f)).coerceIn(0.82f, 1.22f)
        }

        // Pass 2: Paralel per chunk baris di beberapa core (in-place, hemat RAM)
        parallelForChunks(h, minRowsPerChunk = 128) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val gridRow0 = y0Arr[y] * gw
                val gridRow1 = y1Arr[y] * gw
                val fy = fyArr[y]
                val invFy = 1f - fy
                val rowOffset = y * w
                for (x in 0 until w) {
                    val fx = fxArr[x]
                    val invFx = 1f - fx
                    val w00 = invFx * invFy
                    val w10 = fx * invFy
                    val w01 = invFx * fy
                    val w11 = fx * fy
                    val ix0 = x0Arr[x]
                    val ix1 = x1Arr[x]
                    val i00 = gridRow0 + ix0
                    val i10 = gridRow0 + ix1
                    val i01 = gridRow1 + ix0
                    val i11 = gridRow1 + ix1
                    val gainR = (gR[i00] * w00 + gR[i10] * w10 + gR[i01] * w01 + gR[i11] * w11) * wbR
                    val gainG = (gG[i00] * w00 + gG[i10] * w10 + gG[i01] * w01 + gG[i11] * w11) * wbG
                    val gainB = (gB[i00] * w00 + gB[i10] * w10 + gB[i01] * w01 + gB[i11] * w11) * wbB
                    val idx = rowOffset + x
                    val px = pixels[idx]
                    val r = softClip(srgbToLinearLut[(px shr 16) and 0xFF] * gainR)
                    val g = softClip(srgbToLinearLut[(px shr 8) and 0xFF] * gainG)
                    val b = softClip(srgbToLinearLut[px and 0xFF] * gainB)
                    pixels[idx] = (0xFF shl 24) or (linearToByte(r) shl 16) or (linearToByte(g) shl 8) or linearToByte(b)
                }
            }
        }
        return Unit to cacheHit
    }

    /**
     * Menerapkan gain map 4-channel (R, Gr, Gb, B) langsung ke buffer RAW_SENSOR 16-bit
     * sebelum ditulis ke file DNG oleh DngCreator.
     */
    fun applyToRawBayerImage(
        rawImage: Image,
        characteristics: CameraCharacteristics,
        profile: FlatFieldProfile
    ) {
        val plane = rawImage.planes[0]
        val buf = plane.buffer.asShortBuffer()
        val w = rawImage.width
        val h = rawImage.height
        val rowStrideShorts = plane.rowStride / 2

        val cfa = characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        val whiteLevel = characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
        val blackPattern = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val blackLevels = IntArray(4) { i -> blackPattern?.getOffsetForIndex(i % 2, i / 2) ?: 64 }

        val gw = profile.gridWidth
        val gh = profile.gridHeight
        val invW = (gw - 1).toFloat() / (w - 1).coerceAtLeast(1)
        val invH = (gh - 1).toFloat() / (h - 1).coerceAtLeast(1)

        for (y in 0 until h) {
            val gy = (y * invH).toInt().coerceIn(0, gh - 1)
            val rowOff = y * rowStrideShorts
            for (x in 0 until w) {
                val gx = (x * invW).toInt().coerceIn(0, gw - 1)
                val gridIdx = gy * gw + gx
                val quad = ((y and 1) shl 1) or (x and 1)

                val gain = when (cfa) {
                    CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> when (quad) {
                        0 -> profile.gainR[gridIdx]
                        1 -> profile.gainGr[gridIdx]
                        2 -> profile.gainGb[gridIdx]
                        else -> profile.gainB[gridIdx]
                    }
                    CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> when (quad) {
                        0 -> profile.gainGr[gridIdx]
                        1 -> profile.gainR[gridIdx]
                        2 -> profile.gainB[gridIdx]
                        else -> profile.gainGb[gridIdx]
                    }
                    CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> when (quad) {
                        0 -> profile.gainGb[gridIdx]
                        1 -> profile.gainB[gridIdx]
                        2 -> profile.gainR[gridIdx]
                        else -> profile.gainGr[gridIdx]
                    }
                    else -> when (quad) { // BGGR
                        0 -> profile.gainB[gridIdx]
                        1 -> profile.gainGb[gridIdx]
                        2 -> profile.gainGr[gridIdx]
                        else -> profile.gainR[gridIdx]
                    }
                }

                val pos = rowOff + x
                val rawVal = buf.get(pos).toInt() and 0xFFFF
                val bl = blackLevels[quad]
                val corrected = (bl + ((rawVal - bl).coerceAtLeast(0) * gain).toInt())
                    .coerceIn(0, whiteLevel)
                buf.put(pos, corrected.toShort())
            }
        }
    }

    private fun softClip(v: Float): Float {
        if (v <= 0.88f) return v.coerceAtLeast(0f)
        val excess = v - 0.88f
        return 0.88f + 0.12f * (excess / (excess + 0.12f))
    }

    /**
     * Denoise YCbCr Edge-Preserving paralel multi-core:
     * - Setiap worker memproses rentang strip horizontal terpisah dengan salinan baris halo
     *   tanpa bentrok tulis & tanpa mengorbankan kualitas sedikit pun.
     */
    private fun applyYCbCrEdgePreservingDenoise(pixels: IntArray, w: Int, h: Int, strengthPercent: Int) {
        if (w < 3 || h < 3 || strengthPercent <= 0) return

        val s = (strengthPercent.coerceIn(0, 100)) / 100f
        val lumaThreshold = 10f + s * 34f
        val chromaYThreshold = 18f + s * 52f
        val chromaMix = (0.35f + s * 0.60f).coerceIn(0f, 0.95f)
        val lumaMix = (0.18f + s * 0.58f).coerceIn(0f, 0.76f)
        val invLumaThresh = 1f / lumaThreshold
        val invChromaThresh = 1f / chromaYThreshold
        val lumaCutoff = lumaThreshold * 1.8f
        val chromaCutoff = chromaYThreshold * 2.0f
        val passes = if (strengthPercent >= 75) 2 else 1

        val halo = 2
        // Salin snapshot baris tepi untuk chunk boundary agar worker paralel 100% bebas race condition
        val srcSnapshot = if (h >= 256 && workerCount > 1) pixels.copyOf() else pixels

        parallelForChunks(h, minRowsPerChunk = 128) { chunkStart, chunkEnd ->
            val tileH = 64
            val maxBufH = minOf(chunkEnd - chunkStart, tileH) + halo * 2
            val bufCap = w * maxBufH
            val yBuf = FloatArray(bufCap)
            val cbBuf = FloatArray(bufCap)
            val crBuf = FloatArray(bufCap)
            val outY = FloatArray(bufCap)
            val outCb = FloatArray(bufCap)
            val outCr = FloatArray(bufCap)

            var yStart = chunkStart
            while (yStart < chunkEnd) {
                val yEnd = minOf(chunkEnd, yStart + tileH)
                val extStart = maxOf(0, yStart - halo)
                val extEnd = minOf(h, yEnd + halo)
                val bh = extEnd - extStart
                val bSize = w * bh

                for (ly in 0 until bh) {
                    val srcRow = (extStart + ly) * w
                    val dstRow = ly * w
                    for (x in 0 until w) {
                        val px = srcSnapshot[srcRow + x]
                        val r = ((px shr 16) and 0xFF).toFloat()
                        val g = ((px shr 8) and 0xFF).toFloat()
                        val b = (px and 0xFF).toFloat()
                        val di = dstRow + x
                        yBuf[di] = 0.299f * r + 0.587f * g + 0.114f * b
                        cbBuf[di] = -0.168736f * r - 0.331264f * g + 0.5f * b
                        crBuf[di] = 0.5f * r - 0.418688f * g - 0.081312f * b
                    }
                }

                System.arraycopy(yBuf, 0, outY, 0, bSize)
                System.arraycopy(cbBuf, 0, outCb, 0, bSize)
                System.arraycopy(crBuf, 0, outCr, 0, bSize)

                for (pass in 0 until passes) {
                    val srcY = if (pass == 0) yBuf else outY
                    val srcCb = if (pass == 0) cbBuf else outCb
                    val srcCr = if (pass == 0) crBuf else outCr
                    val dstY = if (pass == 0) outY else yBuf
                    val dstCb = if (pass == 0) outCb else cbBuf
                    val dstCr = if (pass == 0) outCr else crBuf

                    for (ly in 1 until bh - 1) {
                        val row = ly * w
                        val rowUp = row - w
                        val rowDn = row + w
                        for (x in 1 until w - 1) {
                            val idx = row + x
                            val cy = srcY[idx]
                            val ccb = srcCb[idx]
                            val ccr = srcCr[idx]

                            var sumY = cy * 2.0f
                            var wY = 2.0f
                            var sumCb = ccb * 1.4f
                            var sumCr = ccr * 1.4f
                            var wC = 1.4f

                            fun tap(nIdx: Int, sw: Float) {
                                val ny = srcY[nIdx]
                                val dy = abs(ny - cy)
                                if (dy < lumaCutoff) {
                                    val t = dy * invLumaThresh
                                    val rw = sw / (1f + t * t * 2.2f)
                                    sumY += ny * rw
                                    wY += rw
                                }
                                if (dy < chromaCutoff) {
                                    val tc = dy * invChromaThresh
                                    val rcw = sw / (1f + tc * tc * 1.3f)
                                    sumCb += srcCb[nIdx] * rcw
                                    sumCr += srcCr[nIdx] * rcw
                                    wC += rcw
                                }
                            }

                            tap(rowUp + x - 1, 0.6f)
                            tap(rowUp + x, 1.0f)
                            tap(rowUp + x + 1, 0.6f)
                            tap(row + x - 1, 1.0f)
                            tap(row + x + 1, 1.0f)
                            tap(rowDn + x - 1, 0.6f)
                            tap(rowDn + x, 1.0f)
                            tap(rowDn + x + 1, 0.6f)

                            dstY[idx] = cy + ((sumY / wY) - cy) * lumaMix
                            dstCb[idx] = ccb + ((sumCb / wC) - ccb) * chromaMix
                            dstCr[idx] = ccr + ((sumCr / wC) - ccr) * chromaMix
                        }
                    }
                }

                val finalY = if (passes == 2) yBuf else outY
                val finalCb = if (passes == 2) cbBuf else outCb
                val finalCr = if (passes == 2) crBuf else outCr

                for (gy in yStart until yEnd) {
                    val ly = gy - extStart
                    val srcRow = ly * w
                    val dstRow = gy * w
                    for (x in 0 until w) {
                        val si = srcRow + x
                        val yy = finalY[si]
                        val cb = finalCb[si]
                        val cr = finalCr[si]
                        val r = (yy + 1.402f * cr).toInt().coerceIn(0, 255)
                        val g = (yy - 0.344136f * cb - 0.714136f * cr).toInt().coerceIn(0, 255)
                        val b = (yy + 1.772f * cb).toInt().coerceIn(0, 255)
                        pixels[dstRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                yStart = yEnd
            }
        }
    }

    private fun gaussianBlurGrid(src: FloatArray, w: Int, h: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val dst = FloatArray(src.size)
        val kernel = floatArrayOf(1f / 16f, 4f / 16f, 6f / 16f, 4f / 16f, 1f / 16f)

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (k in -2..2) {
                    val sx = (x + k).coerceIn(0, w - 1)
                    sum += src[row + sx] * kernel[k + 2]
                }
                tmp[row + x] = sum
            }
        }
        // Vertical pass
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                for (k in -2..2) {
                    val sy = (y + k).coerceIn(0, h - 1)
                    sum += tmp[sy * w + x] * kernel[k + 2]
                }
                dst[y * w + x] = sum
            }
        }
        return dst
    }

    internal fun copyCommonExifTags(src: ExifInterface?, dst: ExifInterface) {
        if (src == null) return
        val tags = arrayOf(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF
        )
        for (t in tags) {
            src.getAttribute(t)?.let { dst.setAttribute(t, it) }
        }
    }
}
