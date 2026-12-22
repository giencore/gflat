package com.bibicam.app.processing

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.pow

data class FlatFieldProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val cameraId: String,
    val aspectKey: String,
    val gridWidth: Int,
    val gridHeight: Int,
    val gainR: FloatArray,
    val gainGr: FloatArray,
    val gainGb: FloatArray,
    val gainB: FloatArray,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun key(): String = "$cameraId::$aspectKey"

    companion object {
        /**
         * Mengonversi profil hibrid JSON (BibiCamToneProfile dengan gainSmall [H][W][3])
         * menjadi FlatFieldProfile 4-kanal (R, Gr, Gb, B) yang dipakai live preview & save JPEG/RAW.
         */
        fun fromHybridProfile(
            hybrid: BibiCamToneProfile,
            cameraId: String,
            aspectKey: String
        ): FlatFieldProfile? {
            val sample = hybrid.gainSmall ?: return null
            val w = sample.width
            val h = sample.height
            val count = w * h
            if (count <= 0 || sample.data.size < count * 3) return null

            val ffStrength = (hybrid.sliders.ff / 100f).coerceIn(0f, 1f)
            val colorOnly = hybrid.sliders.mode == 0

            val gainR = FloatArray(count)
            val gainG = FloatArray(count)
            val gainB = FloatArray(count)

            for (i in 0 until count) {
                val base = i * 3
                var r = sample.data[base].coerceIn(0.5f, 3.0f)
                var g = sample.data[base + 1].coerceIn(0.5f, 3.0f)
                var b = sample.data[base + 2].coerceIn(0.5f, 3.0f)

                if (colorOnly) {
                    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceAtLeast(1e-4f)
                    r /= luma
                    g /= luma
                    b /= luma
                }

                if (ffStrength != 1f) {
                    r = r.coerceAtLeast(1e-4f).pow(ffStrength)
                    g = g.coerceAtLeast(1e-4f).pow(ffStrength)
                    b = b.coerceAtLeast(1e-4f).pow(ffStrength)
                }

                gainR[i] = r.coerceIn(0.5f, 3.0f)
                gainG[i] = g.coerceIn(0.5f, 3.0f)
                gainB[i] = b.coerceIn(0.5f, 3.0f)
            }

            return FlatFieldProfile(
                name = hybrid.name,
                cameraId = cameraId,
                aspectKey = aspectKey,
                gridWidth = w,
                gridHeight = h,
                gainR = gainR,
                gainGr = gainG.copyOf(),
                gainGb = gainG.copyOf(),
                gainB = gainB
            )
        }
    }
}

/**
 * Menyimpan multi-profil kalibrasi Flat Field per (cameraId + aspectRatio) di internal storage.
 * Mendukung simpan profil bernama, pilih profil aktif, hapus profil, dan reset semua.
 */
class FlatFieldRepository(context: Context) {

    private val storageDir = File(context.filesDir, "flat_field_profiles").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("bibicam_ff_active", Context.MODE_PRIVATE)

    fun listProfiles(cameraId: String? = null, aspectKey: String? = null): List<FlatFieldProfile> {
        val files = storageDir.listFiles { f -> f.extension == "json" } ?: return emptyList()
        return files.mapNotNull { readProfileFile(it) }
            .filter { p ->
                (cameraId == null || p.cameraId == cameraId) &&
                    (aspectKey == null || p.aspectKey == aspectKey)
            }
            .sortedByDescending { it.createdAtMs }
    }

    fun getActiveProfile(cameraId: String, aspectKey: String): FlatFieldProfile? {
        val activeId = prefs.getString("active_${cameraId}_${aspectKey}", null)
        if (activeId != null) {
            val f = File(storageDir, "$activeId.json")
            if (f.exists()) readProfileFile(f)?.let { return it }
        }
        // Fallback: profil terbaru untuk cameraId yang sama bila rasio spesifik belum dikalibrasi
        return listProfiles(cameraId, aspectKey).firstOrNull()
            ?: listProfiles(cameraId, null).firstOrNull()
    }

    fun setActiveProfile(profile: FlatFieldProfile) {
        prefs.edit()
            .putString("active_${profile.cameraId}_${profile.aspectKey}", profile.id)
            .apply()
    }

    fun saveAndActivateProfile(profile: FlatFieldProfile) {
        val json = JSONObject().apply {
            put("id", profile.id)
            put("name", profile.name)
            put("cameraId", profile.cameraId)
            put("aspectKey", profile.aspectKey)
            put("gridWidth", profile.gridWidth)
            put("gridHeight", profile.gridHeight)
            put("createdAtMs", profile.createdAtMs)
            put("gainR", floatArrayToJson(profile.gainR))
            put("gainGr", floatArrayToJson(profile.gainGr))
            put("gainGb", floatArrayToJson(profile.gainGb))
            put("gainB", floatArrayToJson(profile.gainB))
        }
        File(storageDir, "${profile.id}.json").writeText(json.toString())
        setActiveProfile(profile)
    }

    fun deleteProfile(profileId: String) {
        File(storageDir, "$profileId.json").delete()
    }

    fun resetAllForCamera(cameraId: String) {
        listProfiles(cameraId, null).forEach { deleteProfile(it.id) }
    }

    private fun readProfileFile(file: File): FlatFieldProfile? {
        return try {
            val obj = JSONObject(file.readText())
            FlatFieldProfile(
                id = obj.getString("id"),
                name = obj.getString("name"),
                cameraId = obj.getString("cameraId"),
                aspectKey = obj.getString("aspectKey"),
                gridWidth = obj.getInt("gridWidth"),
                gridHeight = obj.getInt("gridHeight"),
                gainR = jsonToFloatArray(obj.getJSONArray("gainR")),
                gainGr = jsonToFloatArray(obj.getJSONArray("gainGr")),
                gainGb = jsonToFloatArray(obj.getJSONArray("gainGb")),
                gainB = jsonToFloatArray(obj.getJSONArray("gainB")),
                createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun floatArrayToJson(arr: FloatArray): JSONArray {
        val ja = JSONArray()
        for (v in arr) ja.put(v.toDouble())
        return ja
    }

    private fun jsonToFloatArray(ja: JSONArray): FloatArray {
        val out = FloatArray(ja.length())
        for (i in 0 until ja.length()) out[i] = ja.getDouble(i).toFloat()
        return out
    }
}
