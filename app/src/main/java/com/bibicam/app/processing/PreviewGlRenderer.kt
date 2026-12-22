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
