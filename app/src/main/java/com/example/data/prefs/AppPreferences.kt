package com.example.data.prefs

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("jrs_ff_voice_prefs", Context.MODE_PRIVATE)

    private val _volume = MutableStateFlow(prefs.getFloat(KEY_VOLUME, 0.9f).coerceIn(0f, 1f))
    val volume: StateFlow<Float> = _volume.asStateFlow()

    var hasSeededStarter: Boolean
        get() = prefs.getBoolean(KEY_SEEDED_STARTER, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SEEDED_STARTER, value).apply()
        }

    fun setVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_VOLUME, clamped).apply()
        _volume.value = clamped
    }

    companion object {
        private const val KEY_VOLUME = "soundboard_volume"
        private const val KEY_SEEDED_STARTER = "seeded_starter_clips_v2"
    }
}
