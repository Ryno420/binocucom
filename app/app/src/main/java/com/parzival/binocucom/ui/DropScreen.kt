package com.parzival.binocucom.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.parzival.binocucom.outbox.DropRules
import com.parzival.binocucom.sound.FeedbackCue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DropScreen(
    state: UiState,
    draft: DraftState,
    draftViewModel: DraftViewModel,
    startAction: CaptureAction?,
    onActionStarted: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onSelectProject: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onQueued: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val feedback = LocalFeedback.current
    val view = LocalView.current
    val pickPhotos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(DropRules.MAX_FILES),
    ) { draftViewModel.addFiles(it) }
    val pickFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { draftViewModel.addFiles(it) }
    val project = state.projects.firstOrNull { it.id == state.selectedProjectId }
    val startVoice = rememberVoiceStarter(draftViewModel)
    val noteFocus = remember { FocusRequester() }
    val formShown = state.projects.isNotEmpty()

    LaunchedEffect(draft.isError, draft.message) {
        if (draft.isError && draft.message != null) {
            feedback?.play(FeedbackCue.Error, view)
        }
    }

    // Arriving from a Home button: do what it said, once.
    LaunchedEffect(startAction, formShown) {
        if (startAction == null || !formShown) return@LaunchedEffect
        when (startAction) {
            CaptureAction.Note -> {
                withFrameNanos { } // the field has to be on screen before it can take focus
                noteFocus.requestFocus()
            }
            CaptureAction.Voice -> startVoice()
            CaptureAction.Photo ->
                pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            CaptureAction.File -> pickFiles.launch(arrayOf("*/*"))
        }
        onActionStarted()
    }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Stay out of the way when all is well: this screen is for typing.
            if (state.status !is ServerStatus.Online) StatusCard(state.status)
            if (state.status == ServerStatus.NotPaired) {
                Button(onClick = onOpenSettings, shape = CircleShape) { Text("Pair with PC") }
            }
            if (state.projects.isNotEmpty()) {
                ProjectPills(state.projects, state.selectedProjectId, onSelectProject)
                OutlinedTextField(
                    value = draft.text,
                    onValueChange = draftViewModel::setText,
                    label = { Text("Note") },
                    minLines = 4,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().focusRequester(noteFocus),
                )
                TagChips(draft.tags, draftViewModel::toggleTag)
                RecordButton(draft, draftViewModel)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            pickPhotos.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                            )
                        },
                        shape = CircleShape,
                    ) { Text("Add photo") }
                    OutlinedButton(
                        onClick = { pickFiles.launch(arrayOf("*/*")) },
                        shape = CircleShape,
                    ) { Text("Add file") }
                }
                AttachmentList(draft.files, draft.importing, draftViewModel::removeFile)
                DraftMessage(draft)
                Button(
                    onClick = {
                        project?.let {
                            draftViewModel.submit(it) {
                                feedback?.play(FeedbackCue.Saved, view)
                                onQueued()
                            }
                        }
                    },
                    enabled = draft.canDrop && project != null,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Drop") }
            }
        }
    }
}

@Composable
fun StatusCard(status: ServerStatus) {
    val (title, detail) = when (status) {
        ServerStatus.NotPaired -> "Not paired" to "Pair with the PC in Settings."
        ServerStatus.Checking -> "Checking..." to "Contacting the PC."
        is ServerStatus.Online -> "Connected" to "PC server ${status.version.orEmpty()}".trim()
        is ServerStatus.Problem -> "Offline" to status.message
    }
    val border = if (status is ServerStatus.Problem) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    DuskCard(Modifier.fillMaxWidth(), borderColor = border) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = if (status is ServerStatus.Problem) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
