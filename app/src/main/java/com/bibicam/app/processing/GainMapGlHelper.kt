package com.bibicam.app.processing

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Helper OpenGL ES 3.0 untuk Peta Gain G (float RGBA16F / RGBA32F, BUKAN 8-bit)
 * dan LUT 3D (.cube / .xmp).
 *
 * Ketentuan wajib:
 * - Filter GL_LINEAR, wrap GL_CLAMP_TO_EDGE.
 * - Fallback: coba RGBA16F -> fallback RGBA32F -> error ramah (tidak crash).
 * - Semua kalkulasi di ruang sRGB biasa (tanpa framebuffer sRGB / tanpa konversi linear).
 * - Baris 0 = ATAS foto (konsisten dengan tekstur foto).
 * - Gunakan glTexSubImage2D saat ukuran grid tetap untuk menghindari realokasi GPU.
 */
class GainMapGlHelper {

    private var gainTexWidth = 0
    private var gainTexHeight = 0
    private var floatBuffer: FloatBuffer? = null
    private var activeInternalFormat: Int = GLES30.GL_RGBA16F

    var lastError: String? = null
        private set

    fun uploadGainMapTexture(textureId: Int, grid: GainMapGrid): Boolean {
        if (grid.isIdentity) return true

        val neededFloats = grid.width * grid.height * 4
        if (floatBuffer == null || floatBuffer!!.capacity() < neededFloats) {
            floatBuffer = ByteBuffer.allocateDirect(neededFloats * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        }
        val fb = floatBuffer!!
        fb.clear()
        for (i in 0 until grid.width * grid.height) {
            val b = i * 3
            fb.put(grid.data[b])
            fb.put(grid.data[b + 1])
            fb.put(grid.data[b + 2])
            fb.put(1.0f)
        }
        fb.position(0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // Reuse tekstur dengan glTexSubImage2D bila ukuran sama
        if (gainTexWidth == grid.width && gainTexHeight == grid.height) {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                grid.width, grid.height,
                GLES30.GL_RGBA, GLES30.GL_FLOAT, fb
            )
            return GLES30.glGetError() == GLES30.GL_NO_ERROR
        }

        // Coba RGBA16F terlebih dahulu, fallback ke RGBA32F
        val candidates = intArrayOf(GLES30.GL_RGBA16F, GLES30.GL_RGBA32F)
        for (fmt in candidates) {
            GLES30.glGetError() // bersihkan error sebelumnya
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, fmt,
                grid.width, grid.height, 0,
                GLES30.GL_RGBA, GLES30.GL_FLOAT, fb
            )
            if (GLES30.glGetError() == GLES30.GL_NO_ERROR) {
                activeInternalFormat = fmt
                gainTexWidth = grid.width
                gainTexHeight = grid.height
                lastError = null
                return true
            }
        }

        lastError = "GPU tidak mendukung tekstur float RGBA16F/RGBA32F dengan filter linear untuk Peta Gain."
        return false
    }

    /**
     * Unggah LUT 3D (.cube / .xmp) ke GL_TEXTURE_3D dengan filter GL_LINEAR.
     */
    fun uploadLut3DTexture(textureId: Int, lut: Lut3D): Boolean {
        val count = lut.size * lut.size * lut.size
        val buf = ByteBuffer.allocateDirect(count * 4 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        for (i in 0 until count) {
            val b = i * 3
            buf.put(lut.data[b]).put(lut.data[b + 1]).put(lut.data[b + 2]).put(1.0f)
        }
        buf.position(0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, textureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA16F,
            lut.size, lut.size, lut.size, 0,
            GLES30.GL_RGBA, GLES30.GL_FLOAT, buf
        )
        return GLES30.glGetError() == GLES30.GL_NO_ERROR
    }

    companion object {
        // Fragment shader sRGB langsung (TANPA framebuffer sRGB dan TANPA pow 2.2)
        const val FRAGMENT_SHADER_SRGB = """
            #version 300 es
            precision highp float;
            in vec2 vTexCoord; // (0,0) = ATAS kiri, konsisten dengan baris 0 G
            uniform sampler2D uPhotoTex;
            uniform sampler2D uGainMapTex;
            uniform sampler3D uLut3D;
            uniform int uApplyGain;
            uniform int uApplyLut;
            uniform float uToneIntensity;
            uniform vec3 uGradeExposureTempTint; // x=2^ev*(1+.25*temp), y=2^ev*(1-.2*tint), z=2^ev*(1-.25*temp)
            uniform vec3 uShadowRgb;
            uniform vec3 uHighRgb;
            uniform vec3 uMonoRgb;
            uniform float uFade;
            uniform float uCon;
            uniform float uSat;
            uniform int uBw;
            out vec4 fragColor;

            void main() {
                vec3 x = texture(uPhotoTex, vTexCoord).rgb;

                // 1. Peta Gain G (dilewati bila seluruh koreksi mati)
                if (uApplyGain == 1) {
                    vec3 g = texture(uGainMapTex, vTexCoord).rgb;
                    x = clamp(x * g, 0.0, 1.0);
                }

                // 2. Grade urutan wajib (sRGB biasa)
                x = clamp(x * uGradeExposureTempTint, 0.0, 1.0);
                float l = dot(x, vec3(0.2126, 0.7152, 0.0722));
                x += pow(1.0 - l, 2.0) * uShadowRgb + (l * l) * uHighRgb;
                x = x * (1.0 - uFade) + uFade;
                x = (x - 0.5) * uCon + 0.5;
                float lc = dot(clamp(x, 0.0, 1.0), vec3(0.2126, 0.7152, 0.0722));
                x = lc + (x - lc) * (uBw == 1 ? 0.0 : uSat);
                x *= uMonoRgb;
                x = clamp(x, 0.0, 1.0);

                // 3. Optional 3D LUT (.cube / .xmp) dicampur dengan Intensitas (tone)
                if (uApplyLut == 1) {
                    vec3 lutCol = texture(uLut3D, x).rgb;
                    x = mix(x, lutCol, uToneIntensity);
                }

                fragColor = vec4(clamp(x, 0.0, 1.0), 1.0);
            }
        """
    }
}
