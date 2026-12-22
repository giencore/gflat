package com.bibicam.app.storage

import android.content.Context
import android.graphics.Color
import com.bibicam.app.camera.AspectRatioOption

enum class GalleryAppOption(
    val label: String,
    val description: String,
    val packageName: String?
) {
    INTERNAL(
        label = "Galeri Bawaan Kamera",
        description = "Membuka foto di penampil bawaan BibiCam",
        packageName = null
    ),
    SYSTEM_DEFAULT(
        label = "Galeri Bawaan HP",
        description = "Otomatis membuka galeri asli HP (Xiaomi, Samsung, OPPO, Vivo, dll.)",
        packageName = null
    ),
    GOOGLE_PHOTOS(
        label = "Google Photos",
        description = "Membuka di Google Photos (fallback ke bawaan kamera jika tidak tersedia)",
        packageName = "com.google.android.apps.photos"
    );

    companion object {
        val OEM_GALLERY_PACKAGES = listOf(
            "com.miui.gallery",          // Xiaomi / Redmi / POCO
            "com.sec.android.gallery3d", // Samsung
            "com.coloros.gallery3d",     // OPPO / Realme
            "com.oplus.gallery",         // OPPO / OnePlus / Realme
            "com.oneplus.gallery",       // OnePlus
            "com.heytap.gallery",        // OPPO / Realme
            "com.vivo.gallery",          // Vivo / iQOO
            "com.bbk.gallery",           // Vivo
            "com.huawei.photos",         // Huawei
            "com.hihonor.photos",        // Honor
            "com.asus.gallery",          // ASUS
            "com.sonyericsson.album",    // Sony
            "com.lge.gallery",           // LG
            "com.motorola.MotGallery2",  // Motorola
            "com.transsion.gallery",     // Infinix / Tecno / Itel
            "com.nubia.gallery",         // Nubia
            "com.zte.gallery",           // ZTE
            "com.android.gallery3d"      // AOSP / OEM lain
        )

        fun fromStored(value: String?): GalleryAppOption = when (value) {
            "XIAOMI", "SYSTEM_DEFAULT" -> SYSTEM_DEFAULT
            "GOOGLE_PHOTOS" -> GOOGLE_PHOTOS
            else -> INTERNAL
        }
    }
}

class AppSettings(context: Context) {

    private val prefs = context.getSharedPreferences("bibicam_settings", Context.MODE_PRIVATE)

    var gridEnabled: Boolean
        get() = prefs.getBoolean("grid_enabled", true)
        set(v) = prefs.edit().putBoolean("grid_enabled", v).apply()

    var shutterSoundEnabled: Boolean
        get() = prefs.getBoolean("shutter_sound", false)
        set(v) = prefs.edit().putBoolean("shutter_sound", v).apply()

    var timerSeconds: Int
        get() = prefs.getInt("timer_seconds", 0)
        set(v) = prefs.edit().putInt("timer_seconds", v).apply()

    var aspectRatio: AspectRatioOption
        get() = runCatching {
            AspectRatioOption.valueOf(prefs.getString("aspect_ratio", AspectRatioOption.RATIO_4_3.name)!!)
        }.getOrDefault(AspectRatioOption.RATIO_4_3)
        set(v) = prefs.edit().putString("aspect_ratio", v.name).apply()

    var flatFieldEnabled: Boolean
        get() = prefs.getBoolean("flat_field_enabled", true)
        set(v) = prefs.edit().putBoolean("flat_field_enabled", v).apply()

    var saveRawDng: Boolean
        get() = prefs.getBoolean("save_raw_dng", false)
        set(v) = prefs.edit().putBoolean("save_raw_dng", v).apply()

    var histogramEnabled: Boolean
        get() = prefs.getBoolean("histogram_enabled", false)
        set(v) = prefs.edit().putBoolean("histogram_enabled", v).apply()

    // Focus Peaking (GPU OpenGL ES 3.0)
    var focusPeakingEnabled: Boolean
        get() = prefs.getBoolean("focus_peaking_enabled", false)
        set(v) = prefs.edit().putBoolean("focus_peaking_enabled", v).apply()

    var focusPeakingColorName: String
        get() = prefs.getString("focus_peaking_color", "RED") ?: "RED"
        set(v) = prefs.edit().putString("focus_peaking_color", v).apply()

    val focusPeakingColorArgb: Int
        get() = when (focusPeakingColorName) {
            "GREEN" -> Color.argb(255, 34, 224, 98)
            "YELLOW" -> Color.argb(255, 255, 214, 10)
            "WHITE" -> Color.argb(255, 255, 255, 255)
            else -> Color.argb(255, 255, 42, 42)
        }

    // Level sensitivitas: LOW (Rendah), MEDIUM (Sedang - default), HIGH (Tinggi)
    var focusPeakingLevel: String
        get() = prefs.getString("focus_peaking_level", "MEDIUM") ?: "MEDIUM"
        set(v) {
            val norm = when (v) {
                "LOW", "HIGH" -> v
                else -> "MEDIUM"
            }
            val syncedSens = when (norm) {
                "LOW" -> 30
                "HIGH" -> 88
                else -> 60
            }
            prefs.edit()
                .putString("focus_peaking_level", norm)
                .putInt("focus_peaking_sensitivity", syncedSens)
                .apply()
        }

    val focusPeakingLevelInt: Int
        get() = when (focusPeakingLevel) {
            "LOW" -> 0
            "HIGH" -> 2
            else -> 1
        }

    var focusPeakingManualOnly: Boolean
        get() = prefs.getBoolean("focus_peaking_manual_only", false)
        set(v) = prefs.edit().putBoolean("focus_peaking_manual_only", v).apply()

    var focusPeakingSensitivity: Int
        get() = prefs.getInt("focus_peaking_sensitivity", 60)
        set(v) {
            val clamped = v.coerceIn(10, 100)
            val syncedLevel = when {
                clamped <= 42 -> "LOW"
                clamped >= 76 -> "HIGH"
                else -> "MEDIUM"
            }
            prefs.edit()
                .putInt("focus_peaking_sensitivity", clamped)
                .putString("focus_peaking_level", syncedLevel)
                .apply()
        }

    // Denoise (reduksi noise chroma + luma edge-preserving)
    var denoiseMode: String
        get() = prefs.getString("denoise_mode", "MEDIUM") ?: "MEDIUM"
        set(v) = prefs.edit().putString("denoise_mode", v).apply()

    var denoiseStrength: Int
        get() = prefs.getInt("denoise_strength", 55)
        set(v) = prefs.edit().putInt("denoise_strength", v.coerceIn(0, 100)).apply()

    // Video
    var videoResolutionHeight: Int
        get() = prefs.getInt("video_res_height", 1080)
        set(v) = prefs.edit().putInt("video_res_height", v).apply()

    var videoFps: Int
        get() = prefs.getInt("video_fps", 30)
        set(v) = prefs.edit().putInt("video_fps", v).apply()

    var videoStabilization: Boolean
        get() = prefs.getBoolean("video_stabilization", true)
        set(v) = prefs.edit().putBoolean("video_stabilization", v).apply()

    var videoMicEnabled: Boolean
        get() = prefs.getBoolean("video_mic_enabled", true)
        set(v) = prefs.edit().putBoolean("video_mic_enabled", v).apply()

    // Layar live view tetap menyala selama durasi ini (detik). -1 = selalu aktif, 0 = ikuti sistem.
    var screenTimeoutSeconds: Int
        get() = prefs.getInt("screen_timeout_seconds", 60)
        set(v) = prefs.edit().putInt("screen_timeout_seconds", v).apply()

    // Pilihan aplikasi galeri untuk membuka hasil foto/video
    var galleryApp: GalleryAppOption
        get() = GalleryAppOption.fromStored(prefs.getString("gallery_app", GalleryAppOption.INTERNAL.name))
        set(v) = prefs.edit().putString("gallery_app", v.name).apply()

    // Storage subfolder
    var albumName: String
        get() = prefs.getString("album_name", "BibiCam") ?: "BibiCam"
        set(v) = prefs.edit().putString("album_name", v.ifBlank { "BibiCam" }).apply()

    // Bokeh optik real-time (GPU OpenGL ES 3.0 + JPEG)
    var bokehStyle: String
        get() = prefs.getString("bokeh_style", "OFF") ?: "OFF"
        set(v) = prefs.edit().putString("bokeh_style", v).apply()

    var bokehIntensity: Float
        get() = prefs.getFloat("bokeh_intensity", 0.65f).coerceIn(0f, 1f)
        set(v) = prefs.edit().putFloat("bokeh_intensity", v.coerceIn(0f, 1f)).apply()

    var bokehFocusRadius: Float
        get() = prefs.getFloat("bokeh_focus_radius", 0.28f).coerceIn(0.12f, 0.55f)
        set(v) = prefs.edit().putFloat("bokeh_focus_radius", v.coerceIn(0.12f, 0.55f)).apply()
}
