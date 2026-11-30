package com.parzival.binocucom.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Remembers trackpad cursor sensitivity across sessions. Not secret. */
class TrackpadPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    private val sensitivityState = MutableStateFlow(
        prefs.getFloat(KEY_SENSITIVITY, DEFAULT_SENSITIVITY).coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
    )
    val sensitivity: StateFlow<Float> = sensitivityState.asStateFlow()

    fun setSensitivity(value: Float) {
        val clamped = value.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY)
        prefs.edit().putFloat(KEY_SENSITIVITY, clamped).apply()
        sensitivityState.value = clamped
    }

    companion object {
        const val MIN_SENSITIVITY = 0.2f
        const val MAX_SENSITIVITY = 2.0f
        const val DEFAULT_SENSITIVITY = 0.7f
        private const val KEY_SENSITIVITY = "trackpad_sensitivity"
    }
}
