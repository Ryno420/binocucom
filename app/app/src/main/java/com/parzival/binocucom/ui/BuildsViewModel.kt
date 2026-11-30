package com.parzival.binocucom.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.builds.InstallEvent
import com.parzival.binocucom.builds.InstallEvents
import com.parzival.binocucom.builds.Installer
import com.parzival.binocucom.data.Connection
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.net.BuildDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class BuildsState(
    val builds: List<BuildDto> = emptyList(),
    val loading: Boolean = false,
    /** The build being downloaded, and how far along (0..1). */
    val active: BuildDto? = null,
    val progress: Float = 0f,
    /** Result of the last install attempt. */
    val message: String? = null,
    /** Why the list couldn't be loaded. */
    val listError: String? = null,
    /** Android hasn't been told to let Binocucom install apps yet. */
    val needsPermission: Boolean = false,
)

class BuildsViewModel(
    private val api: BinocucomApi,
    private val connections: Flow<Connection?>,
    private val installer: Installer,
    val installEvents: InstallEvents,
    private val downloadDir: File,
) : ViewModel() {

    private val mutableState = MutableStateFlow(BuildsState())
    val state: StateFlow<BuildsState> = mutableState.asStateFlow()
    private var listJob: Job? = null

    fun refresh() {
        listJob?.cancel()
        listJob = viewModelScope.launch {
            val connection = connections.first()
            if (connection == null) {
                mutableState.update {
                    it.copy(builds = emptyList(), loading = false, listError = "Pair with the PC in Settings.")
                }
                return@launch
            }
            mutableState.update { it.copy(loading = true, listError = null) }
            when (val result = api.builds(connection)) {
                is ApiResult.Ok -> mutableState.update { it.copy(builds = result.value.builds, loading = false) }
                is ApiResult.Failure -> mutableState.update { it.copy(loading = false, listError = result.message) }
            }
        }
    }

    fun install(build: BuildDto) {
        if (mutableState.value.active != null) return // one at a time
        if (!installer.canInstall()) {
            mutableState.update { it.copy(needsPermission = true) }
            return
        }
        mutableState.update { it.copy(active = build, progress = 0f, message = null) }
        viewModelScope.launch {
            val problem = try {
                downloadAndInstall(build)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Couldn't install that build. Check free space and try again."
            }
            mutableState.update { it.copy(active = null, message = problem) }
        }
    }

    /** @return what went wrong, or null once Android has the APK. */
    private suspend fun downloadAndInstall(build: BuildDto): String? {
        val connection = connections.first() ?: return "Pair with the PC in Settings."
        downloadDir.deleteRecursively()
        downloadDir.mkdirs()
        // A fixed local name: nothing from the server is used as a path on the phone.
        val target = File(downloadDir, "download.apk")
        try {
            var shown = 0
            val result = api.download(connection, build, target) { received ->
                val percent = (received * 100 / build.size.coerceAtLeast(1)).toInt()
                if (percent != shown) {
                    shown = percent
                    mutableState.update { it.copy(progress = percent / 100f) }
                }
            }
            if (result is ApiResult.Failure) return result.message
            installer.install(target)
            return null
        } finally {
            // Android keeps its own copy once the session is written.
            target.delete()
        }
    }

    fun permissionPromptDone() = mutableState.update { it.copy(needsPermission = false) }

    fun eventHandled(event: InstallEvent) {
        when (event) {
            is InstallEvent.Failed -> mutableState.update { it.copy(message = event.message) }
            InstallEvent.Succeeded -> mutableState.update { it.copy(message = "Installed.") }
            is InstallEvent.NeedsConfirmation -> Unit
        }
        installEvents.handled(event)
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as BinocucomApp
                BuildsViewModel(
                    app.api,
                    app.connectionStore.connection,
                    app.apkInstaller,
                    app.installEvents,
                    File(app.cacheDir, "apk"),
                )
            }
        }
    }
}
