package com.parzival.binocucom.ui

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.outbox.DropFiles
import com.parzival.binocucom.outbox.DropRules
import com.parzival.binocucom.outbox.EnqueueResult
import com.parzival.binocucom.outbox.FileImporter
import com.parzival.binocucom.outbox.ImportResult
import com.parzival.binocucom.outbox.OutboxRepository
import com.parzival.binocucom.outbox.StagedFile
import com.parzival.binocucom.voice.AudioRecorder
import com.parzival.binocucom.voice.VoiceRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class DraftState(
    val text: String = "",
    /** Text another app shared in; kept apart from what the user types. */
    val sharedText: String = "",
    val tags: Set<String> = emptySet(),
    val files: List<StagedFile> = emptyList(),
    val importing: Int = 0,
    val saving: Boolean = false,
    val message: String? = null,
    val isError: Boolean = false,
    /** When the current recording began (SystemClock.elapsedRealtime), or null if not recording. */
    val recordingSince: Long? = null,
) {
    val canDrop: Boolean
        get() = importing == 0 && !saving && recordingSince == null &&
            (text.isNotBlank() || sharedText.isNotBlank() || files.isNotEmpty())
}

/** The drop being composed, on the Drop tab or in the share sheet. */
class DraftViewModel(
    private val importer: FileImporter,
    private val outbox: OutboxRepository,
    private val files: DropFiles,
    private val saved: SavedStateHandle,
    private val recorder: AudioRecorder,
) : ViewModel() {

    private val mutableState = MutableStateFlow(
        DraftState(
            text = saved.get<String>(TEXT).orEmpty(),
            tags = saved.get<ArrayList<String>>(TAGS)?.toSet().orEmpty(),
        ),
    )
    val state: StateFlow<DraftState> = mutableState.asStateFlow()

    private val importLock = Mutex()
    private var shareAccepted = false

    fun setText(text: String) {
        saved[TEXT] = text
        mutableState.update { it.copy(text = text, message = null) }
    }

    fun toggleTag(tag: String) {
        mutableState.update { it.copy(tags = if (tag in it.tags) it.tags - tag else it.tags + tag) }
        saved[TAGS] = ArrayList(mutableState.value.tags)
    }

    /** Takes in what another app shared. Only the first call counts, so rotating doesn't copy twice. */
    fun acceptShare(uris: List<Uri>, sharedText: String) {
        if (shareAccepted) return
        shareAccepted = true
        val trimmed = sharedText.trim()
        val isLink = trimmed.startsWith("http", ignoreCase = true) && trimmed.none { it.isWhitespace() }
        mutableState.update {
            it.copy(sharedText = trimmed, tags = if (isLink) it.tags + "link" else it.tags)
        }
        addFiles(uris)
    }

    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        mutableState.update { it.copy(importing = it.importing + uris.size, message = null) }
        viewModelScope.launch {
            importLock.withLock {
                for (uri in uris) {
                    val current = mutableState.value.files
                    val result = if (current.size >= DropRules.MAX_FILES) {
                        ImportResult.Failed("A drop can hold ${DropRules.MAX_FILES} files at most.")
                    } else {
                        importer.import(uri, DropRules.MAX_TOTAL_BYTES - current.sumOf { it.size })
                    }
                    mutableState.update {
                        when (result) {
                            is ImportResult.Ok -> it.copy(files = it.files + result.file, importing = it.importing - 1)
                            is ImportResult.Failed ->
                                it.copy(importing = it.importing - 1, message = result.reason, isError = true)
                        }
                    }
                }
            }
        }
    }

    fun startRecording() {
        val draft = mutableState.value
        if (draft.recordingSince != null || draft.saving) return
        if (draft.files.size >= DropRules.MAX_FILES) {
            showError("A drop can hold ${DropRules.MAX_FILES} files at most.")
            return
        }
        val room = DropRules.MAX_TOTAL_BYTES - draft.files.sumOf { it.size }
        val started = recorder.start(room) {
            stopRecording()
            showError("Stopped: that's as long as one recording can be.")
        }
        if (started) {
            mutableState.update { it.copy(recordingSince = SystemClock.elapsedRealtime(), message = null) }
        } else {
            showError("Couldn't start the microphone. Another app may be using it.")
        }
    }

    /** Ends the recording and attaches it to the draft. Does nothing if not recording. */
    fun stopRecording() {
        if (mutableState.value.recordingSince == null) return
        val file = recorder.stop()
        mutableState.update {
            if (file == null) {
                it.copy(recordingSince = null, message = "That was too short to save.", isError = true)
            } else {
                it.copy(recordingSince = null, files = it.files + StagedFile(file, VOICE_NAME, voice = true))
            }
        }
    }

    fun showError(message: String) = mutableState.update { it.copy(message = message, isError = true) }

    fun clearMessage() = mutableState.update { it.copy(message = null, isError = false) }

    fun removeFile(file: StagedFile) {
        files.discard(listOf(file))
        mutableState.update { it.copy(files = it.files - file) }
    }

    fun submit(project: ProjectEntity, onQueued: () -> Unit = {}) {
        val draft = mutableState.value
        if (!draft.canDrop) return
        mutableState.update { it.copy(saving = true, message = null) }
        viewModelScope.launch {
            val result = try {
                outbox.enqueue(
                    projectId = project.id,
                    projectName = project.name,
                    text = listOf(draft.text, draft.sharedText).map { it.trim() }.filter { it.isNotEmpty() }
                        .joinToString("\n\n"),
                    tags = draft.tags,
                    attachments = draft.files,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                EnqueueResult.Invalid("Couldn't save that on the phone. Check free space and try again.")
            }
            when (result) {
                is EnqueueResult.Invalid ->
                    mutableState.update { it.copy(saving = false, message = result.reason, isError = true) }
                is EnqueueResult.Queued -> {
                    saved[TEXT] = ""
                    saved[TAGS] = ArrayList<String>()
                    mutableState.value = DraftState(message = "Saved for ${project.name}.")
                    onQueued()
                }
            }
        }
    }

    override fun onCleared() {
        stopRecording()
        // Closed without dropping: the private copies aren't needed. Not while saving, though:
        // the outbox is taking these files over (leftovers are swept later).
        if (!mutableState.value.saving) files.discard(mutableState.value.files)
    }

    companion object {
        private const val TEXT = "draft_text"
        private const val TAGS = "draft_tags"
        private const val VOICE_NAME = "voice-note.m4a"

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as BinocucomApp
                DraftViewModel(
                    app.fileImporter,
                    app.outboxRepository,
                    app.dropFiles,
                    createSavedStateHandle(),
                    VoiceRecorder(app, app.dropFiles),
                )
            }
        }
    }
}
