package com.parzival.binocucom.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.parzival.binocucom.sound.FeedbackCue
import kotlinx.coroutines.delay

/** Starts a recording, asking for the microphone first if needed. */
@Composable
fun rememberVoiceStarter(draftViewModel: DraftViewModel): () -> Unit {
    val context = LocalContext.current
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            draftViewModel.startRecording()
        } else {
            draftViewModel.showError("Microphone access is off. Allow it in the system settings for Binocucom.")
        }
    }
    return {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) draftViewModel.startRecording() else askForMic.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/** Tap to record a voice note, tap again to stop. The recording is attached to the draft. */
@Composable
fun RecordButton(draft: DraftState, draftViewModel: DraftViewModel) {
    val startVoice = rememberVoiceStarter(draftViewModel)
    val since = draft.recordingSince
    val feedback = LocalFeedback.current
    val view = LocalView.current
    var wasRecording by remember { mutableStateOf(since != null) }

    LaunchedEffect(since) {
        val isRecording = since != null
        if (isRecording && !wasRecording) {
            feedback?.play(FeedbackCue.RecStart, view)
        } else if (!isRecording && wasRecording && !draft.isError) {
            feedback?.play(FeedbackCue.RecStop, view)
        }
        wasRecording = isRecording
    }

    if (since == null) {
        OutlinedButton(onClick = startVoice, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Mic, contentDescription = null, Modifier.padding(end = 8.dp))
            Text("Record voice note")
        }
    } else {
        // A screen timeout would take the app off screen and end the recording.
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        val seconds by produceState(0L, since) {
            while (true) {
                value = (SystemClock.elapsedRealtime() - since) / 1000
                delay(500)
            }
        }
        val dotColor = MaterialTheme.colorScheme.error
        Button(
            onClick = draftViewModel::stopRecording,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Canvas(Modifier.size(8.dp)) { drawCircle(dotColor) }
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Filled.Stop, contentDescription = null, Modifier.padding(end = 8.dp))
            Text("Stop recording  ${DateUtils.formatElapsedTime(seconds)}")
        }
    }
}
