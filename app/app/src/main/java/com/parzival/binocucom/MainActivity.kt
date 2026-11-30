package com.parzival.binocucom

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.parzival.binocucom.security.AppLockPolicy
import com.parzival.binocucom.security.DeviceAuth
import com.parzival.binocucom.ui.AppScreen
import com.parzival.binocucom.ui.BinocucomTheme
import com.parzival.binocucom.ui.BuildsViewModel
import com.parzival.binocucom.ui.DraftViewModel
import com.parzival.binocucom.ui.LockScreen
import com.parzival.binocucom.ui.MainViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels { MainViewModel.Factory }
    private val draftViewModel: DraftViewModel by viewModels { DraftViewModel.Factory }
    private val buildsViewModel: BuildsViewModel by viewModels { BuildsViewModel.Factory }

    private val app get() = application as BinocucomApp
    private var locked by mutableStateOf(true)
    private var lockError by mutableStateOf<String?>(null)
    private var autoPrompted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        locked = needsLock()
        setContent {
            BinocucomTheme {
                if (locked) {
                    LockScreen(error = lockError, onUnlock = ::promptUnlock)
                } else {
                    AppScreen(viewModel, draftViewModel, buildsViewModel)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!locked && needsLock()) {
            locked = true
            autoPrompted = false
        }
        if (!locked) app.lockSession.backgroundedAt = null
    }

    override fun onResume() {
        super.onResume()
        if (locked && !autoPrompted) {
            autoPrompted = true
            promptUnlock()
        }
    }

    override fun onStop() {
        // No background microphone: leaving the app ends the recording (it stays on the draft).
        if (!isChangingConfigurations) {
            draftViewModel.stopRecording()
            if (!locked) app.lockSession.backgroundedAt = SystemClock.elapsedRealtime()
        }
        super.onStop()
    }

    private fun needsLock(): Boolean {
        val enabled = app.lockPrefs.lockEnabled.value && DeviceAuth.isAvailable(this)
        val session = app.lockSession
        return AppLockPolicy.shouldLock(
            enabled = enabled,
            everUnlocked = session.everUnlocked,
            backgroundedAt = session.backgroundedAt,
            now = SystemClock.elapsedRealtime(),
        )
    }

    private fun promptUnlock() {
        lockError = null
        DeviceAuth.authenticate(
            activity = this,
            title = "Unlock Binocucom",
            subtitle = "Fingerprint, face, or your screen lock",
            onSuccess = {
                app.lockSession.everUnlocked = true
                app.lockSession.backgroundedAt = null
                locked = false
            },
            onFailure = { lockError = it },
        )
    }
}
