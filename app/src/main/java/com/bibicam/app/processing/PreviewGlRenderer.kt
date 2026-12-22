package com.bibicam.app.processing

import android.opengl.GLES30
import android.util.Log

/**
 * Kumpulan shader OpenGL ES 3.0 untuk viewfinder real-time 30/60fps:
 * 1. Passthrough + Flat Field (dijalankan sendiri saat Focus Peaking OFF -> 0 biaya peaking).
 * 2. Peaking Edge Pass: pre-blur ringan (bilinear GPU), Rec.709 luma, Sobel 3x3 dalam ruang dp layar
 *    (konsisten 1-1.5 dp di semua resolusi preview & DPI), filter ketajaman optik, dan threshold adaptif ISO
 *    dengan kurva smoothstep (tanpa tepi bergerigi).
 * 3. Peaking Temporal Pass: penipisan ridge halus searah normal (tanpa blok warna),
 *    penekanan tepi noise terisolasi, dan stabilisasi temporal antar-frame bebas kedip.
 * 4. Composite Pass: menggabungkan frame kamera tajam + Flat Field + overlay peaking halus (preview-only).
 */
object PreviewGlRenderer {

    private const val TAG = "PreviewGlRenderer"
    private val glHelper = GainMapGlHelper()

    // Dipertahankan untuk kompatibilitas referensi lama
    const val VERTEX_SHADER = """
#version 300 es
in vec4 aPosition;
in vec2 aTexCoord;
uniform mat4 uTexMatrix;
out vec2 vTexCoord;
void main() {
    gl_Position = aPosition;
    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
}
"""

    const val FRAGMENT_SHADER_OES = """
#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uCameraTex;
uniform sampler2D uGainMapTex;
uniform int uApplyGain;
in vec2 vTexCoord;
out vec4 fragColor;
void main() {
    vec3 color = texture(uCameraTex, vTexCoord).rgb;
    if (uApplyGain == 1) {
        vec3 gain = texture(uGainMapTex, vTexCoord).rgb;
        color = clamp(color * gain, 0.0, 1.0);
    }
    fragColor = vec4(color, 1.0);
}
"""

    // === Shader pipeline GPU Focus Peaking + Flat Field ===

    const val FULLSCREEN_VERTEX_SHADER = """
#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
out vec2 vScreenUv;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vScreenUv = aTexCoord;
}
"""

    /**
     * Pass cepat saat Focus Peaking OFF (atau opacity == 0):
     * hanya merender preview kamera + Flat Field opsional tanpa menghitung shader tepi sama sekali.
     */
    const val FRAGMENT_SHADER_PASSTHROUGH = """
#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uCameraTex;
uniform sampler2D uGainMapTex;
uniform int uApplyGain;
uniform mat4 uCamUvMatrix;
in vec2 vScreenUv;
out vec4 fragColor;
void main() {
    vec2 camUv = (uCamUvMatrix * vec4(vScreenUv, 0.0, 1.0)).xy;
    vec3 color = texture(uCameraTex, clamp(camUv, 0.0, 1.0)).rgb;
    if (uApplyGain == 1) {
        vec2 gainUv = vec2(vScreenUv.x, 1.0 - vScreenUv.y);
        vec3 gain = texture(uGainMapTex, clamp(gainUv, 0.0, 1.0)).rgb;
        color = clamp(color * gain, 0.0, 1.0);
    }
    fragColor = vec4(color, 1.0);
}
"""

    /**
     * Pass 1 (FBO offscreen):
     * - Pre-blur ringan via GL_LINEAR offset setengah langkah + bobot Gaussian
     * - Sobel 3x3 dalam koordinat layar (uSampleStep berdasarkan dp, BUKAN piksel sumber)
     * - Penolakan bokeh halus via rasio gradien sempit vs lebar
     * - Threshold adaptif naik halus saat ISO tinggi
     * - Output: R = edgeScore (smoothstep 0..1), G = nx*0.5+0.5, B = ny*0.5+0.5
     */
    const val FRAGMENT_SHADER_PEAKING_EDGE = """
#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uCameraTex;
uniform mat4 uCamUvMatrix;
uniform vec2 uSampleStep;   // (lineWidthPx / viewW, lineWidthPx / viewH) -> konsisten 1-1.5 dp
uniform float uEdgeLow;
uniform float uEdgeHigh;
uniform float uIsoValue;
in vec2 vScreenUv;
out vec4 fragColor;

float sampleLuma(vec2 suv) {
    vec2 cuv = (uCamUvMatrix * vec4(clamp(suv, 0.0, 1.0), 0.0, 1.0)).xy;
    vec3 rgb = texture(uCameraTex, clamp(cuv, 0.0, 1.0)).rgb;
    return dot(rgb, vec3(0.2126, 0.7152, 0.0722));
}

// Pre-blur ringan agar noise piksel sensor teredam sebelum Sobel
float sampleSmoothLuma(vec2 suv, vec2 halfStep) {
    float c = sampleLuma(suv) * 0.40;
    float s = (
        sampleLuma(suv + vec2(halfStep.x, 0.0)) +
        sampleLuma(suv - vec2(halfStep.x, 0.0)) +
        sampleLuma(suv + vec2(0.0, halfStep.y)) +
        sampleLuma(suv - vec2(0.0, halfStep.y))
    ) * 0.15;
    return c + s;
}

void main() {
    vec2 d = uSampleStep * 0.85;
    vec2 hd = uSampleStep * 0.42;

    float tl = sampleSmoothLuma(vScreenUv + vec2(-d.x,  d.y), hd);
    float tc = sampleSmoothLuma(vScreenUv + vec2( 0.0,  d.y), hd);
    float tr = sampleSmoothLuma(vScreenUv + vec2( d.x,  d.y), hd);
    float ml = sampleSmoothLuma(vScreenUv + vec2(-d.x,  0.0), hd);
    float mr = sampleSmoothLuma(vScreenUv + vec2( d.x,  0.0), hd);
    float bl = sampleSmoothLuma(vScreenUv + vec2(-d.x, -d.y), hd);
    float bc = sampleSmoothLuma(vScreenUv + vec2( 0.0, -d.y), hd);
    float br = sampleSmoothLuma(vScreenUv + vec2( d.x, -d.y), hd);

    float gx = -tl + tr - 2.0 * ml + 2.0 * mr - bl + br;
    float gy = -tl - 2.0 * tc - tr + bl + 2.0 * bc + br;
    float mag = length(vec2(gx, gy));

    // Pembanding jarak lebar untuk menolak tepi bokeh / transisi lambat agar tidak jadi blok warna
    vec2 wStep = d * 2.4;
    float l2 = sampleLuma(vScreenUv + vec2(-wStep.x, 0.0));
    float r2 = sampleLuma(vScreenUv + vec2( wStep.x, 0.0));
    float t2 = sampleLuma(vScreenUv + vec2( 0.0,  wStep.y));
    float b2 = sampleLuma(vScreenUv + vec2( 0.0, -wStep.y));
    float wideMag = length(vec2(r2 - l2, t2 - b2)) * 2.4;
    float sharpness = mag / (wideMag + 0.075);
    float sharpMask = smoothstep(0.62, 0.96, sharpness);

    // Threshold adaptif terhadap ISO kamera (ISO tinggi menaikkan ambang untuk menekan noise)
    float isoNorm = clamp((uIsoValue - 100.0) / 1500.0, 0.0, 1.0);
    float isoBoost = mix(1.0, 1.75, isoNorm);
    float edgeStrength = smoothstep(uEdgeLow * isoBoost, uEdgeHigh * isoBoost, mag);

    float score = edgeStrength * sharpMask;
    vec2 dir = (mag > 0.0005) ? (vec2(gx, gy) / mag) : vec2(1.0, 0.0);
    fragColor = vec4(score, dir.x * 0.5 + 0.5, dir.y * 0.5 + 0.5, 1.0);
}
"""

    /**
     * Pass 2 (FBO ping-pong temporal):
     * - Penipisan ridge halus searah normal (garis tetap ~1-1.5 dp tipis & tidak membentuk blok warna)
     * - Menekan tepi noise terisolasi (membutuhkan dukungan tetangga)
     * - Stabilisasi temporal adaptif gerak (nol kedip saat diam, langsung responsif saat kamera digerakkan)
     */
    const val FRAGMENT_SHADER_PEAKING_TEMPORAL = """
#version 300 es
precision mediump float;
uniform sampler2D uCurrEdgeTex;
uniform sampler2D uPrevPeakingTex;
uniform vec2 uSampleStep;
uniform int uResetHistory;
in vec2 vScreenUv;
out vec4 fragColor;

void main() {
    vec4 center = texture(uCurrEdgeTex, vScreenUv);
    float currScore = center.r;

    vec2 normal = center.gb * 2.0 - 1.0;
    float nLen = length(normal);
    normal = (nLen > 0.01) ? (normal / nLen) : vec2(1.0, 0.0);

    // Soft Non-Maximum Suppression searah normal agar garis tipis 1-1.5 dp & halus tanpa bergerigi
    vec2 nOff = normal * (uSampleStep * 0.92);
    float sideA = texture(uCurrEdgeTex, clamp(vScreenUv + nOff, 0.0, 1.0)).r;
    float sideB = texture(uCurrEdgeTex, clamp(vScreenUv - nOff, 0.0, 1.0)).r;
    float ridge = smoothstep(-0.07, 0.14, currScore - max(sideA, sideB) * 0.88);

    // Abaikan tepi noise terisolasi (minimal harus terhubung dengan tetangga di sekitar)
    vec2 ns = uSampleStep * 1.15;
    float support =
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2( ns.x,  0.0), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2(-ns.x,  0.0), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2( 0.0,  ns.y), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2( 0.0, -ns.y), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2( ns.x,  ns.y), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2(-ns.x,  ns.y), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2( ns.x, -ns.y), 0.0, 1.0)).r +
        texture(uCurrEdgeTex, clamp(vScreenUv + vec2(-ns.x, -ns.y), 0.0, 1.0)).r;
    float connected = smoothstep(0.28, 1.15, support);

    float curr = clamp(currScore * ridge * connected, 0.0, 1.0);

    float outMask = curr;
    if (uResetHistory == 0) {
        float prev = texture(uPrevPeakingTex, vScreenUv).r;
        float diff = abs(curr - prev);
        // Tenang meredam kedip saat objek diam, langsung mengikuti saat panning/fokus diubah
        float blend = mix(0.30, 1.0, smoothstep(0.10, 0.42, diff));
        outMask = mix(prev, curr, blend);
    }

    fragColor = vec4(outMask, 0.0, 0.0, 1.0);
}
"""

    /**
     * Pass 3 (Layar viewfinder):
     * Menggabungkan frame preview asli (dengan Flat Field opsional) + highlight peaking halus.
     * Hanya digambar ke surface preview (tidak pernah masuk ke JPEG/RAW/Video).
     */
    const val FRAGMENT_SHADER_COMPOSITE = """
#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uCameraTex;
uniform sampler2D uGainMapTex;
uniform sampler2D uPeakingTex;
uniform int uApplyGain;
uniform mat4 uCamUvMatrix;
uniform vec3 uPeakingColor;
uniform float uPeakingOpacity;
in vec2 vScreenUv;
out vec4 fragColor;

void main() {
    vec2 camUv = (uCamUvMatrix * vec4(vScreenUv, 0.0, 1.0)).xy;
    vec3 color = texture(uCameraTex, clamp(camUv, 0.0, 1.0)).rgb;
    if (uApplyGain == 1) {
        vec2 gainUv = vec2(vScreenUv.x, 1.0 - vScreenUv.y);
        vec3 gain = texture(uGainMapTex, clamp(gainUv, 0.0, 1.0)).rgb;
        color = clamp(color * gain, 0.0, 1.0);
    }
    float peak = texture(uPeakingTex, vScreenUv).r;
    float alpha = smoothstep(0.06, 0.68, peak) * clamp(uPeakingOpacity, 0.0, 1.0) * 0.92;
    vec3 outRgb = mix(color, uPeakingColor, alpha);
    fragColor = vec4(outRgb, 1.0);
}
"""

    /**
     * Pass Bokeh optik real-time (Creamy, Dreamy, Swirly, Bubble, Hexagon, Anamorphic)
     * dengan integrasi Flat Field dan Focus Peaking opsional dalam satu pass GPU.
     */
    const val FRAGMENT_SHADER_BOKEH = """
#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;

uniform samplerExternalOES uCameraTex;
uniform sampler2D uGainMapTex;
uniform sampler2D uPeakingTex;
uniform int uApplyGain;
uniform mat4 uCamUvMatrix;
uniform vec3 uPeakingColor;
uniform float uPeakingOpacity;

uniform int uBokehStyle;       // 1=Creamy, 2=Dreamy, 3=Swirly, 4=Bubble, 5=Hexagon, 6=Anamorphic
uniform float uBokehIntensity; // 0..1
uniform float uBokehRadius;    // 0.12..0.55
uniform vec2 uBokehCenter;     // 0..1 (koordinat layar vScreenUv)
uniform float uViewAspect;     // viewW / viewH
uniform vec2 uBokehTexelStep;  // skala radius dasar dalam ruang UV layar

in vec2 vScreenUv;
out vec4 fragColor;

vec3 sampleCam(vec2 screenUv) {
    vec2 camUv = (uCamUvMatrix * vec4(clamp(screenUv, 0.0, 1.0), 0.0, 1.0)).xy;
    vec3 col = texture(uCameraTex, clamp(camUv, 0.0, 1.0)).rgb;
    if (uApplyGain == 1) {
        vec2 gainUv = vec2(screenUv.x, 1.0 - screenUv.y);
        vec3 gain = texture(uGainMapTex, clamp(gainUv, 0.0, 1.0)).rgb;
        col = clamp(col * gain, 0.0, 1.0);
    }
    return col;
}

float luma709(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec3 sharp = sampleCam(vScreenUv);

    vec2 delta = vScreenUv - uBokehCenter;
    vec2 aspectDelta = vec2(delta.x * uViewAspect, delta.y);
    float dist = length(aspectDelta);

    float mask = smoothstep(uBokehRadius, min(uBokehRadius + 0.30, 0.95), dist);
    bool isDreamy = (uBokehStyle == 2);
    float effMask = isDreamy ? (mask * 0.85 + 0.15 * uBokehIntensity) : mask;

    vec3 outColor = sharp;
    if (effMask > 0.008 && uBokehIntensity > 0.01) {
        float rad = (0.40 + uBokehIntensity * 1.15) * effMask;
        vec2 baseStep = uBokehTexelStep * rad;

        vec3 sumCol = sharp * (uBokehStyle == 4 ? 0.30 : (uBokehStyle == 2 ? 1.50 : 1.15));
        float sumW = (uBokehStyle == 4 ? 0.30 : (uBokehStyle == 2 ? 1.50 : 1.15));

        if (uBokehStyle == 4) {
            // BUBBLE: cincin tepi terang (soap-bubble bokeh)
            for (int i = 0; i < 16; i++) {
                float a = float(i) * 0.39269908; // 2*PI/16
                vec2 dir = vec2(cos(a), sin(a)) * 0.96;
                vec3 sc = sampleCam(vScreenUv + dir * baseStep);
                float lum = luma709(sc);
                float hl = 1.0 + 3.8 * smoothstep(0.58, 0.96, lum) * lum;
                float w = 1.35 * hl;
                sumCol += sc * w;
                sumW += w;
            }
            for (int i = 0; i < 8; i++) {
                float a = float(i) * 0.78539816 + 0.39;
                vec2 dir = vec2(cos(a), sin(a)) * 0.54;
                vec3 sc = sampleCam(vScreenUv + dir * baseStep);
                sumCol += sc * 0.42;
                sumW += 0.42;
            }
        } else if (uBokehStyle == 5) {
            // HEXAGON: 6-blade aperture klasik
            for (int i = 0; i < 6; i++) {
                float a0 = float(i) * 1.04719755;
                float a1 = float(i + 1) * 1.04719755;
                vec2 p0 = vec2(cos(a0), sin(a0));
                vec2 p1 = vec2(cos(a1), sin(a1));
                vec2 pm = (p0 + p1) * 0.5;
                vec2 pi = p0 * 0.55;

                vec3 c0 = sampleCam(vScreenUv + p0 * baseStep);
                vec3 cm = sampleCam(vScreenUv + pm * baseStep);
                vec3 ci = sampleCam(vScreenUv + pi * baseStep);

                float w0 = 1.0 + 3.0 * smoothstep(0.60, 0.96, luma709(c0));
                float wm = 1.0 + 2.8 * smoothstep(0.60, 0.96, luma709(cm));
                float wi = 0.9 + 1.6 * smoothstep(0.60, 0.96, luma709(ci));

                sumCol += c0 * w0 + cm * wm + ci * wi;
                sumW += w0 + wm + wi;
            }
        } else {
            // Golden-angle Vogel disk untuk Creamy, Dreamy, Swirly, dan Anamorphic
            float swirlAngle = atan(delta.y, delta.x * max(uViewAspect, 0.001)) + 1.5707963;
            float cs = cos(swirlAngle);
            float sn = sin(swirlAngle);

            for (int i = 1; i <= 20; i++) {
                float fi = float(i);
                float r = sqrt(fi / 20.0);
                float a = fi * 2.3999632;
                vec2 off = vec2(cos(a), sin(a)) * r;

                if (uBokehStyle == 3) {
                    // SWIRLY: regangkan tangensial & pipihkan radial di pinggir frame
                    vec2 stretched = vec2(off.x * (1.0 + mask * 1.25), off.y * (0.45 + (1.0 - mask) * 0.42));
                    off = vec2(stretched.x * cs - stretched.y * sn, stretched.x * sn + stretched.y * cs);
                } else if (uBokehStyle == 6) {
                    // ANAMORPHIC: elips horizontal sinematik
                    off = vec2(off.x * 1.60, off.y * 0.58);
                }

                vec3 sc = sampleCam(vScreenUv + off * baseStep);
                float lum = luma709(sc);
                float hlBoost = (uBokehStyle == 2) ? 2.8 : ((uBokehStyle == 3 || uBokehStyle == 6) ? 2.4 : 1.5);
                float baseW = (uBokehStyle == 1 || uBokehStyle == 2) ? (1.20 - r * 0.38) : 1.0;
                float w = baseW * (1.0 + hlBoost * smoothstep(0.60, 0.96, lum) * lum);
                sumCol += sc * w;
                sumW += w;
            }
        }

        vec3 blurred = sumCol / max(sumW, 0.0001);
        if (isDreamy) {
            float glowAmt = 0.28 * uBokehIntensity;
            vec3 bloom = max(sharp, blurred) * (1.0 + vec3(0.14, 0.11, 0.09) * uBokehIntensity);
            blurred = mix(blurred, clamp(bloom, 0.0, 1.0), glowAmt);
        }

        outColor = mix(sharp, blurred, isDreamy ? clamp(effMask, 0.0, 1.0) : mask);
    }

    if (uPeakingOpacity > 0.005) {
        float peak = texture(uPeakingTex, vScreenUv).r;
        float alpha = smoothstep(0.06, 0.68, peak) * clamp(uPeakingOpacity, 0.0, 1.0) * 0.92;
        outColor = mix(outColor, uPeakingColor, alpha);
    }

    fragColor = vec4(outColor, 1.0);
}
"""

    fun uploadGainMapFloat(textureId: Int, grid: GainMapGrid): Boolean {
        return glHelper.uploadGainMapTexture(textureId, grid)
    }

    fun getLastGlError(): String? = glHelper.lastError

    fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) return 0
        GLES30.glShaderSource(shader, source.trim())
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            return 0
        }
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (linked[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }
}
