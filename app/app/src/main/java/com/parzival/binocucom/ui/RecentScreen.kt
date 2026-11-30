package com.parzival.binocucom.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import com.parzival.binocucom.outbox.StoredAttachment
import kotlinx.serialization.json.Json

/**
 * The Activity tab. One column of cards on a phone; with [twoPane], a mail-style list on the left and
 * the open drop in full on the right.
 */
@Composable
fun RecentScreen(
    status: ServerStatus,
    drops: List<OutboxEntity>,
    transcripts: Map<String, String>,
    onRetry: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSendNow: () -> Unit,
    onNewDrop: () -> Unit = {},
    modifier: Modifier = Modifier,
    twoPane: Boolean = false,
    openDropId: String? = null,
    onOpenDrop: (String) -> Unit = {},
    transcriptTexts: Map<String, TranscriptText> = emptyMap(),
    onLoadTranscript: (String) -> Unit = {},
) {
    var confirmDelete by rememberSaveable { mutableStateOf<String?>(null) }

    if (twoPane) {
        // Gone (deleted, or pruned after sending) reads the same as never picked.
        val open = drops.firstOrNull { it.id == openDropId }
        Row(modifier) {
            LazyColumn(
                Modifier.weight(0.4f).fillMaxHeight(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listHeader(status, drops, onSendNow, onNewDrop)
                items(drops, key = { it.id }) { drop ->
                    FadeInItem {
                        DropListRow(
                            drop,
                            transcripts[drop.id],
                            isOpen = drop.id == open?.id,
                            onClick = { onOpenDrop(drop.id) },
                        )
                    }
                }
            }
            VerticalDivider(color = RynoColors.HairlineTeal)
            val pane = Modifier.weight(0.6f).fillMaxHeight()
            if (open == null) {
                Box(pane.padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (drops.isEmpty()) "Nothing to read yet." else "Pick a drop to read it here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // Keyed so each drop starts scrolled to its top.
                key(open.id) {
                    DropDetail(
                        open,
                        transcripts[open.id],
                        transcriptTexts[open.id],
                        online = status is ServerStatus.Online,
                        onLoadTranscript = { onLoadTranscript(open.id) },
                        onRetry = { onRetry(open.id) },
                        onDelete = { confirmDelete = open.id },
                        modifier = pane,
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            listHeader(status, drops, onSendNow, onNewDrop)
            items(drops, key = { it.id }) { drop ->
                FadeInItem {
                    DropRow(
                        drop,
                        transcripts[drop.id],
                        onRetry = { onRetry(drop.id) },
                        onDelete = { confirmDelete = drop.id },
                    )
                }
            }
        }
    }

    confirmDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this drop?") },
            text = { Text("It hasn't reached the PC. Deleting it removes the only copy in Binocucom.") },
            confirmButton = {
                TextButton(onClick = { onDelete(id); confirmDelete = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep") } },
        )
    }
}

/** The connection card, "send now", and the empty state: the same above either list. */
private fun LazyListScope.listHeader(
    status: ServerStatus,
    drops: List<OutboxEntity>,
    onSendNow: () -> Unit,
    onNewDrop: () -> Unit,
) {
    item { StatusCard(status) }
    if (drops.any { it.state == OutboxState.PENDING }) {
        item { TextButton(onClick = onSendNow) { Text("Send waiting drops now") } }
    }
    if (drops.isEmpty()) {
        item {
            EmptyStateCard(
                message = "Your sent and queued drops will show up here.",
                actionLabel = "New drop",
                onAction = onNewDrop,
            )
        }
    }
}

/** The short word for a drop's state, with its color. */
@Composable
internal fun stateLabel(state: String): Pair<String, Color> = when (state) {
    OutboxState.SENT -> "Sent" to MaterialTheme.colorScheme.secondary
    OutboxState.SENDING -> "Sending..." to MaterialTheme.colorScheme.onSurfaceVariant
    OutboxState.FAILED -> "Failed" to MaterialTheme.colorScheme.error
    else -> "Waiting" to MaterialTheme.colorScheme.onSurfaceVariant
}

/** Why it failed or is still waiting, when there's something to say. */
private fun stateReason(drop: OutboxEntity): String? =
    drop.error.takeIf { drop.state == OutboxState.FAILED || drop.state == OutboxState.PENDING }

@Composable
private fun DropRow(drop: OutboxEntity, transcript: String?, onRetry: () -> Unit, onDelete: () -> Unit) {
    DuskCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "${drop.projectName}  -  ${timeAgo(drop)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                summary(drop),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val (word, color) = stateLabel(drop.state)
            Text(
                listOfNotNull(word, stateReason(drop)).joinToString(": "),
                color = color,
                style = MaterialTheme.typography.bodySmall,
            )
            transcript?.let {
                Text(
                    transcriptStatusText(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DropActions(drop, onRetry, onDelete)
        }
    }
}

/** Retry for a failed drop; Delete for one that never reached the PC. Nothing for the rest. */
@Composable
private fun DropActions(drop: OutboxEntity, onRetry: () -> Unit, onDelete: () -> Unit) {
    if (drop.state == OutboxState.FAILED || drop.state == OutboxState.PENDING) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (drop.state == OutboxState.FAILED) TextButton(onClick = onRetry) { Text("Retry") }
            TextButton(onClick = onDelete) { Text("Delete") }
        }
    }
}

/** One line of the two-pane list: who it's for, when, how it starts and where it stands. */
@Composable
private fun DropListRow(drop: OutboxEntity, transcript: String?, isOpen: Boolean, onClick: () -> Unit) {
    DuskClickableCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { selected = isOpen },
        shape = RoundedCornerShape(12.dp),
        containerColor = listRowColor(isOpen),
        borderColor = listRowBorder(isOpen),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    drop.projectName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text(
                    timeAgo(drop),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Text(
                firstLine(drop),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val (word, color) = stateLabel(drop.state)
            Text(
                listOfNotNull(word, transcript?.let(::transcriptStatusText)).joinToString("  -  "),
                style = MaterialTheme.typography.bodySmall,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Everything the phone knows about one drop, plus a voice note's words fetched from the PC. */
@Composable
private fun DropDetail(
    drop: OutboxEntity,
    transcriptStatus: String?,
    transcript: TranscriptText?,
    online: Boolean,
    onLoadTranscript: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val attachments = attachmentsOf(drop)
    val hasVoice = attachments.any { it.voice }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DuskCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(drop.projectName, style = MaterialTheme.typography.titleLarge)
                val date = DateUtils.formatDateTime(
                    context,
                    drop.createdMillis,
                    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
                )
                Muted("$date  -  ${timeAgo(drop)}")
                val (word, color) = stateLabel(drop.state)
                Text(
                    listOfNotNull(word, stateReason(drop)).joinToString(": "),
                    color = color,
                    style = MaterialTheme.typography.bodyMedium,
                )
                val tags = drop.tags.split(',').filter { it.isNotBlank() }
                Muted("Type: ${drop.type}")
                Muted("Tags: ${if (tags.isEmpty()) "none" else tags.joinToString()}")
                drop.serverFile?.let { Muted("On the PC: $it") }
                DropActions(drop, onRetry, onDelete)
            }
        }

        if (drop.text.isNotBlank()) {
            DetailCard("Text") {
                SelectionContainer { Text(drop.text, style = MaterialTheme.typography.bodyLarge) }
            }
        }

        if (attachments.isNotEmpty()) {
            DetailCard("Attachments (${attachments.size})") {
                attachments.forEach {
                    Text(
                        if (it.voice) "${it.name}  (voice note)" else it.name,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        if (hasVoice || transcriptStatus != null) {
            if (drop.state == OutboxState.SENT && transcriptStatus != "failed") {
                // Asks again when the status moves on or the PC comes back; a transcript in hand is kept.
                LaunchedEffect(transcriptStatus, online) { onLoadTranscript() }
            }
            DetailCard("Transcript") {
                // Words in hand beat a status list that hasn't caught up yet.
                val statusNow = if (transcript is TranscriptText.Ready) "done" else transcriptStatus
                val statusLine = statusNow?.let(::transcriptStatusText)
                statusLine?.let { Muted(it) }
                when {
                    drop.state != OutboxState.SENT -> Muted("The PC writes the transcript after this drop arrives.")
                    transcript is TranscriptText.Ready -> SelectionContainer {
                        Text(
                            transcript.text.ifBlank { "No speech was picked up." },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    transcript == TranscriptText.Loading -> Muted("Getting the transcript from the PC...")
                    transcript is TranscriptText.Missing -> {
                        if (transcript.reason != statusLine) Muted(transcript.reason)
                        TextButton(onClick = onLoadTranscript) { Text("Check again") }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailCard(title: String, content: @Composable () -> Unit) {
    DuskCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The open row of a two-pane list stands out; the rest look like any card. */
internal fun listRowColor(isOpen: Boolean): Color =
    if (isOpen) RynoColors.TonalEmerald else RynoColors.DeepNavy.copy(alpha = 0.80f)

internal fun listRowBorder(isOpen: Boolean): Color =
    if (isOpen) RynoColors.NeonGreen.copy(alpha = 0.6f) else RynoColors.HairlineTeal

internal fun transcriptStatusText(status: String): String = when (status) {
    "done" -> "Transcript ready on the PC"
    "failed" -> "Transcription failed (audio is on the PC)"
    else -> "Waiting for transcript"
}

internal fun timeAgo(drop: OutboxEntity): String =
    DateUtils.getRelativeTimeSpanString(drop.createdMillis).toString()

private fun attachmentsOf(drop: OutboxEntity): List<StoredAttachment> =
    runCatching { Json.decodeFromString<List<StoredAttachment>>(drop.attachments) }.getOrDefault(emptyList())

internal fun summary(drop: OutboxEntity): String {
    val names = attachmentsOf(drop).joinToString { it.name }
    return listOf(drop.text, names).filter { it.isNotBlank() }.joinToString("  |  ")
}

/** The one line a list row shows: the first line typed, else the attached files' names. */
internal fun firstLine(drop: OutboxEntity): String =
    drop.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        ?: attachmentsOf(drop).joinToString { it.name }
