import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.bibicam.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.bibicam.gflatx"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        vectorDrawables.useSupportLibrary = true
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debugConfig")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        compose = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Jetpack Compose + Material3 (Samsung One UI Camera Live View UI)
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// Auto-restore debug.keystore on fresh GitHub clones (e.g. local Android Studio) without altering signingConfigs.
tasks.matching { it.name == "validateSigningDebug" }.configureEach {
    val keystoreFile = rootProject.file("debug.keystore")
    val keystoreB64File = rootProject.file("debug.keystore.base64")
    val userDefaultKeystore = file("${System.getProperty("user.home")}/.android/debug.keystore")
    doFirst {
        if (!keystoreFile.exists()) {
            when {
                keystoreB64File.exists() -> {
                    val cleaned = keystoreB64File.readText().replace(Regex("\\s+"), "")
                    keystoreFile.writeBytes(Base64.getDecoder().decode(cleaned))
                    logger.lifecycle("Restored debug.keystore from debug.keystore.base64")
                }
                userDefaultKeystore.exists() -> {
                    userDefaultKeystore.copyTo(keystoreFile, overwrite = false)
                    logger.lifecycle("Copied default Android debug.keystore to ${keystoreFile.absolutePath}")
                }
            }
        }
    }
}

