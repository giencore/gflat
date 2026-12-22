package com.bibicam.app.processing

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Nilai mentah slider (Int) sesuai rentang UI exact BibiCam Profile:
 * Default: cs 35, cw 40, es 65, ew 40, af 80, ff 100, tone 100, con 100, sat 100, lainnya 0.
 */
data class FlatFieldSliders(
    val ff: Int = 100,     // 0..100
    val af: Int = 80,      // 0..100
    val cs: Int = 35,      // 5..100
    val cw: Int = 40,      // 0..100
    val cr: Int = 0,       // -100..100 (raw Int)
    val cg: Int = 0,       // -100..100 (raw Int)
    val cb: Int = 0,       // -100..100 (raw Int)
    val cl: Int = 0,       // -50..50   (raw Int)
    val es: Int = 65,      // 20..100
    val ew: Int = 40,      // 0..100
    val ed: Int = 0,       // -60..60   (raw Int)
    val er: Int = 0,       // -30..30   (raw Int)
    val eg: Int = 0,       // -30..30   (raw Int)
    val eb: Int = 0,       // -30..30   (raw Int)
    val ev: Int = 0,       // -100..100 (-2..+2 EV)
    val temp: Int = 0,     // -100..100
    val tint: Int = 0,     // -100..100
    val con: Int = 100,    // 50..150
    val sat: Int = 100,    // 0..200
    val tone: Int = 100,   // 0..100 ("Intensitas")
    val rot: Int = 0,      // 0=Auto CW, 1=Auto CCW, 2=Tanpa putar, 3=Putar 180°
    val mode: Int = 0      // 0=Warna saja (default), 1=Warna + kecerahan
) {
    /**
     * Konversi PERSIS nilai Int slider -> parameter float algoritma.
     * cr, cg, cb, cl, er, eg, eb, ed tetap disimpan mentah (Int) dan dibagi 100 di rumus bagian B.
     */
    fun toParams(): ConvertedParams = ConvertedParams(
        ffStr = ff / 100f,
        cs = cs / 100f,
        cw = cw / 200f,
        es = es / 100f,
        ew = ew / 200f,
        af = af / 100f,
        ev = ev / 50f,
        temp = temp / 100f,
        tint = tint / 100f,
        con = con / 100f,
        sat = sat / 100f,
        tone = tone / 100f,
        cr = cr,
        cg = cg,
        cb = cb,
        cl = cl,
        er = er,
        eg = eg,
        eb = eb,
        ed = ed,
        rot = rot,
        mode = mode
    )

    companion object {
        val RANGES: Map<String, IntRange> = mapOf(
            "ff" to 0..100,
            "af" to 0..100,
            "cs" to 5..100,
            "cw" to 0..100,
            "cr" to -100..100,
            "cg" to -100..100,
            "cb" to -100..100,
            "cl" to -50..50,
            "es" to 20..100,
            "ew" to 0..100,
            "ed" to -60..60,
            "er" to -30..30,
            "eg" to -30..30,
            "eb" to -30..30,
            "ev" to -100..100,
            "temp" to -100..100,
            "tint" to -100..100,
            "con" to 50..150,
            "sat" to 0..200,
            "tone" to 0..100
        )
    }
}

data class ConvertedParams(
    val ffStr: Float,
    val cs: Float,
    val cw: Float,
    val es: Float,
    val ew: Float,
    val af: Float,
    val ev: Float,
    val temp: Float,
    val tint: Float,
    val con: Float,
    val sat: Float,
    val tone: Float,
    val cr: Int,
    val cg: Int,
    val cb: Int,
    val cl: Int,
    val er: Int,
    val eg: Int,
    val eb: Int,
    val ed: Int,
    val rot: Int,
    val mode: Int
)

/**
 * Representasi gain_small berukuran [height][width][3] (width = 64, row 0 = TOP)
 * yang dihitung SEKALI saat foto sampel flat field dipilih.
 */
class GainSmallSample(
    val width: Int,
    val height: Int,
    val data: FloatArray // flattened [y * width * 3 + x * 3 + ch]
) {
    fun get(x: Int, y: Int, ch: Int): Float = data[(y * width + x) * 3 + ch]

    fun toJson(): JSONObject = JSONObject().apply {
        put("width", width)
        put("height", height)
        val arr = JSONArray()
        for (v in data) arr.put(v.toDouble())
        put("data", arr)
    }

    fun toNested3dJson(): JSONArray {
        val rows = JSONArray()
        for (y in 0 until height) {
            val row = JSONArray()
            for (x in 0 until width) {
                val idx = (y * width + x) * 3
                val px = JSONArray()
                px.put((data[idx] * 10000f).roundToInt() / 10000.0)
                px.put((data[idx + 1] * 10000f).roundToInt() / 10000.0)
                px.put((data[idx + 2] * 10000f).roundToInt() / 10000.0)
                row.put(px)
            }
            rows.put(row)
        }
        return rows
    }

    companion object {
        fun fromJson(obj: JSONObject): GainSmallSample? {
            val w = obj.optInt("width", 0)
            val h = obj.optInt("height", 0)
            val ja = obj.optJSONArray("data") ?: return null
            if (w <= 0 || h <= 0 || ja.length() != w * h * 3) return null
            val out = FloatArray(ja.length())
            for (i in 0 until ja.length()) out[i] = ja.getDouble(i).toFloat()
            return GainSmallSample(w, h, out)
        }

        /**
         * Parse format hibrid 3D nested JSON array: gain[height][width][3]
         */
        fun fromNested3dJson(rows: JSONArray): GainSmallSample? {
            val h = rows.length()
            if (h <= 0) return null
            val firstRow = rows.optJSONArray(0) ?: return null
            val w = firstRow.length()
            if (w <= 0) return null
            val out = FloatArray(w * h * 3)
            for (y in 0 until h) {
                val row = rows.optJSONArray(y) ?: return null
                if (row.length() != w) return null
                for (x in 0 until w) {
                    val px = row.optJSONArray(x) ?: return null
                    if (px.length() < 3) return null
                    val base = (y * w + x) * 3
                    for (ch in 0 until 3) {
                        val v = px.optDouble(ch, Double.NaN)
                        if (!v.isFinite()) return null
                        out[base + ch] = v.toFloat().coerceIn(0.2f, 5.0f)
                    }
                }
            }
            return GainSmallSample(w, h, out)
        }
    }
}

/**
 * Profil lengkap yang dapat disimpan di filesDir (per cameraId + nama profil).
 */
data class BibiCamToneProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val cameraId: String,
    val sliders: FlatFieldSliders = FlatFieldSliders(),
    val gainSmall: GainSmallSample? = null,
    val flatFieldEnabled: Boolean = true,
    val autoCleanEnabled: Boolean = true,
    val presetName: String = "Natural",
    val createdAtMs: Long = System.currentTimeMillis()
)

class BibiCamProfileStore(filesDir: File) {
    private val dir = File(filesDir, "bibicam_gain_profiles").apply { mkdirs() }

    fun listAll(): List<BibiCamToneProfile> {
        return (dir.listFiles { f -> f.extension == "json" } ?: emptyArray())
            .mapNotNull { readFile(it) }
            .sortedByDescending { it.createdAtMs }
    }

    fun save(profile: BibiCamToneProfile) {
        val s = profile.sliders
        val json = JSONObject().apply {
            put("id", profile.id)
            put("name", profile.name)
            put("cameraId", profile.cameraId)
            put("flatFieldEnabled", profile.flatFieldEnabled)
            put("autoCleanEnabled", profile.autoCleanEnabled)
            put("presetName", profile.presetName)
            put("createdAtMs", profile.createdAtMs)
            put("sliders", JSONObject().apply {
                put("ff", s.ff); put("af", s.af)
                put("cs", s.cs); put("cw", s.cw)
                put("cr", s.cr); put("cg", s.cg); put("cb", s.cb); put("cl", s.cl)
                put("es", s.es); put("ew", s.ew); put("ed", s.ed)
                put("er", s.er); put("eg", s.eg); put("eb", s.eb)
                put("ev", s.ev); put("temp", s.temp); put("tint", s.tint)
                put("con", s.con); put("sat", s.sat); put("tone", s.tone)
                put("rot", s.rot); put("mode", s.mode)
            })
            profile.gainSmall?.let { put("gainSmall", it.toJson()) }
        }
        File(dir, "${profile.id}.json").writeText(json.toString())
    }

    /**
     * Impor profil JSON format hibrid: { sliders, preset, ff, opts: { mode, rot, auto }, gain: [H][W][3] }
     */
    fun importHybridJson(
        jsonText: String,
        name: String = "Profil Hibrid",
        cameraId: String = "0"
    ): BibiCamToneProfile? = runCatching {
        val obj = JSONObject(jsonText)
        val sj = obj.getJSONObject("sliders")
        val opts = obj.optJSONObject("opts")
        fun clamped(key: String, fallback: Int): Int {
            val range = FlatFieldSliders.RANGES[key] ?: return sj.optInt(key, fallback)
            return sj.optInt(key, fallback).coerceIn(range.first, range.last)
        }
        val mode = opts?.optInt("mode", sj.optInt("mode", 0)) ?: sj.optInt("mode", 0)
        val rot = opts?.optInt("rot", sj.optInt("rot", 0)) ?: sj.optInt("rot", 0)
        val sliders = FlatFieldSliders(
            ff = clamped("ff", 100),
            af = clamped("af", 80),
            cs = clamped("cs", 35),
            cw = clamped("cw", 40),
            cr = clamped("cr", 0),
            cg = clamped("cg", 0),
            cb = clamped("cb", 0),
            cl = clamped("cl", 0),
            es = clamped("es", 65),
            ew = clamped("ew", 40),
            ed = clamped("ed", 0),
            er = clamped("er", 0),
            eg = clamped("eg", 0),
            eb = clamped("eb", 0),
            ev = clamped("ev", 0),
            temp = clamped("temp", 0),
            tint = clamped("tint", 0),
            con = clamped("con", 100),
            sat = clamped("sat", 100),
            tone = clamped("tone", 100),
            rot = rot.coerceIn(0, 3),
            mode = if (mode == 1) 1 else 0
        )
        val gain = obj.optJSONArray("gain")?.let { GainSmallSample.fromNested3dJson(it) }
        val autoEnabled = opts?.optBoolean("auto", sliders.af > 0) ?: (sliders.af > 0)
        BibiCamToneProfile(
            name = name,
            cameraId = cameraId,
            sliders = sliders,
            gainSmall = gain,
            flatFieldEnabled = obj.optBoolean("ff", true),
            autoCleanEnabled = autoEnabled,
            presetName = obj.optString("preset", "Natural")
        )
    }.getOrNull()

    /**
     * Ekspor profil ke format JSON hibrid: { sliders, preset, ff, opts, gain[H][W][3] }
     */
    fun exportHybridJson(profile: BibiCamToneProfile): String {
        val s = profile.sliders
        return JSONObject().apply {
            put("sliders", JSONObject().apply {
                put("ff", s.ff); put("cs", s.cs); put("cw", s.cw)
                put("cr", s.cr); put("cg", s.cg); put("cb", s.cb); put("cl", s.cl)
                put("es", s.es); put("ew", s.ew); put("ed", s.ed)
                put("er", s.er); put("eg", s.eg); put("eb", s.eb)
                put("af", s.af); put("tone", s.tone)
                put("ev", s.ev); put("temp", s.temp); put("tint", s.tint)
                put("con", s.con); put("sat", s.sat)
            })
            put("preset", profile.presetName)
            put("ff", profile.flatFieldEnabled)
            put("opts", JSONObject().apply {
                put("mode", s.mode)
                put("rot", s.rot)
                put("auto", profile.autoCleanEnabled)
            })
            profile.gainSmall?.let { put("gain", it.toNested3dJson()) }
        }.toString()
    }

    /**
     * Memuat profil hibrid bawaan dari app/src/main/assets/profil_flatfield_hibrid.json
     */
    fun loadBundledHybridProfile(
        context: Context,
        assetName: String = "profil_flatfield_hibrid.json",
        cameraId: String = "0"
    ): BibiCamToneProfile? = runCatching {
        val text = context.assets.open(assetName).bufferedReader().use { it.readText() }
        importHybridJson(text, name = "Profil Hibrid Bawaan", cameraId = cameraId)
    }.getOrNull()

    fun delete(id: String) {
        File(dir, "$id.json").delete()
    }

    private fun readFile(file: File): BibiCamToneProfile? = runCatching {
        val obj = JSONObject(file.readText())
        val sj = obj.getJSONObject("sliders")
        val sliders = FlatFieldSliders(
            ff = sj.optInt("ff", 100),
            af = sj.optInt("af", 80),
            cs = sj.optInt("cs", 35),
            cw = sj.optInt("cw", 40),
            cr = sj.optInt("cr", 0),
            cg = sj.optInt("cg", 0),
            cb = sj.optInt("cb", 0),
            cl = sj.optInt("cl", 0),
            es = sj.optInt("es", 65),
            ew = sj.optInt("ew", 40),
            ed = sj.optInt("ed", 0),
            er = sj.optInt("er", 0),
            eg = sj.optInt("eg", 0),
            eb = sj.optInt("eb", 0),
            ev = sj.optInt("ev", 0),
            temp = sj.optInt("temp", 0),
            tint = sj.optInt("tint", 0),
            con = sj.optInt("con", 100),
            sat = sj.optInt("sat", 100),
            tone = sj.optInt("tone", 100),
            rot = sj.optInt("rot", 0),
            mode = sj.optInt("mode", 0)
        )
        BibiCamToneProfile(
            id = obj.getString("id"),
            name = obj.getString("name"),
            cameraId = obj.optString("cameraId", "0"),
            sliders = sliders,
            gainSmall = obj.optJSONObject("gainSmall")?.let { GainSmallSample.fromJson(it) },
            flatFieldEnabled = obj.optBoolean("flatFieldEnabled", true),
            autoCleanEnabled = obj.optBoolean("autoCleanEnabled", true),
            presetName = obj.optString("presetName", "Natural"),
            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
        )
    }.getOrNull()
}
