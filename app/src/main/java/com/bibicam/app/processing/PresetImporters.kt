package com.bibicam.app.processing

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class Lut3D(
    val name: String,
    val size: Int,
    val data: FloatArray, // length = size*size*size*3, urutan R paling cepat
    val sourceFormat: String, // "cube" atau "xmp"
    val ignoredWarnings: List<String> = emptyList()
) {
    /**
     * Interpolasi trilinear CPU (urutan merah paling cepat berganti).
     */
    fun sampleTrilinear(rIn: Float, gIn: Float, bIn: Float): FloatArray {
        val maxIdx = size - 1
        val rf = rIn.coerceIn(0f, 1f) * maxIdx
        val gf = gIn.coerceIn(0f, 1f) * maxIdx
        val bf = bIn.coerceIn(0f, 1f) * maxIdx

        val r0 = floor(rf).toInt().coerceIn(0, maxIdx)
        val g0 = floor(gf).toInt().coerceIn(0, maxIdx)
        val b0 = floor(bf).toInt().coerceIn(0, maxIdx)
        val r1 = min(r0 + 1, maxIdx)
        val g1 = min(g0 + 1, maxIdx)
        val b1 = min(b0 + 1, maxIdx)

        val dr = rf - r0; val dg = gf - g0; val db = bf - b0

        fun fetch(ri: Int, gi: Int, bi: Int, ch: Int): Float =
            data[((bi * size + gi) * size + ri) * 3 + ch]

        val out = FloatArray(3)
        for (ch in 0 until 3) {
            val c000 = fetch(r0, g0, b0, ch); val c100 = fetch(r1, g0, b0, ch)
            val c010 = fetch(r0, g1, b0, ch); val c110 = fetch(r1, g1, b0, ch)
            val c001 = fetch(r0, g0, b1, ch); val c101 = fetch(r1, g0, b1, ch)
            val c011 = fetch(r0, g1, b1, ch); val c111 = fetch(r1, g1, b1, ch)

            val c00 = c000 + (c100 - c000) * dr
            val c10 = c010 + (c110 - c010) * dr
            val c01 = c001 + (c101 - c001) * dr
            val c11 = c011 + (c111 - c011) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            out[ch] = c0 + (c1 - c0) * db
        }
        return out
    }
}

sealed class ImportResult {
    data class Success(val lut: Lut3D) : ImportResult()
    data class Error(val message: String) : ImportResult()
}

object CubeLutParser {

    fun parse(input: InputStream, fallbackName: String): ImportResult {
        var title = fallbackName.removeSuffix(".cube").removeSuffix(".CUBE")
        var size3d = 0
        var size1d = 0
        var domMin = floatArrayOf(0f, 0f, 0f)
        var domMax = floatArrayOf(1f, 1f, 1f)
        val rawTriples = ArrayList<Float>(33 * 33 * 33 * 3)

        try {
            BufferedReader(InputStreamReader(input)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    val trimmed = line!!.substringBefore('#').trim()
                    if (trimmed.isEmpty()) continue
                    val parts = trimmed.split(Regex("\\s+"))
                    when (parts[0].uppercase()) {
                        "TITLE" -> title = trimmed.substringAfter(" ").trim().trim('"').ifEmpty { title }
                        "LUT_3D_SIZE" -> size3d = parts.getOrNull(1)?.toIntOrNull()
                            ?: return ImportResult.Error("LUT_3D_SIZE tidak valid.")
                        "LUT_1D_SIZE" -> size1d = parts.getOrNull(1)?.toIntOrNull()
                            ?: return ImportResult.Error("LUT_1D_SIZE tidak valid.")
                        "DOMAIN_MIN" -> if (parts.size >= 4) {
                            domMin = floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                        }
                        "DOMAIN_MAX" -> if (parts.size >= 4) {
                            domMax = floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                        }
                        else -> {
                            if (parts.size >= 3) {
                                val r = parts[0].toFloatOrNull()
                                val g = parts[1].toFloatOrNull()
                                val b = parts[2].toFloatOrNull()
                                if (r != null && g != null && b != null) {
                                    rawTriples.add(r); rawTriples.add(g); rawTriples.add(b)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return ImportResult.Error("Gagal membaca file .cube: ${e.localizedMessage}")
        }

        if (size3d > 0) {
            val expected = size3d * size3d * size3d * 3
            if (rawTriples.size != expected) {
                return ImportResult.Error(
                    "Data LUT 3D tidak lengkap (ditemukan ${rawTriples.size / 3} entri, diharapkan ${expected / 3})."
                )
            }
            val arr = FloatArray(expected)
            for (i in 0 until expected step 3) {
                arr[i] = normalizeDomain(rawTriples[i], domMin[0], domMax[0])
                arr[i + 1] = normalizeDomain(rawTriples[i + 1], domMin[1], domMax[1])
                arr[i + 2] = normalizeDomain(rawTriples[i + 2], domMin[2], domMax[2])
            }
            return ImportResult.Success(Lut3D(title, size3d, arr, "cube"))
        }

        if (size1d > 0) {
            val expected = size1d * 3
            if (rawTriples.size != expected) {
                return ImportResult.Error("Data LUT 1D tidak lengkap.")
            }
            // Konversi 1D LUT ke 3D LUT 33^3 agar pipeline shader seragam
            val n = 33
            val arr = FloatArray(n * n * n * 3)
            var idx = 0
            for (b in 0 until n) {
                val bf = b.toFloat() / (n - 1)
                for (g in 0 until n) {
                    val gf = g.toFloat() / (n - 1)
                    for (r in 0 until n) {
                        val rf = r.toFloat() / (n - 1)
                        arr[idx++] = sample1D(rawTriples, size1d, rf, 0)
                        arr[idx++] = sample1D(rawTriples, size1d, gf, 1)
                        arr[idx++] = sample1D(rawTriples, size1d, bf, 2)
                    }
                }
            }
            return ImportResult.Success(Lut3D(title, n, arr, "cube"))
        }

        return ImportResult.Error("File .cube tidak memiliki header LUT_3D_SIZE atau LUT_1D_SIZE.")
    }

    private fun normalizeDomain(v: Float, minV: Float, maxV: Float): Float {
        val span = (maxV - minV).takeIf { abs(it) > 1e-5f } ?: 1f
        return ((v - minV) / span).coerceIn(0f, 1f)
    }

    private fun sample1D(triples: List<Float>, size: Int, x: Float, ch: Int): Float {
        val f = x.coerceIn(0f, 1f) * (size - 1)
        val i0 = floor(f).toInt().coerceIn(0, size - 1)
        val i1 = min(i0 + 1, size - 1)
        val t = f - i0
        val v0 = triples[i0 * 3 + ch]
        val v1 = triples[i1 * 3 + ch]
        return (v0 + (v1 - v0) * t).coerceIn(0f, 1f)
    }
}

/**
 * Parser Preset Lightroom (.xmp) namespace http://ns.adobe.com/camera-raw-settings/1.0/
 * Mengonversi parameter & kurva PCHIP ke LUT 3D 33^3 di CPU agar bisa diperlakukan seperti .cube.
 */
object XmpPresetParser {

    private const val CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/"
    private val HUE_CENTERS = floatArrayOf(0f, 30f, 60f, 120f, 180f, 240f, 270f, 300f)
    private val HSL_NAMES = arrayOf("Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta")

    fun parse(input: InputStream, fallbackName: String): ImportResult {
        val kv = mutableMapOf<String, String>()
        val curves = mutableMapOf<String, MutableList<Pair<Float, Float>>>()
        val ignored = linkedSetOf<String>()

        try {
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            parser.setInput(input, "UTF-8")

            var activeCurveKey: String? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        // Baca seluruh atribut dengan namespace crs:
                        for (i in 0 until parser.attributeCount) {
                            val aNs = parser.getAttributeNamespace(i)
                            val aName = parser.getAttributeName(i)
                            if (aNs == CRS_NS || aName.startsWith("crs:")) {
                                val clean = aName.substringAfter(':')
                                kv[clean] = parser.getAttributeValue(i)
                                checkIgnored(clean, ignored)
                            }
                        }
                        if (parser.namespace == CRS_NS || parser.name.startsWith("crs:")) {
                            val tag = parser.name.substringAfter(':')
                            checkIgnored(tag, ignored)
                            if (tag.startsWith("ToneCurvePV2012")) {
                                activeCurveKey = tag
                                curves.getOrPut(tag) { mutableListOf() }
                            } else {
                                val nextText = runCatching {
                                    if (parser.next() == XmlPullParser.TEXT) parser.text?.trim() else null
                                }.getOrNull()
                                if (!nextText.isNullOrEmpty() && activeCurveKey == null) {
                                    kv[tag] = nextText
                                }
                            }
                        } else if (parser.name == "li" && activeCurveKey != null) {
                            val ptText = parser.nextText().trim()
                            val xy = ptText.split(',')
                            if (xy.size == 2) {
                                val px = xy[0].trim().toFloatOrNull()
                                val py = xy[1].trim().toFloatOrNull()
                                if (px != null && py != null) {
                                    curves[activeCurveKey]?.add((px / 255f) to (py / 255f))
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name.substringAfter(':')
                        if (tag == activeCurveKey) activeCurveKey = null
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            return ImportResult.Error("Gagal parsing XMP Lightroom: ${e.localizedMessage}")
        }

        val name = kv["Name"]?.takeIf { it.isNotBlank() }
            ?: fallbackName.removeSuffix(".xmp").removeSuffix(".XMP")

        val ev = kv["Exposure2012"]?.toFloatOrNull() ?: 0f
        val temp = (kv["IncrementalTemperature"]?.toFloatOrNull() ?: 0f) / 100f
        val tint = (kv["IncrementalTint"]?.toFloatOrNull() ?: 0f) / 100f
        val con = 1f + (kv["Contrast2012"]?.toFloatOrNull() ?: 0f) / 100f
        val sat = 1f + (kv["Saturation"]?.toFloatOrNull() ?: 0f) / 100f
        val vib = (kv["Vibrance"]?.toFloatOrNull() ?: 0f) / 100f
        val highlights = (kv["Highlights2012"]?.toFloatOrNull() ?: 0f) / 100f
        val shadows = (kv["Shadows2012"]?.toFloatOrNull() ?: 0f) / 100f
        val whites = (kv["Whites2012"]?.toFloatOrNull() ?: 0f) / 100f
        val blacks = (kv["Blacks2012"]?.toFloatOrNull() ?: 0f) / 100f
        val bw = kv["ConvertToGrayscale"]?.equals("true", ignoreCase = true) == true

        val pShadows = (kv["ParametricShadows"]?.toFloatOrNull() ?: 0f) / 100f
        val pDarks = (kv["ParametricDarks"]?.toFloatOrNull() ?: 0f) / 100f
        val pLights = (kv["ParametricLights"]?.toFloatOrNull() ?: 0f) / 100f
        val pHighs = (kv["ParametricHighlights"]?.toFloatOrNull() ?: 0f) / 100f

        val hslHue = FloatArray(8) { i -> (kv["HueAdjustment${HSL_NAMES[i]}"]?.toFloatOrNull() ?: 0f) / 100f }
        val hslSat = FloatArray(8) { i -> (kv["SaturationAdjustment${HSL_NAMES[i]}"]?.toFloatOrNull() ?: 0f) / 100f }
        val hslLum = FloatArray(8) { i -> (kv["LuminanceAdjustment${HSL_NAMES[i]}"]?.toFloatOrNull() ?: 0f) / 100f }

        val stShHue = kv["SplitToningShadowHue"]?.toFloatOrNull() ?: 0f
        val stShSat = (kv["SplitToningShadowSaturation"]?.toFloatOrNull() ?: 0f) / 100f
        val stHiHue = kv["SplitToningHighlightHue"]?.toFloatOrNull() ?: 0f
        val stHiSat = (kv["SplitToningHighlightSaturation"]?.toFloatOrNull() ?: 0f) / 100f
        val stBal = (kv["SplitToningBalance"]?.toFloatOrNull() ?: 0f) / 100f

        val lutMaster = buildPchipLut256(curves["ToneCurvePV2012"])
        val lutR = buildPchipLut256(curves["ToneCurvePV2012Red"])
        val lutG = buildPchipLut256(curves["ToneCurvePV2012Green"])
        val lutB = buildPchipLut256(curves["ToneCurvePV2012Blue"])

        // Precompute ke 3D LUT 33^3 di CPU
        val n = 33
        val out = FloatArray(n * n * n * 3)
        var idx = 0
        val expMul = 2f.pow(ev)
        val balShift = stBal * 0.25f

        for (bi in 0 until n) {
            val b0 = bi.toFloat() / (n - 1)
            for (gi in 0 until n) {
                val g0 = gi.toFloat() / (n - 1)
                for (ri in 0 until n) {
                    val r0 = ri.toFloat() / (n - 1)

                    var r = (r0 * expMul * (1f + 0.25f * temp)).coerceIn(0f, 1f)
                    var g = (g0 * expMul * (1f - 0.20f * tint)).coerceIn(0f, 1f)
                    var b = (b0 * expMul * (1f - 0.25f * temp)).coerceIn(0f, 1f)

                    // Highlights / Shadows / Whites / Blacks / Parametric approximation
                    val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val toneShift =
                        shadows * (1f - lum).pow(2f) * 0.35f +
                        highlights * lum.pow(2f) * 0.35f +
                        blacks * (1f - lum).pow(3f) * 0.25f +
                        whites * lum.pow(3f) * 0.25f +
                        pShadows * (1f - lum).pow(2.5f) * 0.25f +
                        pDarks * (1f - abs(lum - 0.3f) * 2f).coerceAtLeast(0f) * 0.2f +
                        pLights * (1f - abs(lum - 0.7f) * 2f).coerceAtLeast(0f) * 0.2f +
                        pHighs * lum.pow(2.5f) * 0.25f
                    r = (r + toneShift).coerceIn(0f, 1f)
                    g = (g + toneShift).coerceIn(0f, 1f)
                    b = (b + toneShift).coerceIn(0f, 1f)

                    // Kontras
                    r = ((r - 0.5f) * con + 0.5f).coerceIn(0f, 1f)
                    g = ((g - 0.5f) * con + 0.5f).coerceIn(0f, 1f)
                    b = ((b - 0.5f) * con + 0.5f).coerceIn(0f, 1f)

                    // 8-color HSL (hue centers 0,30,60,120,180,240,270,300)
                    val hsv = rgbToHsv(r, g, b)
                    val dH = interpCircularHsl(hsv[0], hslHue) * 30f
                    val dS = interpCircularHsl(hsv[0], hslSat)
                    val dL = interpCircularHsl(hsv[0], hslLum) * 0.30f
                    val adjRgb = hsvToRgb(
                        (hsv[0] + dH + 360f) % 360f,
                        (hsv[1] * (1f + dS)).coerceIn(0f, 1f),
                        (hsv[2] + dL).coerceIn(0f, 1f)
                    )
                    r = adjRgb[0]; g = adjRgb[1]; b = adjRgb[2]

                    // Vibrance & Saturation / Grayscale
                    val l2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val vibBoost = 1f + vib * (1f - hsv[1])
                    val effSat = if (bw) 0f else sat * vibBoost
                    r = (l2 + (r - l2) * effSat).coerceIn(0f, 1f)
                    g = (l2 + (g - l2) * effSat).coerceIn(0f, 1f)
                    b = (l2 + (b - l2) * effSat).coerceIn(0f, 1f)

                    // Split Toning
                    if (stShSat > 0.001f || stHiSat > 0.001f) {
                        val shTint = hsvToRgb(stShHue, stShSat * 0.35f, 1f)
                        val hiTint = hsvToRgb(stHiHue, stHiSat * 0.35f, 1f)
                        val sw = (1f - (l2 + balShift).coerceIn(0f, 1f)).pow(2f)
                        val hw = (l2 + balShift).coerceIn(0f, 1f).pow(2f)
                        r = (r + sw * (shTint[0] - 0.5f) * 0.2f + hw * (hiTint[0] - 0.5f) * 0.2f).coerceIn(0f, 1f)
                        g = (g + sw * (shTint[1] - 0.5f) * 0.2f + hw * (hiTint[1] - 0.5f) * 0.2f).coerceIn(0f, 1f)
                        b = (b + sw * (shTint[2] - 0.5f) * 0.2f + hw * (hiTint[2] - 0.5f) * 0.2f).coerceIn(0f, 1f)
                    }

                    // ToneCurve PV2012 (Master + R/G/B PCHIP LUT 256)
                    r = applyLut256(lutR, applyLut256(lutMaster, r))
                    g = applyLut256(lutG, applyLut256(lutMaster, g))
                    b = applyLut256(lutB, applyLut256(lutMaster, b))

                    out[idx++] = r
                    out[idx++] = g
                    out[idx++] = b
                }
            }
        }

        return ImportResult.Success(Lut3D(name, n, out, "xmp", ignored.toList()))
    }

    private fun checkIgnored(key: String, ignored: MutableSet<String>) {
        when (key) {
            "Clarity2012", "Clarity" -> ignored.add("Clarity")
            "Texture" -> ignored.add("Texture")
            "Dehaze" -> ignored.add("Dehaze")
            "Sharpness" -> ignored.add("Sharpening")
            "LuminanceSmoothing", "ColorNoiseReduction" -> ignored.add("Noise Reduction")
            "GrainAmount" -> ignored.add("Grain")
            "PostCropVignetteAmount" -> ignored.add("Vignette")
            "CameraProfile", "Look" -> ignored.add("Camera Profile / Embedded LUT")
        }
    }

    /**
     * Interpolasi monoton PCHIP (Fritsch-Carlson) menjadi LUT 256 titik.
     */
    private fun buildPchipLut256(points: List<Pair<Float, Float>>?): FloatArray {
        val lut = FloatArray(256) { it / 255f }
        if (points.isNullOrEmpty() || points.size < 2) return lut
        val sorted = points.sortedBy { it.first }
        val k = sorted.size
        val xs = FloatArray(k) { sorted[it].first.coerceIn(0f, 1f) }
        val ys = FloatArray(k) { sorted[it].second.coerceIn(0f, 1f) }
        val dx = FloatArray(k - 1) { max(xs[it + 1] - xs[it], 1e-5f) }
        val m = FloatArray(k - 1) { (ys[it + 1] - ys[it]) / dx[it] }
        val tangents = FloatArray(k)
        tangents[0] = m[0]
        tangents[k - 1] = m[k - 2]
        for (i in 1 until k - 1) {
            tangents[i] = if (m[i - 1] * m[i] <= 0f) 0f else (m[i - 1] + m[i]) * 0.5f
        }
        for (i in 0 until k - 1) {
            if (abs(m[i]) < 1e-6f) {
                tangents[i] = 0f; tangents[i + 1] = 0f
            } else {
                val a = tangents[i] / m[i]
                val b = tangents[i + 1] / m[i]
                val s = a * a + b * b
                if (s > 9f) {
                    val t = 3f / kotlin.math.sqrt(s)
                    tangents[i] = t * a * m[i]
                    tangents[i + 1] = t * b * m[i]
                }
            }
        }
        for (j in 0..255) {
            val x = j / 255f
            if (x <= xs.first()) { lut[j] = ys.first(); continue }
            if (x >= xs.last()) { lut[j] = ys.last(); continue }
            var seg = 0
            while (seg < k - 2 && x > xs[seg + 1]) seg++
            val h = dx[seg]
            val t = (x - xs[seg]) / h
            val t2 = t * t; val t3 = t2 * t
            val h00 = 2 * t3 - 3 * t2 + 1
            val h10 = t3 - 2 * t2 + t
            val h01 = -2 * t3 + 3 * t2
            val h11 = t3 - t2
            lut[j] = (h00 * ys[seg] + h10 * h * tangents[seg] + h01 * ys[seg + 1] + h11 * h * tangents[seg + 1])
                .coerceIn(0f, 1f)
        }
        return lut
    }

    private fun applyLut256(lut: FloatArray, v: Float): Float =
        lut[(v.coerceIn(0f, 1f) * 255f).toInt()]

    private fun interpCircularHsl(hueDeg: Float, values: FloatArray): Float {
        for (i in 0 until 8) {
            val c0 = HUE_CENTERS[i]
            val c1 = if (i < 7) HUE_CENTERS[i + 1] else 360f
            if (hueDeg in c0..c1) {
                val t = (hueDeg - c0) / (c1 - c0)
                val v1 = values[(i + 1) % 8]
                return values[i] + (v1 - values[i]) * t
            }
        }
        return 0f
    }

    private fun rgbToHsv(r: Float, g: Float, b: Float): FloatArray {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val h = when {
            d < 1e-5f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (mx < 1e-5f) 0f else d / mx
        return floatArrayOf(h, s, mx)
    }

    private fun hsvToRgb(h: Float, s: Float, v: Float): FloatArray {
        val c = v * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return floatArrayOf(r1 + m, g1 + m, b1 + m)
    }
}

/**
 * Repositori persistensi preset impor di filesDir:
 * - Resolusi nama bentrok otomatis dengan akhiran " (2)", dst.
 * - Hapus satu preset (tekan lama) dan hapus semua preset impor.
 * - Helper traversal SAF OpenDocumentTree rekursif untuk .xmp / .cube.
 */
class ImportedPresetRepository(private val context: Context) {

    private val dir = File(context.filesDir, "imported_luts").apply { mkdirs() }

    fun listSavedNames(): List<String> {
        return (dir.listFiles { f -> f.extension == "bibilut" } ?: emptyArray())
            .map { it.nameWithoutExtension }
            .sorted()
    }

    fun saveLut(lut: Lut3D): String {
        val uniqueName = makeUniqueName(lut.name)
        val file = File(dir, "$uniqueName.bibilut")
        DataOutputStream(file.outputStream().buffered()).use { dos ->
            dos.writeUTF(uniqueName)
            dos.writeUTF(lut.sourceFormat)
            dos.writeInt(lut.size)
            for (v in lut.data) dos.writeFloat(v)
        }
        return uniqueName
    }

    fun loadLut(name: String): Lut3D? {
        val file = File(dir, "$name.bibilut")
        if (!file.exists()) return null
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { dis ->
                val storedName = dis.readUTF()
                val fmt = dis.readUTF()
                val size = dis.readInt()
                val data = FloatArray(size * size * size * 3)
                for (i in data.indices) data[i] = dis.readFloat()
                Lut3D(storedName, size, data, fmt)
            }
        }.getOrNull()
    }

    fun deleteOne(name: String): Boolean = File(dir, "$name.bibilut").delete()

    fun deleteAll() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun makeUniqueName(base: String): String {
        val clean = base.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifEmpty { "Preset" }
        val existing = listSavedNames().toSet()
        if (clean !in existing) return clean
        var idx = 2
        while ("$clean ($idx)" in existing) idx++
        return "$clean ($idx)"
    }

    /**
     * Traversal rekursif SAF OpenDocumentTree untuk menemukan seluruh file .xmp & .cube.
     */
    fun collectPresetsFromTree(treeUri: Uri): List<Pair<Uri, String>> {
        val found = mutableListOf<Pair<Uri, String>>()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        walkDirectory(treeUri, rootDocId, found)
        return found
    }

    private fun walkDirectory(treeUri: Uri, parentDocId: String, out: MutableList<Pair<Uri, String>>) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0)
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walkDirectory(treeUri, docId, out)
                } else {
                    val lower = name.lowercase()
                    if (lower.endsWith(".cube") || lower.endsWith(".xmp")) {
                        out.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId) to name)
                    }
                }
            }
        }
    }
}
