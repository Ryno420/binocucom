package com.parzival.binocucom.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Remembers whether gadget sounds and haptics are on. Not secret. */
class FeedbackPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    private val soundsState = MutableStateFlow(prefs.getBoolean(KEY_SOUNDS, true))
    val soundsEnabled: StateFlow<Boolean> = soundsState.asStateFlow()

    private val hapticsState = MutableStateFlow(prefs.getBoolean(KEY_HAPTICS, true))
    val hapticsEnabled: StateFlow<Boolean> = hapticsState.asStateFlow()

    fun setSoundsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SOUNDS, enabled).apply()
        soundsState.value = enabled
    }

    fun setHapticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply()
        hapticsState.value = enabled
    }

    private companion object {
        const val KEY_SOUNDS = "sounds_enabled"
        const val KEY_HAPTICS = "haptics_enabled"
    }
}
