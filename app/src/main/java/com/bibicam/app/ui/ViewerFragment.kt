package com.bibicam.app.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bibicam.app.BibiCamApp
import com.bibicam.app.MainActivity
import com.bibicam.app.databinding.FragmentViewerBinding
import com.bibicam.app.storage.DeleteResult
import com.bibicam.app.storage.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ViewerFragment : Fragment() {

    private var _binding: FragmentViewerBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: ViewerAdapter
    private var pendingSystemDeletePosition: Int = -1

    // Pelacakan item aktif berdasarkan URI agar tidak berganti saat foto baru masuk di indeks 0
    private var currentItemUri: String? = null
    private var lastExifUri: String? = null
    private var hasAppliedInitialSelection = false
    private var isApplyingListUpdate = false
    private var pendingReloadAfterIdle = false
    private var currentScrollState = ViewPager2.SCROLL_STATE_IDLE

    private var reloadJob: Job? = null
    private var debounceObserverJob: Job? = null
    private var mediaContentObserver: ContentObserver? = null

    private val pagerLayoutChangeListener =
        View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val sizeChanged = (right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)
            if (sizeChanged) {
                snapViewPagerToExactPage()
            }
        }

    private val deleteConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingSystemDeletePosition >= 0) {
            handleDeletionSuccess(pendingSystemDeletePosition)
        }
        pendingSystemDeletePosition = -1
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentViewerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (savedInstanceState != null) {
            currentItemUri = savedInstanceState.getString(STATE_CURRENT_URI)
            hasAppliedInitialSelection = savedInstanceState.getBoolean(STATE_INITIAL_APPLIED, false)
        }

        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.viewerTopBar) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top + (12 * density).toInt(), v.paddingRight, v.paddingBottom)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.viewerBottomBar) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bottom + (18 * density).toInt())
            insets
        }

        val app = requireActivity().application as BibiCamApp
        adapter = ViewerAdapter(requireContext(), app.mediaRepository, viewLifecycleOwner.lifecycleScope)

        configureViewPager()

        // Tombol Back di UI selalu kembali ke tampilan utama kamera (tidak keluar aplikasi)
        binding.btnBack.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        binding.btnShare.setOnClickListener {
            val item = adapter.getItemAt(binding.viewPager.currentItem) ?: return@setOnClickListener
            if (item.isProcessing) {
                Toast.makeText(requireContext(), "Foto masih diproses, tunggu sebentar...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (item.isVideo) "video/*" else "image/*"
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Bagikan"))
        }

        binding.btnDelete.setOnClickListener {
            val item = adapter.getItemAt(binding.viewPager.currentItem) ?: return@setOnClickListener
            if (item.isProcessing) {
                Toast.makeText(requireContext(), "Foto masih diproses, tunggu sebentar...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (childFragmentManager.findFragmentByTag(DeleteConfirmDialogFragment.TAG) == null) {
                DeleteConfirmDialogFragment.newInstance(item.uri.toString(), item.isVideo)
                    .show(childFragmentManager, DeleteConfirmDialogFragment.TAG)
            }
        }

        // Listener hasil konfirmasi dari DeleteConfirmDialogFragment (tahan rotasi)
        childFragmentManager.setFragmentResultListener(
            DeleteConfirmDialogFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val confirmedUri = bundle.getString(DeleteConfirmDialogFragment.RESULT_CONFIRMED_URI)
            if (confirmedUri != null) {
                performConfirmedDelete(confirmedUri)
            }
        }

        observeMediaChanges(app)
        refreshMediaList()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CURRENT_URI, currentItemUri)
        outState.putBoolean(STATE_INITIAL_APPLIED, hasAppliedInitialSelection)
    }

    fun onHostConfigurationChanged(@Suppress("UNUSED_PARAMETER") newConfig: Configuration) {
        if (_binding != null) {
            snapViewPagerToExactPage()
        }
    }

    private fun configureViewPager() {
        val pager = binding.viewPager
        pager.adapter = adapter
        pager.offscreenPageLimit = 1
        // Hapus PageTransformer negatif agar halaman berikutnya tidak pernah mengintip di sisi kanan/kiri
        pager.setPageTransformer(null)
        pager.setPadding(0, 0, 0, 0)
        pager.clipChildren = true
        pager.clipToPadding = true
        (pager.getChildAt(0) as? RecyclerView)?.apply {
            clipChildren = true
            clipToPadding = true
            setPadding(0, 0, 0, 0)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        pager.addOnLayoutChangeListener(pagerLayoutChangeListener)

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (isApplyingListUpdate) return
                val item = adapter.getItemAt(position) ?: return
                currentItemUri = item.uri.toString()
                updateInfoBar(position)
            }

            override fun onPageScrollStateChanged(state: Int) {
                currentScrollState = state
                if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    if (pendingReloadAfterIdle) {
                        pendingReloadAfterIdle = false
                        refreshMediaList()
                    } else {
                        snapViewPagerToExactPage()
                    }
                }
            }
        })
    }

    private fun snapViewPagerToExactPage() {
        val pager = _binding?.viewPager ?: return
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        pager.post {
            if (_binding == null) return@post
            if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return@post
            val pos = pager.currentItem
            if (pos in 0 until adapter.itemCount) {
                val lm = rv.layoutManager as? LinearLayoutManager
                lm?.scrollToPositionWithOffset(pos, 0)
                pager.requestTransform()
            }
        }
    }

    private fun observeMediaChanges(app: BibiCamApp) {
        // 1. Pantau StateFlow dari MediaStoreRepository (instan saat foto/video selesai disimpan)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.mediaRepository.mediaUpdates
                    .drop(1)
                    .collect {
                        scheduleReactiveReload()
                    }
            }
        }

        // 2. Pantau MediaStore secara langsung via ContentObserver (menangkap perubahan IS_PENDING = 0)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                scheduleReactiveReload()
            }
        }
        mediaContentObserver = observer
        val resolver = requireContext().contentResolver
        resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
    }

    private fun scheduleReactiveReload() {
        if (_binding == null || !isAdded) return
        debounceObserverJob?.cancel()
        debounceObserverJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(180L)
            refreshMediaList()
        }
    }

    fun refreshMediaList() {
        if (_binding == null || !isAdded) return
        if (currentScrollState != ViewPager2.SCROLL_STATE_IDLE) {
            pendingReloadAfterIdle = true
            return
        }
        val app = requireActivity().application as BibiCamApp
        reloadJob?.cancel()
        reloadJob = viewLifecycleOwner.lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { app.mediaRepository.loadCombinedMedia() }
            if (_binding == null || !isAdded) return@launch
            if (currentScrollState != ViewPager2.SCROLL_STATE_IDLE) {
                pendingReloadAfterIdle = true
                return@launch
            }
            applyLoadedMedia(items)
        }
    }

    private fun applyLoadedMedia(items: List<MediaItem>) {
        if (items.isEmpty()) {
            Toast.makeText(requireContext(), "Belum ada foto atau video.", Toast.LENGTH_SHORT).show()
            parentFragmentManager.popBackStack()
            return
        }

        val currentDisplayedItem = adapter.getItemAt(binding.viewPager.currentItem)
        val targetUri = if (!hasAppliedInitialSelection) {
            arguments?.getString(ARG_INITIAL_URI) ?: currentItemUri
        } else {
            currentItemUri ?: currentDisplayedItem?.uri?.toString()
        }

        val preservedPosBefore = targetUri?.let { uri ->
            items.indexOfFirst { it.uri.toString() == uri }
        }?.takeIf { it >= 0 }

        // Jika item sementara ("memproses") baru saja selesai, ganti langsung ke file akhir yang bernama sama
        val replacedFinalPos = if (preservedPosBefore == null && currentDisplayedItem?.isProcessing == true) {
            items.indexOfFirst { !it.isProcessing && it.displayName == currentDisplayedItem.displayName }
                .takeIf { it >= 0 }
        } else null

        val targetPos = when {
            preservedPosBefore != null -> preservedPosBefore
            replacedFinalPos != null -> replacedFinalPos
            !hasAppliedInitialSelection -> 0
            else -> binding.viewPager.currentItem.coerceIn(0, items.lastIndex)
        }

        hasAppliedInitialSelection = true
        isApplyingListUpdate = true
        try {
            adapter.submitList(items)
            if (binding.viewPager.currentItem != targetPos) {
                binding.viewPager.setCurrentItem(targetPos, false)
            }
            currentItemUri = items[targetPos].uri.toString()
        } finally {
            isApplyingListUpdate = false
        }
        if (replacedFinalPos != null) {
            lastExifUri = null
        }
        updateInfoBar(targetPos)
        snapViewPagerToExactPage()
    }

    private fun updateInfoBar(position: Int) {
        val item: MediaItem = adapter.getItemAt(position) ?: return
        val app = requireActivity().application as BibiCamApp
        binding.tvCounter.text = "${position + 1} / ${adapter.itemCount}"
        binding.tvFileName.text = item.displayName
        if (item.isProcessing) {
            lastExifUri = null
            binding.tvExifInfo.text = "Memproses foto..."
            return
        }
        val uriStr = item.uri.toString()
        if (uriStr == lastExifUri) return
        lastExifUri = uriStr
        viewLifecycleOwner.lifecycleScope.launch {
            val summary = withContext(Dispatchers.IO) { app.mediaRepository.readExifSummary(item) }
            if (_binding != null && lastExifUri == uriStr) {
                binding.tvExifInfo.text = summary
            }
        }
    }

    private fun performConfirmedDelete(uriString: String) {
        val pos = binding.viewPager.currentItem
        val item = adapter.getItemAt(pos) ?: return
        if (item.uri.toString() != uriString) return

        val app = requireActivity().application as BibiCamApp
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { app.mediaRepository.deleteMedia(item.uri) }
            when (result) {
                is DeleteResult.Deleted -> handleDeletionSuccess(pos)
                is DeleteResult.RequiresUserConsent -> {
                    pendingSystemDeletePosition = pos
                    deleteConsentLauncher.launch(
                        IntentSenderRequest.Builder(result.intentSender).build()
                    )
                }
                is DeleteResult.Failed -> {
                    Toast.makeText(requireContext(), result.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun handleDeletionSuccess(removedPosition: Int) {
        isApplyingListUpdate = true
        try {
            adapter.removeAt(removedPosition)
        } finally {
            isApplyingListUpdate = false
        }
        (activity as? MainActivity)?.notifyMediaChanged()

        if (adapter.itemCount == 0) {
            currentItemUri = null
            lastExifUri = null
            Toast.makeText(requireContext(), "Dihapus. Galeri kosong.", Toast.LENGTH_SHORT).show()
            parentFragmentManager.popBackStack()
        } else {
            val nextPos = removedPosition.coerceAtMost(adapter.itemCount - 1)
            val nextItem = adapter.getItemAt(nextPos)
            currentItemUri = nextItem?.uri?.toString()
            lastExifUri = null
            binding.viewPager.setCurrentItem(nextPos, false)
            snapViewPagerToExactPage()
            updateInfoBar(nextPos)
            Toast.makeText(requireContext(), "Dihapus", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        mediaContentObserver?.let { observer ->
            runCatching { requireContext().contentResolver.unregisterContentObserver(observer) }
        }
        mediaContentObserver = null
        debounceObserverJob?.cancel()
        debounceObserverJob = null
        reloadJob?.cancel()
        reloadJob = null
        _binding?.viewPager?.removeOnLayoutChangeListener(pagerLayoutChangeListener)
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_INITIAL_URI = "initial_uri"
        private const val STATE_CURRENT_URI = "state_current_uri"
        private const val STATE_INITIAL_APPLIED = "state_initial_applied"

        fun newInstance(initialUri: String?): ViewerFragment {
            return ViewerFragment().apply {
                arguments = bundleOf(ARG_INITIAL_URI to initialUri)
            }
        }
    }
}
