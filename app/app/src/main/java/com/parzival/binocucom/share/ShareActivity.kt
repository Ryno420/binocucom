package com.parzival.binocucom.share

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.MainActivity
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.sound.FeedbackCue
import com.parzival.binocucom.ui.AttachmentList
import com.parzival.binocucom.ui.BinocucomTheme
import com.parzival.binocucom.ui.DraftMessage
import com.parzival.binocucom.ui.DraftViewModel
import com.parzival.binocucom.ui.EmptyStateCard
import com.parzival.binocucom.ui.LocalFeedback
import com.parzival.binocucom.ui.ProjectPills
import com.parzival.binocucom.ui.TagChips

/** "Share to Binocucom": copy what was shared, pick a project, queue it, close. */
class ShareActivity : ComponentActivity() {
    private val draftViewModel: DraftViewModel by viewModels { DraftViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        // Start copying immediately: permission to read shared files ends when this activity does.
        draftViewModel.acceptShare(sharedUris(intent), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
        setContent {
            BinocucomTheme {
                ShareSheet()
            }
        }
    }

    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND ->
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ShareSheet() {
        val app = application as BinocucomApp
        val feedback = LocalFeedback.current
        val view = LocalView.current
        val draft by draftViewModel.state.collectAsStateWithLifecycle()
        // Null while loading, so "not paired" doesn't flash before the list arrives.
        val projects by produceState<List<ProjectEntity>?>(null) {
            app.projectRepository.projects.collect { value = it }
        }
        var picked by rememberSaveable { mutableStateOf(app.lastProjectStore.projectId) }
        val project = projects?.let { list -> list.firstOrNull { it.id == picked } ?: list.firstOrNull() }

        LaunchedEffect(draft.isError, draft.message) {
            if (draft.isError && draft.message != null) {
                feedback?.play(FeedbackCue.Error, view)
            }
        }

        ModalBottomSheet(
            onDismissRequest = ::finish,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Drop to Binocucom", style = MaterialTheme.typography.titleLarge)
                val list = projects
                if (list != null && list.isEmpty()) {
                    EmptyStateCard(
                        message = "Pair with your PC in Binocucom before sharing files here.",
                        actionLabel = "Open Binocucom",
                        onAction = {
                            startActivity(Intent(this@ShareActivity, MainActivity::class.java))
                            finish()
                        },
                    )
                } else if (list != null) {
                    ProjectPills(list, project?.id) { picked = it }
                    if (draft.sharedText.isNotEmpty()) {
                        Text(
                            draft.sharedText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AttachmentList(draft.files, draft.importing, draftViewModel::removeFile)
                    OutlinedTextField(
                        value = draft.text,
                        onValueChange = draftViewModel::setText,
                        label = { Text("Note (optional)") },
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TagChips(draft.tags, draftViewModel::toggleTag)
                    DraftMessage(draft)
                    Button(
                        onClick = {
                            val target = project ?: return@Button
                            draftViewModel.submit(target) {
                                feedback?.play(FeedbackCue.Saved, view)
                                app.lastProjectStore.projectId = target.id
                                Toast.makeText(app, "Saved for ${target.name}", Toast.LENGTH_SHORT).show()
                                finish()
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
}
