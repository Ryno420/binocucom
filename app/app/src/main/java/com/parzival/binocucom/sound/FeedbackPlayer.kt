package com.parzival.binocucom.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RawRes
import com.parzival.binocucom.R
import com.parzival.binocucom.data.prefs.FeedbackPrefs
import java.util.concurrent.ConcurrentHashMap

enum class FeedbackCue(@RawRes val rawRes: Int) {
    Tap(R.raw.snd_tap),
    Scroll(R.raw.snd_scroll),
    RecStart(R.raw.snd_rec_start),
    RecStop(R.raw.snd_rec_stop),
    Saved(R.raw.snd_saved),
    Installed(R.raw.snd_installed),
    Error(R.raw.snd_error),
    ;

    fun hapticConstant(): Int = when (this) {
        Tap -> HapticFeedbackConstants.CLOCK_TICK
        Scroll ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
        RecStart, RecStop, Saved, Installed ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.VIRTUAL_KEY
            }
        Error ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
    }
}

/** Pure gate so ringer-silent and switch behavior stay unit-testable without Android audio. */
internal fun shouldPlayAudio(soundsEnabled: Boolean, ringerMode: Int): Boolean =
    soundsEnabled && ringerMode == AudioManager.RINGER_MODE_NORMAL

/** Plays the six short gadget clicks and matching haptics, respecting ringer mode and Settings. */
class FeedbackPlayer(context: Context, private val prefs: FeedbackPrefs) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val soundPool: SoundPool
    private val soundIds = HashMap<FeedbackCue, Int>(FeedbackCue.entries.size)
    private val loaded = ConcurrentHashMap.newKeySet<Int>()

    init {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        soundPool = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(attrs)
            .build()
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) loaded.add(sampleId)
        }
        FeedbackCue.entries.forEach { cue ->
            soundIds[cue] = soundPool.load(context, cue.rawRes, 1)
        }
    }

    fun play(cue: FeedbackCue, view: View? = null) {
        val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (shouldPlayAudio(prefs.soundsEnabled.value, ringerMode)) {
            val id = soundIds[cue]
            if (id != null && loaded.contains(id)) {
                soundPool.play(id, 1f, 1f, 1, 0, 1f)
            }
        }
        if (prefs.hapticsEnabled.value) {
            view?.performHapticFeedback(cue.hapticConstant())
        }
    }
}
