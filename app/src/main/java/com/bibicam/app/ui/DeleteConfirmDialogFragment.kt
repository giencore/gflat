package com.bibicam.app.ui

import android.app.Dialog
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.bibicam.app.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Dialog konfirmasi hapus berbasis DialogFragment (MaterialAlertDialog dark theme):
 * - Tahan rotasi (tidak menghilang atau crash saat layar diputar) dan tidak men-trigger restart kamera.
 * - Teks menyesuaikan otomatis apakah item adalah Foto atau Video.
 */
class DeleteConfirmDialogFragment : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val isVideo = requireArguments().getBoolean(ARG_IS_VIDEO, false)
        val uriString = requireArguments().getString(ARG_URI).orEmpty()

        val title = if (isVideo) {
            getString(R.string.delete_video_title)
        } else {
            getString(R.string.delete_photo_title)
        }
        val message = if (isVideo) {
            getString(R.string.delete_video_message)
        } else {
            getString(R.string.delete_photo_message)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_BibiCam_AlertDialog)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(R.string.action_cancel) { d, _ -> d.dismiss() }
            .setPositiveButton(R.string.action_delete) { _, _ ->
                parentFragmentManager.setFragmentResult(
                    REQUEST_KEY,
                    bundleOf(RESULT_CONFIRMED_URI to uriString)
                )
            }
            .create()

        dialog.setOnShowListener {
            val positive = dialog.getButton(Dialog.BUTTON_POSITIVE)
            positive?.setTextColor(ContextCompat.getColor(requireContext(), R.color.bibi_danger))
            val negative = dialog.getButton(Dialog.BUTTON_NEGATIVE)
            negative?.setTextColor(ContextCompat.getColor(requireContext(), R.color.bibi_text_secondary))
        }
        return dialog
    }

    companion object {
        const val TAG = "DeleteConfirmDialog"
        const val REQUEST_KEY = "bibicam_delete_confirm_req"
        const val RESULT_CONFIRMED_URI = "confirmed_uri"
        private const val ARG_URI = "arg_uri"
        private const val ARG_IS_VIDEO = "arg_is_video"

        fun newInstance(uriString: String, isVideo: Boolean): DeleteConfirmDialogFragment {
            return DeleteConfirmDialogFragment().apply {
                arguments = bundleOf(
                    ARG_URI to uriString,
                    ARG_IS_VIDEO to isVideo
                )
            }
        }
    }
}
