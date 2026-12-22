package com.bibicam.app.processing

import androidx.annotation.StringRes
import com.bibicam.app.R
import kotlin.math.pow

data class RgbVec(val r: Float, val g: Float, val b: Float)

data class TonePreset(
    val id: String,
    @StringRes val nameRes: Int,
    @StringRes val groupRes: Int,
    val ev: Float = 0f,
    val temp: Float = 0f,
    val tint: Float = 0f,
    val con: Float = 1f,
    val sat: Float = 1f,
    val shadow: RgbVec = RgbVec(0f, 0f, 0f),
    val high: RgbVec = RgbVec(0f, 0f, 0f),
    val fade: Float = 0f,
    val bw: Boolean = false,
    val mono: RgbVec = RgbVec(1f, 1f, 1f)
)

object Presets {

    val GROUPS: List<Int> = listOf(
        R.string.preset_group_basic,
        R.string.preset_group_cinematic,
        R.string.preset_group_film,
        R.string.preset_group_bw
    )

    val ALL: List<TonePreset> = listOf(
        // === Dasar ===
        TonePreset("natural", R.string.preset_natural, R.string.preset_group_basic),
        TonePreset("hangat", R.string.preset_warm, R.string.preset_group_basic, temp = 0.18f),
        TonePreset("dingin", R.string.preset_cool, R.string.preset_group_basic, temp = -0.18f),
        TonePreset("cerah", R.string.preset_bright, R.string.preset_group_basic, ev = 0.25f, con = 1.06f, sat = 1.06f),
        TonePreset("lembut", R.string.preset_soft, R.string.preset_group_basic, con = 0.90f, sat = 0.94f, fade = 0.03f),
        TonePreset("vivid", R.string.preset_vivid, R.string.preset_group_basic, con = 1.12f, sat = 1.28f),
        TonePreset("pastel", R.string.preset_pastel, R.string.preset_group_basic, ev = 0.18f, con = 0.88f, sat = 0.82f, fade = 0.06f, high = RgbVec(0.02f, 0.01f, 0.02f)),
        TonePreset("high_key", R.string.preset_high_key, R.string.preset_group_basic, ev = 0.55f, con = 0.92f, sat = 0.92f, fade = 0.05f),
        TonePreset("low_key", R.string.preset_low_key, R.string.preset_group_basic, ev = -0.45f, con = 1.22f, sat = 0.94f),

        // === Sinematik ===
        TonePreset("sinematik", R.string.preset_cinematic, R.string.preset_group_cinematic, con = 1.12f, sat = 0.96f, fade = 0.03f, shadow = RgbVec(-0.03f, 0.0f, 0.035f), high = RgbVec(0.04f, 0.015f, -0.025f)),
        TonePreset("teal_orange", R.string.preset_teal_orange, R.string.preset_group_cinematic, sat = 1.10f, con = 1.10f, shadow = RgbVec(-0.05f, 0.01f, 0.06f), high = RgbVec(0.07f, 0.02f, -0.06f)),
        TonePreset("moody", R.string.preset_moody, R.string.preset_group_cinematic, ev = -0.18f, con = 1.14f, sat = 0.76f, fade = 0.04f, shadow = RgbVec(-0.02f, 0.005f, 0.02f)),
        TonePreset("dramatis", R.string.preset_dramatic, R.string.preset_group_cinematic, ev = -0.10f, con = 1.32f, sat = 1.05f, shadow = RgbVec(-0.02f, -0.01f, 0.01f)),
        TonePreset("golden_hour", R.string.preset_golden_hour, R.string.preset_group_cinematic, temp = 0.28f, sat = 1.10f, con = 1.06f, shadow = RgbVec(0.03f, 0.005f, -0.03f), high = RgbVec(0.06f, 0.025f, -0.04f)),
        TonePreset("senja", R.string.preset_dusk, R.string.preset_group_cinematic, ev = -0.12f, temp = 0.16f, tint = 0.18f, con = 1.08f, sat = 1.05f, shadow = RgbVec(0.02f, -0.02f, 0.05f), high = RgbVec(0.05f, 0.01f, -0.01f)),
        TonePreset("matte", R.string.preset_matte, R.string.preset_group_cinematic, sat = 0.92f, con = 0.94f, fade = 0.07f, shadow = RgbVec(0.01f, 0.01f, 0.015f)),

        // === Film & retro ===
        TonePreset("film", R.string.preset_film, R.string.preset_group_film, con = 1.06f, sat = 0.94f, fade = 0.04f, shadow = RgbVec(0.01f, 0.01f, 0.02f), high = RgbVec(0.02f, 0.01f, -0.01f)),
        TonePreset("kodak", R.string.preset_kodak, R.string.preset_group_film, temp = 0.12f, con = 1.08f, sat = 1.12f, fade = 0.03f, shadow = RgbVec(0.01f, 0.005f, -0.01f), high = RgbVec(0.04f, 0.02f, -0.03f)),
        TonePreset("fuji", R.string.preset_fuji, R.string.preset_group_film, temp = -0.08f, tint = -0.10f, con = 1.05f, sat = 1.06f, fade = 0.02f, shadow = RgbVec(-0.01f, 0.02f, 0.015f)),
        TonePreset("polaroid", R.string.preset_polaroid, R.string.preset_group_film, ev = 0.08f, temp = 0.10f, con = 0.92f, sat = 0.85f, fade = 0.08f, shadow = RgbVec(0.02f, 0.015f, -0.01f), high = RgbVec(0.03f, 0.025f, 0.01f)),
        TonePreset("vintage", R.string.preset_vintage, R.string.preset_group_film, temp = 0.14f, sat = 0.78f, con = 1.04f, fade = 0.07f, shadow = RgbVec(0.02f, 0.01f, -0.01f), high = RgbVec(0.03f, 0.015f, -0.03f)),
        TonePreset("cross_process", R.string.preset_cross_process, R.string.preset_group_film, con = 1.16f, sat = 1.14f, shadow = RgbVec(-0.04f, 0.03f, 0.05f), high = RgbVec(0.06f, 0.04f, -0.05f)),
        TonePreset("hijau_segar", R.string.preset_fresh_green, R.string.preset_group_film, temp = -0.06f, tint = -0.16f, con = 1.05f, sat = 1.10f, shadow = RgbVec(-0.01f, 0.025f, 0.0f)),

        // === Hitam putih ===
        TonePreset("bw", R.string.preset_bw, R.string.preset_group_bw, bw = true),
        TonePreset("mono_kontras", R.string.preset_mono_contrast, R.string.preset_group_bw, bw = true, con = 1.32f),
        TonePreset("noir", R.string.preset_noir, R.string.preset_group_bw, ev = -0.10f, bw = true, con = 1.50f),
        TonePreset("mono_lembut", R.string.preset_mono_soft, R.string.preset_group_bw, bw = true, con = 0.88f, fade = 0.06f),
        TonePreset("selenium", R.string.preset_selenium, R.string.preset_group_bw, bw = true, con = 1.12f, mono = RgbVec(0.95f, 0.94f, 1.06f)),
        TonePreset("sepia", R.string.preset_sepia, R.string.preset_group_bw, bw = true, con = 1.05f, fade = 0.03f, mono = RgbVec(1.10f, 0.97f, 0.78f)),
        TonePreset("cyanotype", R.string.preset_cyanotype, R.string.preset_group_bw, bw = true, con = 1.10f, mono = RgbVec(0.78f, 0.97f, 1.12f))
    )

    /**
     * Fungsi grade dengan urutan WAJIB (1..7) di ruang sRGB biasa:
     * 1. x *= [2^ev*(1+.25*temp), 2^ev*(1-.2*tint), 2^ev*(1-.25*temp)]; clamp 0..1
     * 2. shadow/high tint: l = luma(x); x += (1-l)^2 * shadowRGB + l^2 * highRGB
     * 3. fade: x = x*(1-fade) + fade
     * 4. kontras: x = (x-.5)*con + .5
     * 5. saturasi / bw: l = luma(clamp(x)); x = l + (x-l) * (bw ? 0 : sat)
     * 6. mono: x *= monoRGB
     * 7. clamp 0..1
     */
    fun gradePixel(
        rIn: Float,
        gIn: Float,
        bIn: Float,
        preset: TonePreset,
        baseEv: Float,
        baseTemp: Float,
        baseTint: Float,
        baseCon: Float,
        baseSat: Float,
        toneIntensity: Float // slider "Intensitas" (0..1)
    ): FloatArray {
        val ev = baseEv + preset.ev * toneIntensity
        val temp = baseTemp + preset.temp * toneIntensity
        val tint = baseTint + preset.tint * toneIntensity
        val con = baseCon * (1f + (preset.con - 1f) * toneIntensity)
        val sat = baseSat * (1f + (preset.sat - 1f) * toneIntensity)
        val fade = preset.fade * toneIntensity

        val mul = 2.0f.pow(ev)
        // 1. Exposure + Temp + Tint
        var r = (rIn * mul * (1f + 0.25f * temp)).coerceIn(0f, 1f)
        var g = (gIn * mul * (1f - 0.20f * tint)).coerceIn(0f, 1f)
        var b = (bIn * mul * (1f - 0.25f * temp)).coerceIn(0f, 1f)

        // 2. Shadow / Highlight tint
        val l1 = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val shW = (1f - l1) * (1f - l1) * toneIntensity
        val hiW = l1 * l1 * toneIntensity
        r += shW * preset.shadow.r + hiW * preset.high.r
        g += shW * preset.shadow.g + hiW * preset.high.g
        b += shW * preset.shadow.b + hiW * preset.high.b

        // 3. Fade
        r = r * (1f - fade) + fade
        g = g * (1f - fade) + fade
        b = b * (1f - fade) + fade

        // 4. Kontras
        r = (r - 0.5f) * con + 0.5f
        g = (g - 0.5f) * con + 0.5f
        b = (b - 0.5f) * con + 0.5f

        // 5. Saturasi / Hitam Putih
        val lc = 0.2126f * r.coerceIn(0f, 1f) + 0.7152f * g.coerceIn(0f, 1f) + 0.0722f * b.coerceIn(0f, 1f)
        val effSat = if (preset.bw) sat * (1f - toneIntensity) else sat
        r = lc + (r - lc) * effSat
        g = lc + (g - lc) * effSat
        b = lc + (b - lc) * effSat

        // 6. Mono tint
        val mR = 1f + (preset.mono.r - 1f) * toneIntensity
        val mG = 1f + (preset.mono.g - 1f) * toneIntensity
        val mB = 1f + (preset.mono.b - 1f) * toneIntensity
        r *= mR; g *= mG; b *= mB

        // 7. Clamp 0..1
        return floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    }
}
