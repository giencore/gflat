package com.bibicam.app

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentManager
import com.bibicam.app.databinding.ActivityMainBinding
import com.bibicam.app.storage.GalleryAppOption
import com.bibicam.app.ui.CameraFragment
import com.bibicam.app.ui.SettingsFragment
import com.bibicam.app.ui.ViewerFragment

/**
 * Single-Activity architecture:
 * - CameraFragment selalu berada di dasar back stack.
 * - ViewerFragment & SettingsFragment ditambahkan (add + addToBackStack) di atasnya.
 * - Tombol BACK sistem maupun toolbar di Viewer/Settings selalu kembali ke CameraFragment
 *   dan memicu onReturnedToForeground() sehingga preview menyala kembali tanpa layar hitam.
 * - configChanges di Manifest mencegah Activity di-recreate saat rotasi.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Penjaga layar live view: tetap terang selama durasi timeout (default 1 menit),
    // lalu meredup lembut dan melepas FLAG_KEEP_SCREEN_ON agar layar bisa mati normal.
    private val idleHandler = Handler(Looper.getMainLooper())
    private var keepAwakeActive = false
    private var keepAwakeAlwaysOn = false
    private var isScreenDimmed = false
    private val idleTimeoutRunnable = Runnable {
        applyScreenDimmedState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableImmersiveEdgeToEdge()

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, CameraFragment(), TAG_CAMERA)
                .commit()
        }

        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.backStackEntryCount == 0) {
                findCameraFragment()?.onReturnedToForeground()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                } else {
                    finish()
                }
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.actionMasked == MotionEvent.ACTION_DOWN || ev?.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            if (keepAwakeActive) {
                resetScreenIdleTimer()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    fun setLiveViewKeepAwake(active: Boolean, forceAlwaysOn: Boolean = false) {
        keepAwakeActive = active
        keepAwakeAlwaysOn = forceAlwaysOn
        idleHandler.removeCallbacks(idleTimeoutRunnable)

        if (!active) {
            restoreNormalBrightness()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }

        val timeoutSec = (application as BibiCamApp).settings.screenTimeoutSeconds
        if (forceAlwaysOn || timeoutSec < 0) {
            restoreNormalBrightness()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }

        if (timeoutSec == 0) {
            restoreNormalBrightness()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }

        restoreNormalBrightness()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        idleHandler.postDelayed(idleTimeoutRunnable, timeoutSec * 1000L)
    }

    fun resetScreenIdleTimer() {
        if (!keepAwakeActive) return
        setLiveViewKeepAwake(active = true, forceAlwaysOn = keepAwakeAlwaysOn)
    }

    private fun applyScreenDimmedState() {
        if (!keepAwakeActive || keepAwakeAlwaysOn) return
        isScreenDimmed = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = 0.08f
        window.attributes = lp
    }

    private fun restoreNormalBrightness() {
        if (!isScreenDimmed) return
        isScreenDimmed = false
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    override fun onPause() {
        idleHandler.removeCallbacks(idleTimeoutRunnable)
        restoreNormalBrightness()
        super.onPause()
    }

    override fun onDestroy() {
        idleHandler.removeCallbacks(idleTimeoutRunnable)
        restoreNormalBrightness()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Tidak recreate Activity: delegasikan update transform ke CameraFragment & ViewerFragment secara mulus
        findCameraFragment()?.onHostConfigurationChanged(newConfig)
        findViewerFragment()?.onHostConfigurationChanged(newConfig)
    }

    private fun resolveSystemGalleryIntent(uri: Uri, mimeType: String): Intent? {
        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val candidates = packageManager.queryIntentActivities(baseIntent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != packageName && it != GalleryAppOption.GOOGLE_PHOTOS.packageName }
            .distinct()

        // 1. Utamakan paket galeri bawaan resmi dari berbagai merek HP (Xiaomi, Samsung, OPPO, Vivo, dll.)
        val knownOem = GalleryAppOption.OEM_GALLERY_PACKAGES.firstOrNull { it in candidates }
        if (knownOem != null) {
            return Intent(baseIntent).setPackage(knownOem)
        }

        // 2. Fallback: aplikasi penampil foto bawaan sistem selain Google Photos
        val systemApp = candidates.firstOrNull { pkg ->
            val info = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
            info != null && (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        }
        val chosenPkg = systemApp ?: candidates.firstOrNull() ?: return null
        return Intent(baseIntent).setPackage(chosenPkg)
    }

    fun openViewer(initialUriString: String? = null) {
        val selectedGallery = (application as BibiCamApp).settings.galleryApp
        val wantsExternal = selectedGallery != GalleryAppOption.INTERNAL

        if (wantsExternal &&
            !initialUriString.isNullOrBlank() &&
            !initialUriString.startsWith("bibicam-pending://")
        ) {
            val uri = Uri.parse(initialUriString)
            val mimeType = contentResolver.getType(uri) ?: "image/*"
            val externalIntent = when (selectedGallery) {
                GalleryAppOption.SYSTEM_DEFAULT -> resolveSystemGalleryIntent(uri, mimeType)
                GalleryAppOption.GOOGLE_PHOTOS -> {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mimeType)
                        setPackage(selectedGallery.packageName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    if (intent.resolveActivity(packageManager) != null) intent else null
                }
                GalleryAppOption.INTERNAL -> null
            }
            if (externalIntent != null) {
                val launched = runCatching { startActivity(externalIntent) }.isSuccess
                if (launched) return
            }
            Toast.makeText(
                this,
                "${selectedGallery.label} tidak tersedia — membuka Galeri Bawaan Kamera.",
                Toast.LENGTH_SHORT
            ).show()
        } else if (wantsExternal && initialUriString.isNullOrBlank()) {
            Toast.makeText(
                this,
                "Belum ada media tersimpan — membuka Galeri Bawaan Kamera.",
                Toast.LENGTH_SHORT
            ).show()
        }

        if (supportFragmentManager.findFragmentByTag(TAG_VIEWER) != null) return
        findCameraFragment()?.onCoveredByOverlay()
        val viewer = ViewerFragment.newInstance(initialUriString)
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                android.R.anim.fade_in,
                android.R.anim.fade_out,
                android.R.anim.fade_in,
                android.R.anim.fade_out
            )
            .add(R.id.fragment_container, viewer, TAG_VIEWER)
            .addToBackStack(TAG_VIEWER)
            .commit()
    }

    fun openSettings() {
        if (supportFragmentManager.findFragmentByTag(TAG_SETTINGS) != null) return
        findCameraFragment()?.onCoveredByOverlay()
        val settings = SettingsFragment()
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                android.R.anim.fade_in,
                android.R.anim.fade_out,
                android.R.anim.fade_in,
                android.R.anim.fade_out
            )
            .add(R.id.fragment_container, settings, TAG_SETTINGS)
            .addToBackStack(TAG_SETTINGS)
            .commit()
    }

    fun notifyMediaChanged() {
        findCameraFragment()?.refreshLatestThumbnail()
        findViewerFragment()?.refreshMediaList()
    }

    fun returnToCamera() {
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
    }

    private fun findCameraFragment(): CameraFragment? {
        return supportFragmentManager.findFragmentByTag(TAG_CAMERA) as? CameraFragment
    }

    private fun findViewerFragment(): ViewerFragment? {
        return supportFragmentManager.findFragmentByTag(TAG_VIEWER) as? ViewerFragment
    }

    private fun enableImmersiveEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.navigationBars())
    }

    companion object {
        private const val TAG_CAMERA = "camera_root"
        private const val TAG_VIEWER = "viewer_overlay"
        private const val TAG_SETTINGS = "settings_overlay"
    }
}
