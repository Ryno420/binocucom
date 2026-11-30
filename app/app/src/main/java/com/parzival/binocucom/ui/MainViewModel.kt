package com.parzival.binocucom.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.BuildConfig
import com.parzival.binocucom.data.Connection
import com.parzival.binocucom.data.ProjectRepository
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.ApproveResult
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.net.DropDetailResult
import com.parzival.binocucom.data.prefs.ConnectionStore
import com.parzival.binocucom.data.prefs.LastProjectStore
import com.parzival.binocucom.outbox.OutboxRepository
import com.parzival.binocucom.outbox.OutboxScheduler
import com.parzival.binocucom.pairing.BrowserSignin
import com.parzival.binocucom.pairing.Pairing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ServerStatus {
    data object NotPaired : ServerStatus
    data object Checking : ServerStatus
    data class Online(val version: String?) : ServerStatus
    data class Problem(val message: String) : ServerStatus
}

/** Settings > Sign in a browser. */
sealed interface BrowserSigninStatus {
    data object Working : BrowserSigninStatus
    data class Approved(val browser: String) : BrowserSigninStatus
    data class Failed(val message: String) : BrowserSigninStatus
}

/** A voice note's words, as far as the two-pane Activity screen has got with them. */
sealed interface TranscriptText {
    data object Loading : TranscriptText
    data class Ready(val text: String) : TranscriptText
    /** Why there's nothing to read yet. Worth asking again later. */
    data class Missing(val reason: String) : TranscriptText
}

data class UiState(
    val browserSignin: BrowserSigninStatus? = null,
    val serverUrl: String? = null,
    val status: ServerStatus = ServerStatus.Checking,
    val projects: List<ProjectEntity> = emptyList(),
    val selectedProjectId: String? = null,
    /** Feedback for the last pairing attempt, shown in Settings. */
    val pairingError: String? = null,
    /** Drop id -> transcription status, for voice notes the PC knows about. */
    val transcripts: Map<String, String> = emptyMap(),
    /** Drop id -> the words, for drops opened on the two-pane Activity screen. */
    val transcriptTexts: Map<String, TranscriptText> = emptyMap(),
)

class MainViewModel(
    private val api: BinocucomApi,
    private val store: ConnectionStore,
    private val repository: ProjectRepository,
    private val outbox: OutboxRepository,
    private val scheduler: OutboxScheduler,
    private val lastProject: LastProjectStore,
) : ViewModel() {

    private data class Local(
        val serverUrl: String? = null,
        val status: ServerStatus = ServerStatus.Checking,
        val selectedProjectId: String? = null,
        val pairingError: String? = null,
        val transcripts: Map<String, String> = emptyMap(),
        val transcriptTexts: Map<String, TranscriptText> = emptyMap(),
        val browserSignin: BrowserSigninStatus? = null,
    )

    private val local = MutableStateFlow(Local(selectedProjectId = lastProject.projectId))
    private var connection: Connection? = null
    private var connectionLoaded = false
    private var refreshJob: Job? = null

    private val refreshingState = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = refreshingState.asStateFlow()

    val state: StateFlow<UiState> = combine(local, repository.projects) { l, projects ->
        UiState(
            serverUrl = l.serverUrl,
            status = l.status,
            projects = projects,
            selectedProjectId = projects.firstOrNull { it.id == l.selectedProjectId }?.id
                ?: projects.firstOrNull()?.id,
            pairingError = l.pairingError,
            transcripts = l.transcripts,
            transcriptTexts = l.transcriptTexts,
            browserSignin = l.browserSignin,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    val drops: StateFlow<List<OutboxEntity>> =
        outbox.drops.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            store.connection.collect { next ->
                // Unpaired or moved to another PC: its project list must not linger. The first
                // emission keeps the cache, so the list shows while offline at startup.
                val serverChanged = connectionLoaded && connection?.url != next?.url
                connection = next
                connectionLoaded = true
                local.update { it.copy(serverUrl = next?.url) }
                if (serverChanged) {
                    refreshJob?.cancelAndJoin()
                    repository.clear()
                    local.update { it.copy(transcriptTexts = emptyMap()) }
                }
                refresh()
            }
        }
    }

    /** Checks the server, then syncs the project list. A newer call replaces an older one. */
    fun refresh() {
        if (!connectionLoaded) return // the first emission from the store triggers a refresh
        refreshJob?.cancel()
        // Coming to the front or pulling to refresh also gives waiting drops another try.
        scheduler.kick()
        val current = connection
        if (current == null) {
            refreshingState.value = false
            setStatus(ServerStatus.NotPaired)
            return
        }
        refreshingState.value = true
        setStatus(ServerStatus.Checking)
        refreshJob = viewModelScope.launch {
            val status = when (val health = api.health(current)) {
                is ApiResult.Failure -> ServerStatus.Problem(health.message)
                is ApiResult.Ok -> when (val sync = repository.refresh(current)) {
                    is ApiResult.Failure -> ServerStatus.Problem(sync.message)
                    is ApiResult.Ok -> ServerStatus.Online(health.value.version)
                }
            }
            setStatus(status)
            refreshingState.value = false
            if (status is ServerStatus.Online) {
                val recent = api.recentDrops(current)
                if (recent is ApiResult.Ok) {
                    val known = recent.value.drops.mapNotNull { d -> d.transcriptionStatus?.let { d.clientDropId to it } }
                    local.update { it.copy(transcripts = known.toMap()) }
                }
            }
        }
    }

    fun selectProject(id: String) {
        lastProject.projectId = id
        local.update { it.copy(selectedProjectId = id) }
    }

    /** Picks up a project chosen in the share sheet. */
    fun reloadSelectedProject() = local.update { it.copy(selectedProjectId = lastProject.projectId) }

    /** Fetches a voice note's words from the PC. Once they've arrived they're kept until the app closes. */
    fun loadTranscript(dropId: String) {
        val current = connection ?: return
        val known = local.value.transcriptTexts[dropId]
        if (known == TranscriptText.Loading || known is TranscriptText.Ready) return
        setTranscript(dropId, TranscriptText.Loading)
        viewModelScope.launch {
            val answer = when (val result = api.dropDetail(current, dropId)) {
                is DropDetailResult.Failed -> TranscriptText.Missing(result.message)
                is DropDetailResult.Found -> result.detail.transcript()?.let { TranscriptText.Ready(it) }
                    ?: TranscriptText.Missing(noWordsReason(result.detail.transcriptionStatus))
            }
            // Paired with another PC meanwhile: that answer belongs to the old one.
            if (connection == current) setTranscript(dropId, answer)
        }
    }

    private fun setTranscript(dropId: String, value: TranscriptText) =
        local.update { it.copy(transcriptTexts = it.transcriptTexts + (dropId to value)) }

    private fun noWordsReason(status: String?): String = if (status == "done") {
        "The PC finished the transcript but can't find its file. Drive may still be syncing."
    } else {
        transcriptStatusText(status ?: "pending")
    }

    fun retryDrop(id: String) {
        viewModelScope.launch { outbox.retry(id) }
    }

    fun deleteDrop(id: String) {
        viewModelScope.launch { outbox.delete(id) }
    }

    fun pairFromQr(raw: String) = pair(Pairing.fromQr(raw, allowLocalHttp = BuildConfig.DEBUG))

    /** @return true if the input was accepted, so the screen can clear the token field. */
    fun pairManually(url: String, token: String): Boolean {
        val result = Pairing.fromInput(url, token, allowLocalHttp = BuildConfig.DEBUG)
        pair(result)
        return result is Pairing.Result.Ok
    }

    fun reportPairingError(message: String) = local.update { it.copy(pairingError = message) }

    private fun pair(result: Pairing.Result) {
        when (result) {
            is Pairing.Result.Invalid -> reportPairingError(result.reason)
            is Pairing.Result.Ok -> {
                local.update { it.copy(pairingError = null) }
                if (connection == result.connection) {
                    refresh()
                    return
                }
                viewModelScope.launch {
                    try {
                        store.save(result.connection)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        reportPairingError("Couldn't save the token on this phone. Try again.")
                    }
                }
            }
        }
    }

    /** Pairing QR payload for this phone's connection, or null if not paired. Contains the token. */
    fun pairingQrPayload(): String? = connection?.let(Pairing::toQr)

    /** Approves the browser showing this code (typed, or scanned from its QR). Unlock first: see Settings. */
    fun approveBrowser(raw: String) {
        val code = BrowserSignin.parseCode(raw)
        val current = connection
        when {
            code == null -> setBrowserSignin(BrowserSigninStatus.Failed("That isn't a sign-in code. It looks like ABCD-EFGH."))
            current == null -> setBrowserSignin(BrowserSigninStatus.Failed("Pair with the PC first."))
            else -> {
                setBrowserSignin(BrowserSigninStatus.Working)
                viewModelScope.launch {
                    setBrowserSignin(
                        when (val result = api.approveBrowser(current, code)) {
                            is ApproveResult.Approved -> BrowserSigninStatus.Approved(result.browser)
                            is ApproveResult.Failed -> BrowserSigninStatus.Failed(result.message)
                        },
                    )
                }
            }
        }
    }

    fun reportBrowserSigninError(message: String) = setBrowserSignin(BrowserSigninStatus.Failed(message))

    private fun setBrowserSignin(status: BrowserSigninStatus?) = local.update { it.copy(browserSignin = status) }

    fun unpair() {
        local.update { it.copy(pairingError = null) }
        viewModelScope.launch { store.clear() }
    }

    private fun setStatus(status: ServerStatus) = local.update { it.copy(status = status) }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as BinocucomApp
                MainViewModel(
                    app.api,
                    app.connectionStore,
                    app.projectRepository,
                    app.outboxRepository,
                    app.outboxScheduler,
                    app.lastProjectStore,
                )
            }
        }
    }
}
