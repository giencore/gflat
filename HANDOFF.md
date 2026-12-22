# HANDOFF.md — GFlat Project (Android Camera2 App)

Dokumen serah-terima teknis ini merangkum status terbaru project **GFlat Project** (`giencore/gflat`, sebelumnya bernama **BibiCam**) agar sinkronisasi ke GitHub dan pengembangan lanjutan (di Android Studio atau sesi AI coding baru) dapat langsung dilanjutkan tanpa kehilangan konteks.

---

## 1. Status Project Saat Ini

- **Nama Aplikasi**: GFlat Project
- **Status Build**: Sukses (`assembleDebug` terverifikasi dengan `compile_applet`)
- **Arsitektur**: Single-Activity (`MainActivity`) dengan `Fragment` overlay (`CameraFragment` di dasar back stack, `ViewerFragment` & `SettingsFragment` di atasnya) + UI live view berbasis **Jetpack Compose Material 3** (`OneUiCameraScreen.kt`) yang terhubung ke mesin **Camera2 + OpenGL ES 3.0**.
- **Output APK Debug**: `app/build/outputs/apk/debug/app-debug.apk`
- **Asal Import**: Diimpor dari repositori GitHub `giencore/gflat` (`bibicam-android-project.zip`), arsip sementara sudah dibersihkan setelah build berhasil.

---

## 2. Stack & Konfigurasi Toolchain

| Komponen | Versi / Nilai |
| --- | --- |
| **Gradle** | `9.3.1` (`gradle/wrapper/gradle-wrapper.properties`) |
| **Android Gradle Plugin (AGP)** | `9.1.1` (built-in Kotlin; **jangan** tambahkan plugin `org.jetbrains.kotlin.android`) |
| **Kotlin Compose Plugin** | `2.2.21` (`org.jetbrains.kotlin.plugin.compose`) |
| **JDK Runtime / Bytecode Target** | JDK `21` / `JavaVersion.VERSION_17` |
| **compileSdk / targetSdk / minSdk** | `36` / `36` / `26` |
| **namespace** | `com.bibicam.app` |
| **applicationId** | `com.aistudio.bibicam.gflatx` |
| **versionCode / versionName** | `1` / `1.0.0` |
| **UI Features** | `compose = true`, `viewBinding = true` |
| **Compose BOM** | `2024.12.01` |

### Dependency Utama (`app/build.gradle.kts`)
- `androidx.core:core-ktx:1.15.0`
- `androidx.appcompat:appcompat:1.7.0`
- `com.google.android.material:1.12.0`
- `androidx.constraintlayout:constraintlayout:2.2.0`
- `androidx.fragment:fragment-ktx:1.8.5`
- `androidx.viewpager2:viewpager2:1.1.0`
- `androidx.exifinterface:exifinterface:1.3.7`
- `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7` & `lifecycle-runtime-compose:2.8.7`
- `androidx.activity:activity-compose:1.9.3`
- `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0`
- Jetpack Compose Material 3 (`ui`, `ui-graphics`, `ui-tooling-preview`, `foundation`, `animation`, `material3`, `material-icons-core`)

### Perubahan Penting dari Source Asli
1. Migrasi root `build.gradle.kts` & `app/build.gradle.kts` ke **AGP 9.1.1** (menghapus `org.jetbrains.kotlin.android` karena built-in Kotlin dan menghapus blok `kotlinOptions`).
2. Menaikkan `compileSdk` dan `targetSdk` dari `34` ke `36`.
3. Menetapkan `applicationId = "com.aistudio.bibicam.gflatx"` (tetap mempertahankan `namespace = "com.bibicam.app"` agar seluruh package dan `R` tidak berubah).
4. Menambahkan `signingConfigs.debugConfig` yang mengarah ke `${rootDir}/debug.keystore`.
5. Melengkapi launcher icon adaptif & fallback PNG:
   - `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` & `ic_launcher_round.xml`
   - `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` & `ic_launcher_round.png`
   - `AndroidManifest.xml` menggunakan `android:roundIcon="@mipmap/ic_launcher_round"`.
6. Sinkronisasi `rootProject.name = "BibiCam"` di `settings.gradle.kts` dan `metadata.json`.

---

## 3. Peta Lengkap Struktur File

```text
.
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
├── gradlew
├── metadata.json
├── README.md
├── HANDOFF.md
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/
        │   └── profil_flatfield_hibrid.json
        ├── java/com/bibicam/app/
        │   ├── BibiCamApp.kt                   # Inisialisasi AppSettings, FlatFieldRepository, MediaStoreRepository
        │   ├── MainActivity.kt                 # Single-Activity host, back stack, idle screen dim/timeout, external gallery intent
        │   ├── camera/
        │   │   ├── CameraInventory.kt          # Deteksi camera ID, physical multi-camera, zoom presets
        │   │   ├── CameraController.kt         # Mesin Camera2 (Semaphore, HandlerThread, Preview, ImageReader, MediaRecorder)
        │   │   ├── OrientationHelper.kt        # Perhitungan JPEG_ORIENTATION & rotasi
        │   │   └── ProControls.kt              # Manual ISO, Shutter Speed, WB Kelvin->RGGB, Manual Focus, EV, RAW DNG
        │   ├── processing/
        │   │   ├── FlatFieldProfile.kt         # Model FlatFieldProfile + konversi hybrid JSON + FlatFieldRepository (internal storage)
        │   │   ├── FlatFieldProfileParams.kt   # 20 parameter slider (ff, af, cs..ed, ev..tone) & persistensi gain_small
        │   │   ├── FlatFieldProcessor.kt       # Pemrosesan Flat Field untuk hasil tangkapan
        │   │   ├── GainMapBuilder.kt           # Pembangun peta gain G (SW=96, bikubik, smoothstep, IRLS auto-clean)
        │   │   ├── GainMapGlHelper.kt          # Upload tekstur float RGBA16F/RGBA32F OpenGL ES 3.0
        │   │   ├── PreviewGlRenderer.kt        # Shader live preview Flat Field + fallback aman
        │   │   ├── FocusPeakingGlView.kt       # GLSurface/TextureView live preview + Focus Peaking GPU
        │   │   ├── FocusPeakingProcessor.kt    # Deteksi tepi Sobel & histogram live
        │   │   ├── JpegIccSanitizer.kt         # Sanitasi ICC profile JPEG saat simpan
        │   │   ├── Presets.kt                  # 4 grup preset (30 preset bawaan) + fungsi grade 7 langkah
        │   │   └── PresetImporters.kt          # Parser Lightroom .xmp (PCHIP + HSL + Split Toning -> 33³ LUT) & .cube LUT
        │   ├── storage/
        │   │   ├── AppSettings.kt              # SharedPreferences (bibicam_settings): grid, timer, aspect, FF, peaking, denoise, video, timeout, galleryApp
        │   │   └── MediaStoreRepository.kt     # Scoped Storage API 26-36, pending items placeholder, save JPEG/DNG/MP4, delete consent flow
        │   └── ui/
        │       ├── CameraFragment.kt           # Bridge tipis CameraController <-> Compose CameraScreen + permission + freeze-frame
        │       ├── compose/
        │       │   ├── CameraUiState.kt        # State tunggal (CameraUiState), CameraUiCallbacks, ProTab, WbPreset, VideoQualityOption
        │       │   ├── OneUiCameraScreen.kt    # UI live view Jetpack Compose bergaya Samsung One UI
        │       │   └── OneUiIcons.kt           # Ikon vektor Compose
        │       ├── SettingsFragment.kt         # Pengaturan lengkap aplikasi
        │       ├── FlatFieldDialogFragment.kt  # Lab kalibrasi Flat Field + preview Before/After
        │       ├── ViewerFragment.kt           # Galeri internal ViewPager2
        │       ├── ViewerAdapter.kt            # Adapter item media (foto/video/pending)
        │       ├── DeleteConfirmDialogFragment.kt
        │       ├── AspectRatioFrameLayout.kt
        │       ├── FocusOverlayView.kt
        │       ├── HistogramView.kt
        │       ├── RotaryZoomDialView.kt
        │       └── ZoomableImageView.kt
        └── res/
            ├── layout/                         # activity_main, fragment_*, dialog_flat_field, item_viewer_media
            ├── values/                         # colors.xml (obsidian #080A0D + amber #F59E0B), strings.xml, themes.xml
            ├── drawable/ & color/              # Shape, selector, dan ikon vektor
            └── mipmap-*/                       # Adaptive XML + fallback PNG square & round
```

---

## 4. Alur & Fitur Kunci yang Sudah Ada

- **Live Preview Anti-Black-Screen**: `configChanges` di `AndroidManifest.xml` mencegah recreate Activity saat rotasi; `CameraFragment` memakai `freezeFrameView` saat ganti mode/rasio/kamera atau saat tertutup overlay (`ViewerFragment` / `SettingsFragment`).
- **Mode Kamera**: `PHOTO`, `VIDEO`, `PRO` (dengan sub-mode Pro Photo & Pro Video, tab `WB`, `FOCUS`, `SHUTTER`, `ISO`, `EV`, `LENS`).
- **Flat Field Calibration**: Profil bawaan di `assets/profil_flatfield_hibrid.json`, multi-profil per `(cameraId + aspectRatio)` disimpan di `filesDir/flat_field_profiles/`, dieksekusi real-time lewat shader OpenGL ES 3.0 dan diterapkan pada JPEG.
- **Focus Peaking GPU**: Kontrol warna (`RED`, `GREEN`, `YELLOW`, `WHITE`), level (`LOW`, `MEDIUM`, `HIGH`), serta opsi `manualOnly` saat menggeser slider fokus.
- **Preset Warna & Impor**: 30 preset dalam 4 grup (Dasar, Sinematik, Film & retro, Hitam putih) + impor `.xmp` dan `.cube`.
- **MediaStore & Gallery Routing**: Mendukung item *pending* (`bibicam-pending://`) agar thumbnail muncul instan saat proses background berjalan. Pilihan pembuka galeri di pengaturan: `INTERNAL`, `SYSTEM_DEFAULT` (deteksi OEM gallery package), atau `GOOGLE_PHOTOS`.
- **Penjaga Layar (Screen Idle Timeout)**: Default 60 detik; meredupkan layar lalu melepas `FLAG_KEEP_SCREEN_ON` saat idle (kecuali sedang merekam video).
- **Bahasa UI**: Bahasa Indonesia (`app/src/main/res/values/strings.xml` + beberapa string inline di Fragment/MainActivity).

---

## 5. Panduan Sync ke GitHub & Build Lokal

### Hal Penting Sebelum Push ke GitHub
- **Jangan commit** folder/file build & cache lokal. Pastikan `.gitignore` mencakup:
  ```gitignore
  .gradle/
  .kotlin/
  .build-outputs/
  build/
  app/build/
  local.properties
  *.iml
  .idea/
  .DS_Store
  ```
- **Signing Keystore**: `debug.keystore` dan `debug.keystore.base64` dipakai untuk debug signing di environment AI Studio. Untuk rilis produksi/Play Store, buat release keystore sendiri dan simpan di luar repositori (jangan commit password atau keystore produksi).
- **Jangan hapus** `app/src/main/assets/profil_flatfield_hibrid.json`, `app/proguard-rules.pro`, dan `metadata.json` (jika masih ingin di-reimport ke AI Studio).

### Perintah Build Lokal
```bash
# Debug build
./gradlew assembleDebug

# Release build (sudah mengaktifkan minify & shrinkResources)
./gradlew assembleRelease
```

---

## 6. Backlog / Catatan untuk Update Berikutnya

1. **Verifikasi Hardware Fisik**: Camera2 multi-lens, RAW DNG capture, MediaRecorder 4K/60fps, stabilization, dan OpenGL ES 3.0 shader Flat Field perlu diuji di perangkat fisik Android (emulator tidak dapat memvalidasi seluruh pipeline sensor).
2. **Release Signing**: `buildTypes.release` belum memiliki `signingConfig` khusus rilis — tambahkan saat siap distribusi.
3. **Kepatuhan Play Store (Jika Rilis ke Play Store)**:
   - Evaluasi penggunaan izin `READ_MEDIA_IMAGES` dan `READ_MEDIA_VIDEO` di `AndroidManifest.xml` & `CameraFragment.kt` sesuai kebijakan akses media terbaru jika hanya perlu menampilkan media buatan aplikasi sendiri.
4. **Migrasi UI Bertahap (Opsional)**: `SettingsFragment`, `ViewerFragment`, dan `FlatFieldDialogFragment` masih berbasis XML View, sementara live view kamera sudah Compose (`OneUiCameraScreen.kt`). Bisa tetap dipertahankan atau dimigrasikan ke Compose secara bertahap bila diperlukan.
5. **Ekstraksi String**: Sebagian pesan `Toast`/label masih tertulis langsung di kode (`MainActivity.kt`, `CameraFragment.kt`, `AppSettings.kt`) — rapikan ke `res/values/strings.xml` bila nanti menambah multi-bahasa.
6. **Unit Test**: Saat ini belum ada unit test untuk algoritma `GainMapBuilder`, `PresetImporters`, dan `FlatFieldProfileParams`; sangat disarankan menambahkan JVM unit test sebelum refactoring besar pada pemrosesan gambar.

---

## 7. Prompt Singkat untuk Lanjut di Sesi Baru

> "Lanjutkan pengembangan project Android **BibiCam** berdasarkan `HANDOFF.md`. Toolchain saat ini AGP `9.1.1` (built-in Kotlin, jangan tambahkan `org.jetbrains.kotlin.android`), Gradle `9.3.1`, JDK `21`, `compileSdk`/`targetSdk` `36`, `namespace = com.bibicam.app`, `applicationId = com.aistudio.bibicam.gflatx`. Pertahankan semua fitur Camera2, OpenGL ES 3.0 Flat Field, Focus Peaking, Pro Mode, Preset `.xmp`/`.cube`, dan UI Compose live view. Tugas berikutnya: [tulis fitur/perbaikan yang diinginkan]."
