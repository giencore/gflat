package com.bibicam.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.SeekBar
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.bibicam.app.BibiCamApp
import com.bibicam.app.R
import com.bibicam.app.camera.AspectRatioOption
import com.bibicam.app.databinding.FragmentSettingsBinding
import com.bibicam.app.storage.GalleryAppOption

class SettingsFragment : Fragment() {

    private enum class SettingsPage(val title: String, val subtitle: String) {
        ROOT("Pengaturan", "BibiCam · Camera2 Engine"),
        DISPLAY("Tampilan & Layar", "Pengaturan · Umum"),
        PHOTO("Foto & Rasio", "Pengaturan · Kamera"),
        VIDEO("Video", "Pengaturan · Kamera"),
        PRO("Mode Pro & Fokus", "Pengaturan · Kamera"),
        DENOISE("Reduksi Noise", "Pengaturan · Pemrosesan"),
        FLAT_FIELD("Kalibrasi Flat Field", "Pengaturan · Pemrosesan"),
        STORAGE("Penyimpanan & Galeri", "Pengaturan · Penyimpanan")
    }

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private var currentPage: SettingsPage = SettingsPage.ROOT
    private var backCallback: OnBackPressedCallback? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsHeader) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top + (14 * density).toInt(), v.paddingRight, v.paddingBottom)
            insets
        }
        val app = requireActivity().application as BibiCamApp
        val settings = app.settings

        val detectedSystemGalleryLabel: String? = run {
            val pm = requireContext().packageManager
            val samplePkg = GalleryAppOption.OEM_GALLERY_PACKAGES.firstOrNull { pkg ->
                runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
            }
            samplePkg?.let { pkg ->
                runCatching {
                    val info = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(info).toString()
                }.getOrNull()
            }
        }

        fun formatTimeoutLabel(seconds: Int): String = when (seconds) {
            30 -> "30 dtk"
            60 -> "1 mnt"
            120 -> "2 mnt"
            300 -> "5 mnt"
            -1 -> "Selalu aktif"
            else -> "1 mnt"
        }

        fun formatTimeoutDesc(seconds: Int): String = when (seconds) {
            30 -> "Layar tidak meredup selama 30 detik tanpa sentuhan"
            60 -> "Layar tidak meredup selama 1 menit tanpa sentuhan"
            120 -> "Layar tidak meredup selama 2 menit tanpa sentuhan"
            300 -> "Layar tidak meredup selama 5 menit tanpa sentuhan"
            -1 -> "Layar live view tetap menyala selama kamera terbuka"
            else -> "Layar tidak meredup selama 1 menit tanpa sentuhan"
        }

        fun galleryDesc(option: GalleryAppOption): String =
            if (option == GalleryAppOption.SYSTEM_DEFAULT && !detectedSystemGalleryLabel.isNullOrBlank()) {
                "Terdeteksi: $detectedSystemGalleryLabel (otomatis mengikuti galeri asli HP)"
            } else {
                option.description
            }

        fun refreshRootSummaries() {
            val timeoutLabel = formatTimeoutLabel(settings.screenTimeoutSeconds)
            binding.tvSummaryDisplay.text = if (settings.screenTimeoutSeconds < 0) {
                "Layar live view: $timeoutLabel"
            } else {
                "Layar tetap nyala $timeoutLabel"
            }

            val ratioLabel = when (settings.aspectRatio) {
                AspectRatioOption.RATIO_4_3 -> "4:3"
                AspectRatioOption.RATIO_16_9 -> "16:9"
                AspectRatioOption.RATIO_1_1 -> "1:1"
                AspectRatioOption.MAX_SENSOR -> "MAX"
            }
            binding.tvSummaryPhoto.text = if (settings.saveRawDng) "$ratioLabel · RAW + JPEG" else "$ratioLabel · JPEG sRGB"

            val resLabel = when (settings.videoResolutionHeight) {
                720 -> "720p"
                2160 -> "4K"
                else -> "1080p"
            }
            val stabLabel = if (settings.videoStabilization) "EIS" else "Std"
            val micLabel = if (settings.videoMicEnabled) "Mic On" else "Mute"
            binding.tvSummaryVideo.text = "$resLabel · ${settings.videoFps} fps · $stabLabel · $micLabel"

            val peakText = if (settings.focusPeakingEnabled) "Peaking On" else "Peaking Off"
            val histText = if (settings.histogramEnabled) "Histogram On" else "Histogram Off"
            binding.tvSummaryPro.text = "$peakText · $histText"

            val denoiseText = when (settings.denoiseMode) {
                "OFF" -> "Nonaktif"
                "LIGHT" -> "Ringan · ${settings.denoiseStrength}%"
                "STRONG" -> "Kuat · ${settings.denoiseStrength}%"
                else -> "Sedang · ${settings.denoiseStrength}%"
            }
            binding.tvSummaryDenoise.text = denoiseText

            val profileCount = app.flatFieldRepository.listProfiles().size
            val ffState = if (settings.flatFieldEnabled) "Aktif" else "Nonaktif"
            binding.tvSummaryFlatField.text = "$ffState · $profileCount profil lokal"
            binding.tvFlatFieldSummary.text = "Profil tersimpan: $profileCount profil lokal (per kamera & rasio)."

            val galleryName = when (settings.galleryApp) {
                GalleryAppOption.SYSTEM_DEFAULT -> detectedSystemGalleryLabel ?: "Galeri Bawaan HP"
                GalleryAppOption.GOOGLE_PHOTOS -> "Google Photos"
                else -> "Galeri Kamera"
            }
            binding.tvSummaryStorage.text = "$galleryName · ${settings.albumName}"
        }

        // Navigasi submenu bergaya GCam dengan transisi fade + slide ringan
        val pages: Map<SettingsPage, View> = mapOf(
            SettingsPage.ROOT to binding.pageSettingsRoot,
            SettingsPage.DISPLAY to binding.pageSettingsDisplay,
            SettingsPage.PHOTO to binding.pageSettingsPhoto,
            SettingsPage.VIDEO to binding.pageSettingsVideo,
            SettingsPage.PRO to binding.pageSettingsPro,
            SettingsPage.DENOISE to binding.pageSettingsDenoise,
            SettingsPage.FLAT_FIELD to binding.pageSettingsFlatField,
            SettingsPage.STORAGE to binding.pageSettingsStorage
        )

        fun navigateTo(target: SettingsPage, goingBack: Boolean = false) {
            if (target == currentPage) return
            val oldView = pages[currentPage]
            val newView = pages[target] ?: return
            currentPage = target
            backCallback?.isEnabled = target != SettingsPage.ROOT

            binding.tvSettingsTitle.text = target.title
            binding.tvSettingsSubtitle.text = target.subtitle
            if (target == SettingsPage.ROOT) refreshRootSummaries()

            val offset = (if (goingBack) -22f else 22f) * density
            oldView?.animate()?.cancel()
            oldView?.animate()
                ?.alpha(0f)
                ?.setDuration(110)
                ?.withEndAction {
                    oldView.visibility = View.GONE
                    oldView.alpha = 1f
                    oldView.translationX = 0f
                }
                ?.start()

            newView.animate().cancel()
            newView.alpha = 0f
            newView.translationX = offset
            newView.visibility = View.VISIBLE
            newView.scrollTo(0, 0)
            newView.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(190)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        val callback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (currentPage != SettingsPage.ROOT) {
                    navigateTo(SettingsPage.ROOT, goingBack = true)
                }
            }
        }
        backCallback = callback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, callback)

        binding.btnBackSettings.setOnClickListener {
            if (currentPage != SettingsPage.ROOT) {
                navigateTo(SettingsPage.ROOT, goingBack = true)
            } else {
                parentFragmentManager.popBackStack()
            }
        }

        // Sambungkan baris menu utama ke halaman submenu masing-masing
        binding.rowMenuDisplay.setOnClickListener { navigateTo(SettingsPage.DISPLAY) }
        binding.rowMenuPhoto.setOnClickListener { navigateTo(SettingsPage.PHOTO) }
        binding.rowMenuVideo.setOnClickListener { navigateTo(SettingsPage.VIDEO) }
        binding.rowMenuPro.setOnClickListener { navigateTo(SettingsPage.PRO) }
        binding.rowMenuDenoise.setOnClickListener { navigateTo(SettingsPage.DENOISE) }
        binding.rowMenuFlatField.setOnClickListener { navigateTo(SettingsPage.FLAT_FIELD) }
        binding.rowMenuStorage.setOnClickListener { navigateTo(SettingsPage.STORAGE) }

        // 1. UMUM (di root)
        binding.switchGrid.isChecked = settings.gridEnabled
        binding.switchGrid.setOnCheckedChangeListener { _, isChecked ->
            settings.gridEnabled = isChecked
        }

        binding.switchShutterSound.isChecked = settings.shutterSoundEnabled
        binding.switchShutterSound.setOnCheckedChangeListener { _, isChecked ->
            settings.shutterSoundEnabled = isChecked
        }

        // Submenu: TAMPILAN & LAYAR (Batas layar live view redup/mati)
        when (settings.screenTimeoutSeconds) {
            30 -> binding.rgScreenTimeout.check(R.id.rb_timeout_30)
            120 -> binding.rgScreenTimeout.check(R.id.rb_timeout_120)
            300 -> binding.rgScreenTimeout.check(R.id.rb_timeout_300)
            -1 -> binding.rgScreenTimeout.check(R.id.rb_timeout_always)
            else -> binding.rgScreenTimeout.check(R.id.rb_timeout_60)
        }
        binding.tvScreenTimeoutDesc.text = formatTimeoutDesc(settings.screenTimeoutSeconds)
        binding.rgScreenTimeout.setOnCheckedChangeListener { _, checkedId ->
            val sec = when (checkedId) {
                R.id.rb_timeout_30 -> 30
                R.id.rb_timeout_120 -> 120
                R.id.rb_timeout_300 -> 300
                R.id.rb_timeout_always -> -1
                else -> 60
            }
            settings.screenTimeoutSeconds = sec
            binding.tvScreenTimeoutDesc.text = formatTimeoutDesc(sec)
            refreshRootSummaries()
        }

        // 2. Submenu: FOTO & RASIO
        when (settings.aspectRatio) {
            AspectRatioOption.RATIO_4_3 -> binding.rgAspectRatio.check(R.id.rb_4_3)
            AspectRatioOption.RATIO_16_9 -> binding.rgAspectRatio.check(R.id.rb_16_9)
            AspectRatioOption.RATIO_1_1 -> binding.rgAspectRatio.check(R.id.rb_1_1)
            AspectRatioOption.MAX_SENSOR -> binding.rgAspectRatio.check(R.id.rb_max)
        }
        binding.rgAspectRatio.setOnCheckedChangeListener { _, checkedId ->
            settings.aspectRatio = when (checkedId) {
                R.id.rb_16_9 -> AspectRatioOption.RATIO_16_9
                R.id.rb_1_1 -> AspectRatioOption.RATIO_1_1
                R.id.rb_max -> AspectRatioOption.MAX_SENSOR
                else -> AspectRatioOption.RATIO_4_3
            }
            refreshRootSummaries()
        }

        binding.switchSaveRaw.isChecked = settings.saveRawDng
        binding.switchSaveRaw.setOnCheckedChangeListener { _, isChecked ->
            settings.saveRawDng = isChecked
            refreshRootSummaries()
        }

        // 3. Submenu: VIDEO
        when (settings.videoResolutionHeight) {
            720 -> binding.rgVideoRes.check(R.id.rb_720p)
            2160 -> binding.rgVideoRes.check(R.id.rb_4k)
            else -> binding.rgVideoRes.check(R.id.rb_1080p)
        }
        binding.rgVideoRes.setOnCheckedChangeListener { _, checkedId ->
            settings.videoResolutionHeight = when (checkedId) {
                R.id.rb_720p -> 720
                R.id.rb_4k -> 2160
                else -> 1080
            }
            refreshRootSummaries()
        }

        when (settings.videoFps) {
            24 -> binding.rgVideoFps.check(R.id.rb_24fps)
            60 -> binding.rgVideoFps.check(R.id.rb_60fps)
            else -> binding.rgVideoFps.check(R.id.rb_30fps)
        }
        binding.rgVideoFps.setOnCheckedChangeListener { _, checkedId ->
            settings.videoFps = when (checkedId) {
                R.id.rb_24fps -> 24
                R.id.rb_60fps -> 60
                else -> 30
            }
            refreshRootSummaries()
        }

        binding.switchVideoStab.isChecked = settings.videoStabilization
        binding.switchVideoStab.setOnCheckedChangeListener { _, isChecked ->
            settings.videoStabilization = isChecked
            refreshRootSummaries()
        }

        binding.switchVideoMic.isChecked = settings.videoMicEnabled
        binding.switchVideoMic.setOnCheckedChangeListener { _, isChecked ->
            settings.videoMicEnabled = isChecked
            refreshRootSummaries()
        }

        // 4. Submenu: MODE PRO & FOKUS
        binding.switchHistogram.isChecked = settings.histogramEnabled
        binding.switchHistogram.setOnCheckedChangeListener { _, isChecked ->
            settings.histogramEnabled = isChecked
            refreshRootSummaries()
        }

        binding.switchFocusPeaking.isChecked = settings.focusPeakingEnabled
        binding.switchFocusPeaking.setOnCheckedChangeListener { _, isChecked ->
            settings.focusPeakingEnabled = isChecked
            refreshRootSummaries()
        }

        when (settings.focusPeakingColorName) {
            "GREEN" -> binding.rgPeakingColor.check(R.id.rb_peak_green)
            "YELLOW" -> binding.rgPeakingColor.check(R.id.rb_peak_yellow)
            "WHITE" -> binding.rgPeakingColor.check(R.id.rb_peak_white)
            else -> binding.rgPeakingColor.check(R.id.rb_peak_red)
        }
        binding.rgPeakingColor.setOnCheckedChangeListener { _, checkedId ->
            settings.focusPeakingColorName = when (checkedId) {
                R.id.rb_peak_green -> "GREEN"
                R.id.rb_peak_yellow -> "YELLOW"
                R.id.rb_peak_white -> "WHITE"
                else -> "RED"
            }
        }

        binding.seekPeakingSensitivity.progress = settings.focusPeakingSensitivity
        binding.tvPeakingSensitivityVal.text = "${settings.focusPeakingSensitivity}%"
        binding.seekPeakingSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceAtLeast(10)
                settings.focusPeakingSensitivity = clamped
                binding.tvPeakingSensitivityVal.text = "$clamped%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        // 5. Submenu: DENOISE (REDUKSI NOISE)
        when (settings.denoiseMode) {
            "OFF" -> binding.rgDenoiseMode.check(R.id.rb_denoise_off)
            "LIGHT" -> binding.rgDenoiseMode.check(R.id.rb_denoise_light)
            "STRONG" -> binding.rgDenoiseMode.check(R.id.rb_denoise_strong)
            else -> binding.rgDenoiseMode.check(R.id.rb_denoise_medium)
        }
        binding.rgDenoiseMode.setOnCheckedChangeListener { _, checkedId ->
            settings.denoiseMode = when (checkedId) {
                R.id.rb_denoise_off -> "OFF"
                R.id.rb_denoise_light -> "LIGHT"
                R.id.rb_denoise_strong -> "STRONG"
                else -> "MEDIUM"
            }
            refreshRootSummaries()
        }
        binding.seekDenoiseStrength.progress = settings.denoiseStrength
        binding.tvDenoiseStrengthVal.text = "${settings.denoiseStrength}%"
        binding.seekDenoiseStrength.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                settings.denoiseStrength = progress
                binding.tvDenoiseStrengthVal.text = "$progress%"
                refreshRootSummaries()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        // 6. Submenu: FLAT FIELD
        binding.switchFlatFieldDefault.isChecked = settings.flatFieldEnabled
        binding.switchFlatFieldDefault.setOnCheckedChangeListener { _, isChecked ->
            settings.flatFieldEnabled = isChecked
            refreshRootSummaries()
        }

        childFragmentManager.setFragmentResultListener(
            FlatFieldDialogFragment.RESULT_KEY_PROFILE_CHANGED,
            viewLifecycleOwner
        ) { _, _ ->
            binding.switchFlatFieldDefault.isChecked = settings.flatFieldEnabled
            refreshRootSummaries()
        }

        binding.btnOpenCalibrationFromSettings.setOnClickListener {
            FlatFieldDialogFragment().show(childFragmentManager, FlatFieldDialogFragment.TAG)
        }

        // 7. Submenu: PENYIMPANAN & GALERI
        binding.tvStoragePath.text = "Pictures/${settings.albumName} & Movies/${settings.albumName} (MediaStore)"

        val currentGallery = settings.galleryApp
        when (currentGallery) {
            GalleryAppOption.SYSTEM_DEFAULT -> binding.rgGalleryApp.check(R.id.rb_gallery_system)
            GalleryAppOption.GOOGLE_PHOTOS -> binding.rgGalleryApp.check(R.id.rb_gallery_google_photos)
            else -> binding.rgGalleryApp.check(R.id.rb_gallery_internal)
        }
        binding.tvGalleryAppDesc.text = galleryDesc(currentGallery)
        binding.rgGalleryApp.setOnCheckedChangeListener { _, checkedId ->
            val selected = when (checkedId) {
                R.id.rb_gallery_system -> GalleryAppOption.SYSTEM_DEFAULT
                R.id.rb_gallery_google_photos -> GalleryAppOption.GOOGLE_PHOTOS
                else -> GalleryAppOption.INTERNAL
            }
            settings.galleryApp = selected
            binding.tvGalleryAppDesc.text = galleryDesc(selected)
            refreshRootSummaries()
        }

        refreshRootSummaries()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        backCallback = null
        _binding = null
    }
}
