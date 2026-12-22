package com.bibicam.app.storage

import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.bibicam.app.processing.stripIccProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val dateAddedSec: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val isProcessing: Boolean = false,
    val tempKey: String? = null,
    val previewBitmap: Bitmap? = null
) {
    /**
     * ID stabil unik untuk RecyclerView / ViewPager2:
     * - Item sementara ("memproses") memakai ID negatif agar tidak bentrok dengan MediaStore _ID.
     * - Item Images & Video dibedakan bit ke-62 agar tidak saling menimpa.
     */
    fun stableKey(): Long {
        if (isProcessing && tempKey != null) {
            return -(tempKey.hashCode().toLong() and 0x7FFF_FFFFL).coerceAtLeast(1L)
        }
        val videoBit = if (isVideo) 1L shl 62 else 0L
        return videoBit or (id and 0x3FFF_FFFF_FFFF_FFFFL)
    }
}

sealed class DeleteResult {
    data object Deleted : DeleteResult()
    data class RequiresUserConsent(val intentSender: IntentSender) : DeleteResult()
    data class Failed(val message: String) : DeleteResult()
}

class MediaStoreRepository(private val context: Context) {

    private val resolver = context.contentResolver
    private val albumDir = "BibiCam"
    private val timeFormat = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)

    private val _mediaUpdates = MutableStateFlow(0L)
    val mediaUpdates: StateFlow<Long> = _mediaUpdates.asStateFlow()

    private val _pendingItems = MutableStateFlow<List<MediaItem>>(emptyList())
    val pendingItems: StateFlow<List<MediaItem>> = _pendingItems.asStateFlow()
    private val pendingLock = Any()

    fun notifyMediaUpdated() {
        _mediaUpdates.value = _mediaUpdates.value + 1L
    }

    /**
     * Memasukkan thumbnail sementara ("memproses") di paling depan galeri agar user
     * langsung melihat hasil jepretan sementara pemrosesan background berjalan.
     */
    fun enqueuePendingPhoto(
        tempKey: String,
        displayName: String,
        previewBitmap: Bitmap?,
        width: Int,
        height: Int
    ): MediaItem {
        val placeholder = MediaItem(
            id = -System.nanoTime(),
            uri = Uri.parse("bibicam-pending://$tempKey"),
            displayName = displayName,
            isVideo = false,
            dateAddedSec = System.currentTimeMillis() / 1000L,
            width = width,
            height = height,
            sizeBytes = 0L,
            isProcessing = true,
            tempKey = tempKey,
            previewBitmap = previewBitmap
        )
        synchronized(pendingLock) {
            _pendingItems.value = listOf(placeholder) + _pendingItems.value.filterNot { it.tempKey == tempKey }
        }
        notifyMediaUpdated()
        return placeholder
    }

    fun updatePendingPreview(tempKey: String, previewBitmap: Bitmap) {
        val changed = synchronized(pendingLock) {
            val current = _pendingItems.value
            if (current.none { it.tempKey == tempKey }) {
                false
            } else {
                _pendingItems.value = current.map { item ->
                    if (item.tempKey == tempKey) item.copy(previewBitmap = previewBitmap) else item
                }
                true
            }
        }
        if (changed) notifyMediaUpdated()
    }

    fun completePendingPhoto(tempKey: String) {
        val changed = synchronized(pendingLock) {
            val current = _pendingItems.value
            if (current.none { it.tempKey == tempKey }) {
                false
            } else {
                _pendingItems.value = current.filterNot { it.tempKey == tempKey }
                true
            }
        }
        if (changed) notifyMediaUpdated()
    }

    /**
     * Mengembalikan daftar gabungan: item "memproses" di paling depan diikuti media tersimpan (IS_PENDING = 0).
     */
    fun loadCombinedMedia(): List<MediaItem> {
        val saved = loadAppMedia()
        val pending = _pendingItems.value
        return if (pending.isEmpty()) saved else pending + saved
    }

    fun saveJpeg(
        jpegBytes: ByteArray,
        iso: Int?,
        exposureNs: Long?,
        flatFieldApplied: Boolean,
        alreadyIccStripped: Boolean = false,
        exifAlreadyStamped: Boolean = false,
        fileNameOverride: String? = null
    ): Uri? {
        val name = fileNameOverride ?: "BIBI_${timeFormat.format(Date())}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$albumDir")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    albumDir
                ).apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, File(dir, name).absolutePath)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            // Lewati scan/strip ICC kedua bila sudah dibersihkan di pipeline tunggal
            val cleanBytes = if (alreadyIccStripped) jpegBytes else stripIccProfile(jpegBytes)
            resolver.openOutputStream(uri)?.buffered(64 * 1024)?.use { it.write(cleanBytes) }
            // Lewati buka ulang file descriptor EXIF bila sudah ditulis pada tahap encode
            if (!exifAlreadyStamped && (iso != null || (exposureNs != null && exposureNs > 0) || flatFieldApplied)) {
                runCatching {
                    resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                        val exif = ExifInterface(pfd.fileDescriptor)
                        if (iso != null) exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, iso.toString())
                        if (exposureNs != null && exposureNs > 0) {
                            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (exposureNs / 1e9).toString())
                        }
                        if (flatFieldApplied) {
                            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "BibiCam FlatField")
                        }
                        exif.saveAttributes()
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            notifyMediaUpdated()
            uri
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    fun saveDng(dngBytes: ByteArray): Uri? {
        val name = "BIBI_${timeFormat.format(Date())}.dng"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$albumDir")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { it.write(dngBytes) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            notifyMediaUpdated()
            uri
        } catch (_: Exception) {
            null
        }
    }

    fun createPendingVideoFileDescriptor(): Pair<Uri, ParcelFileDescriptor>? {
        val name = "BIBI_VID_${timeFormat.format(Date())}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$albumDir")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    albumDir
                ).apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Video.Media.DATA, File(dir, name).absolutePath)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val pfd = resolver.openFileDescriptor(uri, "rw") ?: return null
        return uri to pfd
    }

    fun finalizePendingVideo(uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            runCatching { resolver.update(uri, values, null, null) }
        }
        notifyMediaUpdated()
    }

    /**
     * Memuat seluruh foto & video BibiCam yang sudah selesai disimpan (IS_PENDING = 0),
     * terurut terbaru lebih dulu dengan tie-breaker _ID agar urutan stabil.
     */
    fun loadAppMedia(): List<MediaItem> {
        val all = mutableListOf<MediaItem>()
        all.addAll(queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isVideo = false))
        all.addAll(queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isVideo = true))
        return all.sortedWith(
            compareByDescending<MediaItem> { it.dateAddedSec }
                .thenByDescending { it.id }
        )
    }

    private fun queryCollection(collectionUri: Uri, isVideo: Boolean): List<MediaItem> {
        val items = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.SIZE
        )
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        } else {
            "${MediaStore.MediaColumns.DATA} LIKE ?"
        }
        val args = arrayOf("%$albumDir%")

        resolver.query(
            collectionUri,
            projection,
            selection,
            args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val wIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val hIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val sIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val uri = ContentUris.withAppendedId(collectionUri, id)
                items.add(
                    MediaItem(
                        id = id,
                        uri = uri,
                        displayName = cursor.getString(nameIdx) ?: "BIBI",
                        isVideo = isVideo,
                        dateAddedSec = cursor.getLong(dateIdx),
                        width = cursor.getInt(wIdx),
                        height = cursor.getInt(hIdx),
                        sizeBytes = cursor.getLong(sIdx)
                    )
                )
            }
        }
        return items
    }

    /**
     * Menghapus media sesuai aturan Scoped Storage Android 8-14:
     * - API 30+: coba hapus langsung; jika butuh izin sistem, gunakan MediaStore.createDeleteRequest.
     * - API 29: tangkap RecoverableSecurityException dan kembalikan IntentSender.
     * - API 26-28: hapus langsung via ContentResolver.
     */
    fun deleteMedia(uri: Uri): DeleteResult {
        return try {
            val rows = resolver.delete(uri, null, null)
            if (rows > 0) {
                notifyMediaUpdated()
                DeleteResult.Deleted
            } else {
                requestSystemDeleteIfSupported(uri)
            }
        } catch (sec: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pending: PendingIntent = MediaStore.createDeleteRequest(resolver, listOf(uri))
                DeleteResult.RequiresUserConsent(pending.intentSender)
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                DeleteResult.RequiresUserConsent(sec.userAction.actionIntent.intentSender)
            } else {
                DeleteResult.Failed("Tidak memiliki izin menghapus file ini.")
            }
        } catch (e: Exception) {
            DeleteResult.Failed(e.localizedMessage ?: "Gagal menghapus file.")
        }
    }

    private fun requestSystemDeleteIfSupported(uri: Uri): DeleteResult {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pending = MediaStore.createDeleteRequest(resolver, listOf(uri))
            DeleteResult.RequiresUserConsent(pending.intentSender)
        } else {
            DeleteResult.Failed("File tidak ditemukan atau sudah terhapus.")
        }
    }

    fun loadThumbnail(item: MediaItem, sizePx: Int = 180): Bitmap? {
        return try {
            if (item.isVideo) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    resolver.loadThumbnail(item.uri, Size(sizePx, sizePx), null)
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        resolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null
                    )
                }
            } else {
                // Dekode foto langsung + terapkan orientasi EXIF agar selalu tegak (portrait/landscape)
                // dan bebas cache thumbnail MediaStore miring di beberapa OEM (Xiaomi/Redmi/dll.)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(item.uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (maxDim / (sample * 2) >= sizePx) sample *= 2

                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val rawBmp = resolver.openInputStream(item.uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                } ?: return null

                val exifOri = resolver.openInputStream(item.uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL

                val oriented = applyExifOrientation(rawBmp, exifOri)
                ThumbnailUtils.extractThumbnail(oriented, sizePx, sizePx).also {
                    if (it !== oriented) oriented.recycle()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun applyExifOrientation(src: Bitmap, exifOrientation: Int): Bitmap {
        val matrix = android.graphics.Matrix()
        when (exifOrientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true).also {
            if (it !== src) src.recycle()
        }
    }

    fun readExifSummary(item: MediaItem): String {
        if (item.isVideo) {
            val mb = String.format(Locale.US, "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
            return "Video • ${item.width}x${item.height} • $mb"
        }
        return try {
            resolver.openInputStream(item.uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val iso = exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.let { "ISO $it" } ?: "ISO Auto"
                val exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.let { sec ->
                    if (sec > 0 && sec < 0.5) "1/${(1.0 / sec).toInt()}s" else String.format(Locale.US, "%.2fs", sec)
                } ?: ""
                val ff = if (exif.getAttribute(ExifInterface.TAG_SOFTWARE)?.contains("FlatField") == true) {
                    " • FF"
                } else ""
                "${item.width}x${item.height} • $iso ${if (exp.isNotEmpty()) "• $exp" else ""}$ff"
            } ?: "${item.width}x${item.height}"
        } catch (_: Exception) {
            "${item.width}x${item.height}"
        }
    }

    fun degreesToExifOrientation(degrees: Int): Int = when (degrees % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
}
