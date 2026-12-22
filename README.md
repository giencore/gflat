# GFlat Project — Native Android Camera2 App (Kotlin)

Aplikasi kamera Android native berbasis **Kotlin + Camera2 API + Jetpack Compose + OpenGL ES 3.0** (`minSdk 26`, `targetSdk 36`, `compileSdk 36`) yang dirancang ringan, cepat, mulus saat rotasi, serta dilengkapi **Flat Field Calibration** untuk mengatasi vignetting dan color cast tengah pada kamera direct sensor.

## Konfigurasi Build
- **Android Gradle Plugin**: `9.1.1` (built-in Kotlin)
- **Gradle**: `9.3.1`
- **JDK**: `21` (Java bytecode target `17`)
- **Application ID**: `com.aistudio.bibicam.gflatx` (`namespace = "com.bibicam.app"`)
- **Debug Build**:
  ```bash
  ./gradlew assembleDebug
  ```
  APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Struktur Modul
- `camera/CameraInventory.kt`: Deteksi semua camera ID + physical camera ID (logical multi-camera), zoom presets, dan fallback otomatis jika ID tidak valid.
- `camera/CameraController.kt`: Manajemen Camera2 lengkap dengan `Semaphore(1)`, background `HandlerThread`, preview + ImageReader + MediaRecorder (video & snapshot saat rekam).
- `camera/OrientationHelper.kt`: Hitung `JPEG_ORIENTATION` & rotasi ikon UI halus tanpa recreate Activity.
- `camera/ProControls.kt`: Kontrol manual ISO, Shutter Speed, White Balance (Kelvin -> RggbChannelVector), Fokus Manual, EV, dan RAW DNG sesuai kemampuan hardware.
- `processing/FlatFieldProfileParams.kt`: Konversi persis 20 slider (`ff, af, cs..ed, ev..tone`), default, rentang UI, dan persistensi `gain_small` per profil.
- `processing/GainMapBuilder.kt`: Algoritma Peta Gain `G` (`SW=96, sh=max(8,round(96*h/w))`) — A (sampel + rotasi + bikubik + warna saja/pangkat), B (hotspot pusat & tepi Hermite smoothstep), C (Bersihkan Warna Otomatis IRLS 8 iterasi polinomial 9 suku).
- `processing/GainMapGlHelper.kt` & `processing/PreviewGlRenderer.kt`: Tekstur float `RGBA16F`/`RGBA32F` (`glTexSubImage2D`, `GL_LINEAR`, sRGB langsung tanpa konversi linear) + fallback aman.
- `processing/Presets.kt`: 4 grup preset (Dasar, Sinematik, Film & retro, Hitam putih — 30 preset dengan resource string) & fungsi grade 7 langkah wajib.
- `processing/PresetImporters.kt`: Parser Lightroom `.xmp` (PCHIP curve + HSL 8 warna + Split Toning -> 33³ LUT) & `.cube` (1D/3D LUT), SAF `OpenDocumentTree`, persistensi `filesDir`.
- `processing/FocusPeakingProcessor.kt`: Deteksi tepi Sobel pada resolusi rendah (320x240) dengan buffer reuse (zero allocation loop) + histogram live.
- `ui/compose/OneUiCameraScreen.kt` & `ui/compose/CameraUiState.kt`: UI live view Jetpack Compose Material 3 bergaya Samsung One UI.
- `ui/CameraFragment.kt`: Host fragment yang menghubungkan mesin Camera2 dengan Compose UI, freeze-frame anti-black-screen saat ganti sesi, thumbnail update instan.
- `ui/ViewerFragment.kt` & `ui/DeleteConfirmDialogFragment.kt`: Galeri ViewPager2 pinch-zoom, tombol Back aman kembali ke kamera, dialog konfirmasi hapus tahan rotasi (MaterialAlertDialog dark theme), penanganan MediaStore API 26–36.
- `ui/SettingsFragment.kt` & `ui/FlatFieldDialogFragment.kt`: Pengaturan terkelompok dan kalibrasi Flat Field lengkap dengan preview Before/After.
