package com.bibicam.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bibicam.app.databinding.ItemViewerMediaBinding
import com.bibicam.app.storage.MediaItem
import com.bibicam.app.storage.MediaStoreRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ViewerAdapter(
    private val context: Context,
    private val repo: MediaStoreRepository,
    private val scope: CoroutineScope
) : RecyclerView.Adapter<ViewerAdapter.MediaViewHolder>() {

    private val items = mutableListOf<MediaItem>()

    init {
        setHasStableIds(true)
    }

    // Cache memori hingga 24 MB agar swipe bolak-balik antar foto instan & tanpa flicker
    private val maxCacheKb = minOf(24 * 1024, (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt()).coerceAtLeast(4096)
    private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int = bitmap.byteCount / 1024
    }

    fun submitList(newItems: List<MediaItem>) {
        val oldItems = items.toList()
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size
            override fun getNewListSize(): Int = newItems.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldItems[oldItemPosition].uri == newItems[newItemPosition].uri
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldItems[oldItemPosition] == newItems[newItemPosition]
            }
        }, true)
        items.clear()
        items.addAll(newItems)
        diffResult.dispatchUpdatesTo(this)
    }

    fun getItemAt(position: Int): MediaItem? = items.getOrNull(position)

    fun getItemPositionByUri(uriString: String?): Int {
        if (uriString == null) return -1
        return items.indexOfFirst { it.uri.toString() == uriString }
    }

    fun removeAt(position: Int) {
        if (position in items.indices) {
            val removed = items.removeAt(position)
            bitmapCache.remove(removed.uri.toString())
            notifyItemRemoved(position)
        }
    }

    override fun getItemId(position: Int): Long = items[position].stableKey()

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaViewHolder {
        val binding = ItemViewerMediaBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        // Pastikan setiap halaman selalu selebar & setinggi penuh viewport ViewPager2
        binding.root.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        return MediaViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MediaViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun onViewRecycled(holder: MediaViewHolder) {
        super.onViewRecycled(holder)
        holder.cancelDecode()
    }

    inner class MediaViewHolder(
        private val binding: ItemViewerMediaBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var decodeJob: Job? = null
        private var boundUri: String? = null

        fun cancelDecode() {
            decodeJob?.cancel()
            decodeJob = null
            boundUri = null
        }

        fun bind(item: MediaItem) {
            cancelDecode()
            val key = item.uri.toString()
            boundUri = key
            binding.imageView.resetZoom(animate = false)
            binding.btnPlayVideo.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            binding.layoutProcessingOverlay.visibility = if (item.isProcessing) View.VISIBLE else View.GONE

            if (item.isProcessing) {
                binding.btnPlayVideo.visibility = View.GONE
                val preview = item.previewBitmap
                if (preview != null && !preview.isRecycled) {
                    binding.imageView.alpha = 0.85f
                    binding.imageView.setImageBitmap(preview)
                } else {
                    binding.imageView.setImageDrawable(null)
                    binding.imageView.alpha = 0f
                }
                return
            }

            binding.btnPlayVideo.setOnClickListener {
                val playIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(item.uri, "video/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { context.startActivity(playIntent) }
            }

            val cached = bitmapCache.get(key)
            if (cached != null && !cached.isRecycled) {
                binding.imageView.alpha = 1f
                binding.imageView.setImageBitmap(cached)
                binding.imageView.resetZoom(animate = false)
                return
            }

            binding.imageView.setImageDrawable(null)
            binding.imageView.alpha = 0f
            decodeJob = scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    if (item.isVideo) {
                        repo.loadThumbnail(item, 960)
                    } else {
                        decodeOrientedBitmap(item)
                    }
                }
                if (bmp != null && boundUri == key) {
                    bitmapCache.put(key, bmp)
                    binding.imageView.setImageBitmap(bmp)
                    binding.imageView.resetZoom(animate = false)
                    binding.imageView.animate().alpha(1f).setDuration(140L).start()
                }
            }
        }

        private fun decodeOrientedBitmap(item: MediaItem): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(item.uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (maxDim / sample > 2048) sample *= 2

                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = context.contentResolver.openInputStream(item.uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                } ?: return null

                val orientation = context.contentResolver.openInputStream(item.uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL

                val matrix = Matrix()
                val needsTransform = when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> {
                        matrix.postRotate(90f); true
                    }
                    ExifInterface.ORIENTATION_ROTATE_180 -> {
                        matrix.postRotate(180f); true
                    }
                    ExifInterface.ORIENTATION_ROTATE_270 -> {
                        matrix.postRotate(270f); true
                    }
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                        matrix.postScale(-1f, 1f); true
                    }
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                        matrix.postScale(1f, -1f); true
                    }
                    ExifInterface.ORIENTATION_TRANSPOSE -> {
                        matrix.postRotate(90f); matrix.postScale(-1f, 1f); true
                    }
                    ExifInterface.ORIENTATION_TRANSVERSE -> {
                        matrix.postRotate(270f); matrix.postScale(-1f, 1f); true
                    }
                    else -> false
                }
                if (!needsTransform) return raw
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                    if (it !== raw) raw.recycle()
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
