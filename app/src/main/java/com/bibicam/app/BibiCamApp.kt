package com.bibicam.app

import android.app.Application
import com.bibicam.app.processing.FlatFieldRepository
import com.bibicam.app.storage.AppSettings
import com.bibicam.app.storage.MediaStoreRepository

class BibiCamApp : Application() {

    lateinit var settings: AppSettings
        private set

    lateinit var flatFieldRepository: FlatFieldRepository
        private set

    lateinit var mediaRepository: MediaStoreRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        flatFieldRepository = FlatFieldRepository(this)
        mediaRepository = MediaStoreRepository(this)
    }
}
