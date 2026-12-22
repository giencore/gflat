package com.bibicam.app.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.os.Build
import java.io.ByteArrayOutputStream

private val ICC_PROFILE_SIGNATURE = byteArrayOf(
    'I'.code.toByte(),
    'C'.code.toByte(),
    'C'.code.toByte(),
    '_'.code.toByte(),
    'P'.code.toByte(),
    'R'.code.toByte(),
    'O'.code.toByte(),
    'F'.code.toByte(),
    'I'.code.toByte(),
    'L'.code.toByte(),
    'E'.code.toByte(),
    0x00
)

/**
 * Mengatur BitmapFactory.Options agar hasil decode diarahkan ke ruang warna sRGB (API 26+).
 */
fun applySrgbDecodeOptions(opts: BitmapFactory.Options) {
    opts.inPreferredConfig = Bitmap.Config.ARGB_8888
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        opts.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    }
}

/**
 * Memastikan Bitmap berada di ruang warna sRGB sebelum diproses atau dikompresi ke JPEG.
 * Jika sumbernya Display P3 / Wide Gamut / lainnya, piksel dikonversi secara akurat ke sRGB.
 * Jika sudah sRGB (atau perangkat di bawah API 26), mengembalikan instance asli tanpa salinan.
 */
fun ensureSrgbBitmap(src: Bitmap): Bitmap {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return src
    val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
    val srcSpace = src.colorSpace
    if (srcSpace == null || srcSpace == srgb || srcSpace.isSrgb) {
        return src
    }
    val converted = Bitmap.createBitmap(
        src.width,
        src.height,
        Bitmap.Config.ARGB_8888,
        false,
        srgb
    )
    val canvas = Canvas(converted)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(src, 0f, 0f, paint)
    return converted
}

/**
 * Menghapus seluruh segmen APP2 (0xFF 0xE2) yang diawali signature ASCII "ICC_PROFILE\0"
 * secara lossless dengan mem-parse marker JPEG tanpa decode/encode ulang.
 *
 * Aman terhadap:
 * - JPEG tanpa profil ICC (mengembalikan array asli tanpa alokasi ulang).
 * - Profil ICC multi-chunk (semua chunk APP2 ICC_PROFILE\0 dibuang).
 * - Data korup, terpotong, atau bukan JPEG (mengembalikan array asli apa adanya).
 *
 * Segmen lain seperti APP0 (JFIF), APP1 (EXIF orientasi/tanggal/ISO/GPS & XMP),
 * DQT, DHT, SOF, dan seluruh data scan (SOS..EOI) dipertahankan utuh.
 */
fun stripIccProfile(jpeg: ByteArray): ByteArray {
    if (jpeg.size < 4) return jpeg
    // Validasi SOI (0xFF 0xD8)
    if ((jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8) {
        return jpeg
    }

    val out = ByteArrayOutputStream(jpeg.size)
    out.write(jpeg, 0, 2) // SOI

    var pos = 2
    var removedAny = false

    while (pos < jpeg.size) {
        // Setiap segmen header JPEG harus diawali 0xFF
        if ((jpeg[pos].toInt() and 0xFF) != 0xFF) {
            return jpeg
        }
        val markerStart = pos
        // Lewati byte padding 0xFF berurutan sesuai ISO/IEC 10918-1
        while (pos < jpeg.size && (jpeg[pos].toInt() and 0xFF) == 0xFF) {
            pos++
        }
        if (pos >= jpeg.size) {
            return jpeg
        }

        val marker = jpeg[pos].toInt() and 0xFF
        pos++

        // Stuffed byte 0x00 tidak valid di luar entropy-coded scan
        if (marker == 0x00) {
            return jpeg
        }

        // Start of Scan (SOS): salin sisa data gambar terkompresi apa adanya lalu selesai
        if (marker == 0xDA) {
            out.write(jpeg, markerStart, jpeg.size - markerStart)
            return if (removedAny) out.toByteArray() else jpeg
        }

        // Marker tanpa field panjang (SOI, EOI, TEM, RST0..RST7)
        if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7) {
            out.write(jpeg, markerStart, pos - markerStart)
            if (marker == 0xD9) {
                if (pos < jpeg.size) {
                    out.write(jpeg, pos, jpeg.size - pos)
                }
                return if (removedAny) out.toByteArray() else jpeg
            }
            continue
        }

        // Segmen dengan field panjang big-endian 16-bit (termasuk APP0..APP15, DQT, DHT, SOF, dll.)
        if (pos + 2 > jpeg.size) {
            return jpeg
        }
        val segLen = ((jpeg[pos].toInt() and 0xFF) shl 8) or (jpeg[pos + 1].toInt() and 0xFF)
        if (segLen < 2 || pos + segLen > jpeg.size) {
            return jpeg
        }

        val payloadStart = pos + 2
        val payloadLen = segLen - 2
        val isIccApp2 = marker == 0xE2 &&
            payloadLen >= ICC_PROFILE_SIGNATURE.size &&
            hasSignature(jpeg, payloadStart, ICC_PROFILE_SIGNATURE)

        if (isIccApp2) {
            removedAny = true
        } else {
            out.write(jpeg, markerStart, (pos + segLen) - markerStart)
        }
        pos += segLen
    }

    return if (removedAny) out.toByteArray() else jpeg
}

private fun hasSignature(data: ByteArray, offset: Int, signature: ByteArray): Boolean {
    if (offset + signature.size > data.size) return false
    for (i in signature.indices) {
        if (data[offset + i] != signature[i]) return false
    }
    return true
}
