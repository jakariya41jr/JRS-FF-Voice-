package com.example

import android.app.Application
import com.example.audio.SoundEngine
import com.example.auth.AuthApiClient
import com.example.data.db.AppDatabase
import com.example.data.prefs.AppPreferences
import com.example.data.repository.SoundboardRepository
import com.example.system.RootChecker

class AppContainer(app: Application) {
    val prefs = AppPreferences(app)
    val authApiClient = AuthApiClient()
    val rootChecker = RootChecker(prefs, app)
    val database = AppDatabase.getInstance(app)
    val soundEngine = SoundEngine(app, prefs, rootChecker)
    val repository = SoundboardRepository(app, database, prefs, soundEngine)
}

class JrsVoiceApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
