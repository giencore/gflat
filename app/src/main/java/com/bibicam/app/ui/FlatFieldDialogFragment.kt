package com.bibicam.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.bibicam.app.BibiCamApp
import com.bibicam.app.R
import com.bibicam.app.databinding.DialogFlatFieldBinding
import com.bibicam.app.processing.BibiCamProfileStore
import com.bibicam.app.processing.BibiCamToneProfile
import com.bibicam.app.processing.FlatFieldProcessor
import com.bibicam.app.processing.FlatFieldProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dialog Kalibrasi Flat Field:
 * - Instruksi arahkan kamera ke bidang putih/abu-abu netral (defocus).
 * - Tombol "Ambil Sampel" -> rata-rata 12 frame di background thread dengan progress bar.
 * - Multi-profil per (cameraId + aspectRatio): pilih, hapus, reset.
 * - Tombol "Preview Hasil Kalibrasi" (Before / After) dari frame live viewfinder.
 */
class FlatFieldDialogFragment : DialogFragment() {

    interface HostCallback {
        fun onRequestStartCalibration(profileName: String)
        fun onCaptureSamplePreviewBitmap(): Bitmap?
        fun onFlatFieldProfileChanged()
        fun getActiveCameraIdForCalibration(): String
    }

    private var _binding: DialogFlatFieldBinding? = null
    private val binding get() = _binding!!
    private var profiles: List<FlatFieldProfile> = emptyList()
    private var beforeBitmap: Bitmap? = null
    private var afterBitmap: Bitmap? = null
    private var showingAfter = true
    private var suppressSpinnerCallback = false

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            handleImportJsonUri(uri)
        }
    }

    override fun getTheme(): Int = R.style.ThemeOverlay_BibiCam_FullDialog

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogFlatFieldBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.ffHeader) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top + (14 * density).toInt(), v.paddingRight, v.paddingBottom)
            insets
        }
        val app = requireActivity().application as BibiCamApp
        val host = parentFragment as? HostCallback

        refreshProfileList()

        binding.btnClose.setOnClickListener { dismiss() }

        binding.btnCaptureSample.isEnabled = host != null
        binding.btnPreviewBeforeAfter.isEnabled = host != null
        if (host == null) {
            binding.tvCalibrationStatus.text = "Mode Pengaturan: Anda tetap bisa memuat/impor profil JSON di bawah."
        }

        binding.btnCaptureSample.setOnClickListener {
            val activeHost = host ?: return@setOnClickListener
            val name = binding.etProfileName.text?.toString()?.trim().orEmpty()
                .ifEmpty { "Profil ${System.currentTimeMillis() % 1000}" }
            binding.progressCalibration.visibility = View.VISIBLE
            binding.progressCalibration.progress = 0
            binding.tvCalibrationStatus.text = "Mengambil sampel 0 / 12 frame..."
            binding.btnCaptureSample.isEnabled = false
            activeHost.onRequestStartCalibration(name)
        }

        binding.btnPreviewBeforeAfter.setOnClickListener {
            val camId = host?.getActiveCameraIdForCalibration() ?: "0"
            val active = app.flatFieldRepository.getActiveProfile(camId, app.settings.aspectRatio.name)
            if (active == null) {
                Toast.makeText(requireContext(), "Belum ada kalibrasi aktif. Ambil sampel atau muat JSON dulu.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val rawFrame = host?.onCaptureSamplePreviewBitmap()
            if (rawFrame == null) {
                Toast.makeText(requireContext(), "Frame viewfinder belum tersedia.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.tvCalibrationStatus.text = "Memproses preview Before/After..."
            viewLifecycleOwner.lifecycleScope.launch {
                val corrected = withContext(Dispatchers.Default) {
                    FlatFieldProcessor.applyToBitmap(rawFrame, active, enableDenoise = true)
                }
                beforeBitmap?.recycle()
                afterBitmap?.recycle()
                beforeBitmap = rawFrame
                afterBitmap = corrected
                showingAfter = true
                binding.previewCompareContainer.visibility = View.VISIBLE
                binding.ivComparePreview.setImageBitmap(afterBitmap)
                binding.btnToggleBeforeAfter.text = "AFTER (Terkoreksi) — Tap untuk BEFORE"
                binding.tvCalibrationStatus.text = "Preview siap: bandingkan warna tengah Before vs After."
            }
        }

        binding.btnToggleBeforeAfter.setOnClickListener {
            showingAfter = !showingAfter
            binding.ivComparePreview.setImageBitmap(if (showingAfter) afterBitmap else beforeBitmap)
            binding.btnToggleBeforeAfter.text = if (showingAfter) {
                "AFTER (Terkoreksi) — Tap untuk BEFORE"
            } else {
                "BEFORE (Sensor Asli) — Tap untuk AFTER"
            }
        }

        binding.btnLoadBundledJson.setOnClickListener {
            val camId = host?.getActiveCameraIdForCalibration() ?: "0"
            viewLifecycleOwner.lifecycleScope.launch {
                val hybrid = withContext(Dispatchers.IO) {
                    BibiCamProfileStore(requireContext().filesDir)
                        .loadBundledHybridProfile(requireContext(), "profil_flatfield_hibrid.json", camId)
                }
                if (hybrid == null) {
                    Toast.makeText(requireContext(), "File assets/profil_flatfield_hibrid.json tidak ditemukan.", Toast.LENGTH_SHORT).show()
                    binding.tvJsonProfileInfo.text = "Gagal memuat profil bawaan dari assets."
                    return@launch
                }
                activateHybridProfile(hybrid, camId)
            }
        }

        binding.btnImportJson.setOnClickListener {
            importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        binding.spinnerProfiles.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallback) return
                val selected = profiles.getOrNull(position) ?: return
                app.flatFieldRepository.setActiveProfile(selected)
                binding.tvJsonProfileInfo.text = "Aktif: ${selected.name} (${selected.gridWidth}×${selected.gridHeight} · ${selected.aspectKey})"
                host?.onFlatFieldProfileChanged()
                parentFragmentManager.setFragmentResult(RESULT_KEY_PROFILE_CHANGED, Bundle.EMPTY)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        binding.btnDeleteProfile.setOnClickListener {
            val idx = binding.spinnerProfiles.selectedItemPosition
            val selected = profiles.getOrNull(idx) ?: return@setOnClickListener
            app.flatFieldRepository.deleteProfile(selected.id)
            refreshProfileList()
            host?.onFlatFieldProfileChanged()
            parentFragmentManager.setFragmentResult(RESULT_KEY_PROFILE_CHANGED, Bundle.EMPTY)
            Toast.makeText(requireContext(), "Profil '${selected.name}' dihapus", Toast.LENGTH_SHORT).show()
        }

        binding.btnResetCameraProfiles.setOnClickListener {
            val camId = host?.getActiveCameraIdForCalibration() ?: "0"
            app.flatFieldRepository.resetAllForCamera(camId)
            refreshProfileList()
            host?.onFlatFieldProfileChanged()
            parentFragmentManager.setFragmentResult(RESULT_KEY_PROFILE_CHANGED, Bundle.EMPTY)
            Toast.makeText(requireContext(), "Semua kalibrasi kamera $camId direset", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleImportJsonUri(uri: Uri) {
        val host = parentFragment as? HostCallback
        val camId = host?.getActiveCameraIdForCalibration() ?: "0"
        val fileName = uri.lastPathSegment?.substringAfterLast('/')?.removeSuffix(".json")
            ?.ifBlank { "Profil JSON" } ?: "Profil JSON"

        viewLifecycleOwner.lifecycleScope.launch {
            val jsonText = withContext(Dispatchers.IO) {
                runCatching {
                    requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (jsonText.isNullOrBlank()) {
                Toast.makeText(requireContext(), "Gagal membaca file JSON.", Toast.LENGTH_SHORT).show()
                binding.tvJsonProfileInfo.text = "File JSON kosong atau tidak dapat dibaca."
                return@launch
            }
            val hybrid = withContext(Dispatchers.Default) {
                BibiCamProfileStore(requireContext().filesDir).importHybridJson(
                    jsonText = jsonText,
                    name = fileName,
                    cameraId = camId
                )
            }
            if (hybrid == null) {
                Toast.makeText(requireContext(), "Format JSON profil Flat Field tidak valid.", Toast.LENGTH_SHORT).show()
                binding.tvJsonProfileInfo.text = "Format tidak valid: wajib berisi 'sliders' & opsional 'gain[H][W][3]'."
                return@launch
            }
            activateHybridProfile(hybrid, camId)
        }
    }

    private fun activateHybridProfile(hybrid: BibiCamToneProfile, camId: String) {
        val app = requireActivity().application as BibiCamApp
        val aspectKey = app.settings.aspectRatio.name
        val profile = FlatFieldProfile.fromHybridProfile(hybrid, camId, aspectKey)
        if (profile == null) {
            Toast.makeText(requireContext(), "JSON tidak memiliki peta gain [H][W][3].", Toast.LENGTH_SHORT).show()
            binding.tvJsonProfileInfo.text = "Sliders dimuat (${hybrid.presetName}), namun array 'gain' kosong."
            return
        }
        BibiCamProfileStore(requireContext().filesDir).save(hybrid)
        app.flatFieldRepository.saveAndActivateProfile(profile)
        app.settings.flatFieldEnabled = hybrid.flatFieldEnabled
        val sample = hybrid.gainSmall!!
        binding.tvJsonProfileInfo.text = "Aktif: ${hybrid.name} (${sample.height}×${sample.width}×3 · mode ${hybrid.sliders.mode} · ${hybrid.presetName})"
        binding.tvCalibrationStatus.text = "Profil JSON '${hybrid.name}' berhasil dimuat & diaktifkan."
        refreshProfileList()
        (parentFragment as? HostCallback)?.onFlatFieldProfileChanged()
        parentFragmentManager.setFragmentResult(RESULT_KEY_PROFILE_CHANGED, Bundle.EMPTY)
        Toast.makeText(requireContext(), "Profil '${hybrid.name}' aktif!", Toast.LENGTH_SHORT).show()
    }

    fun updateCalibrationProgress(captured: Int, total: Int) {
        if (_binding == null) return
        binding.progressCalibration.max = total
        binding.progressCalibration.progress = captured
        binding.tvCalibrationStatus.text = "Merata-ratakan sampel $captured / $total frame..."
    }

    fun onCalibrationDone(profile: FlatFieldProfile) {
        if (_binding == null) return
        binding.progressCalibration.visibility = View.GONE
        binding.btnCaptureSample.isEnabled = true
        binding.tvCalibrationStatus.text = "Kalibrasi '${profile.name}' selesai & aktif (grid ${profile.gridWidth}x${profile.gridHeight})."
        refreshProfileList()
        (parentFragment as? HostCallback)?.onFlatFieldProfileChanged()
    }

    fun onCalibrationError(reason: String) {
        if (_binding == null) return
        binding.progressCalibration.visibility = View.GONE
        binding.btnCaptureSample.isEnabled = true
        binding.tvCalibrationStatus.text = reason
    }

    private fun refreshProfileList() {
        val app = requireActivity().application as BibiCamApp
        val camId = (parentFragment as? HostCallback)?.getActiveCameraIdForCalibration() ?: "0"
        val aspectKey = app.settings.aspectRatio.name
        profiles = app.flatFieldRepository.listProfiles(camId, null)
        val active = app.flatFieldRepository.getActiveProfile(camId, aspectKey)
        val labels = if (profiles.isEmpty()) {
            listOf("Belum ada profil untuk kamera $camId")
        } else {
            profiles.map { "${it.name} (${it.aspectKey}, ${it.gridWidth}x${it.gridHeight})" }
        }
        suppressSpinnerCallback = true
        binding.spinnerProfiles.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )
        if (active != null) {
            val idx = profiles.indexOfFirst { it.id == active.id }
            if (idx >= 0) binding.spinnerProfiles.setSelection(idx, false)
        }
        suppressSpinnerCallback = false
    }

    override fun onDestroyView() {
        super.onDestroyView()
        beforeBitmap?.recycle()
        afterBitmap?.recycle()
        _binding = null
    }

    companion object {
        const val TAG = "FlatFieldDialog"
        const val RESULT_KEY_PROFILE_CHANGED = "flat_field_profile_changed"
    }
}
