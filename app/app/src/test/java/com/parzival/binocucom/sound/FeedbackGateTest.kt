package com.parzival.binocucom.sound

import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackGateTest {
    @Test
    fun playsOnlyWhenEnabledAndNormalRinger() {
        assertTrue(shouldPlayAudio(soundsEnabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL))
        assertFalse(shouldPlayAudio(soundsEnabled = true, ringerMode = AudioManager.RINGER_MODE_VIBRATE))
        assertFalse(shouldPlayAudio(soundsEnabled = true, ringerMode = AudioManager.RINGER_MODE_SILENT))
        assertFalse(shouldPlayAudio(soundsEnabled = false, ringerMode = AudioManager.RINGER_MODE_NORMAL))
    }
}
