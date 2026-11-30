package com.parzival.binocucom.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import com.parzival.binocucom.outbox.StoredAttachment
import kotlinx.serialization.json.Json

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
) {
    var confirmDelete by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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

/** The short word for a drop's state, with its color. */
@Composable
internal fun stateLabel(state: String): Pair<String, Color> = when (state) {
    OutboxState.SENT -> "Sent" to MaterialTheme.colorScheme.secondary
    OutboxState.SENDING -> "Sending..." to MaterialTheme.colorScheme.onSurfaceVariant
    OutboxState.FAILED -> "Failed" to MaterialTheme.colorScheme.error
    else -> "Waiting" to MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun DropRow(drop: OutboxEntity, transcript: String?, onRetry: () -> Unit, onDelete: () -> Unit) {
    DuskCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val time = DateUtils.getRelativeTimeSpanString(drop.createdMillis).toString()
            Text(
                "${drop.projectName}  -  $time",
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
            // Why it failed or is still waiting, when there's something to say.
            val reason = drop.error.takeIf { drop.state == OutboxState.FAILED || drop.state == OutboxState.PENDING }
            Text(listOfNotNull(word, reason).joinToString(": "), color = color, style = MaterialTheme.typography.bodySmall)
            transcript?.let {
                val text = when (it) {
                    "done" -> "Transcript ready on the PC"
                    "failed" -> "Transcription failed (audio is on the PC)"
                    else -> "Waiting for transcript"
                }
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (drop.state == OutboxState.FAILED || drop.state == OutboxState.PENDING) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (drop.state == OutboxState.FAILED) TextButton(onClick = onRetry) { Text("Retry") }
                    TextButton(onClick = onDelete) { Text("Delete") }
                }
            }
        }
    }
}

internal fun summary(drop: OutboxEntity): String {
    val names = runCatching { Json.decodeFromString<List<StoredAttachment>>(drop.attachments) }
        .getOrDefault(emptyList())
        .joinToString { it.name }
    return listOf(drop.text, names).filter { it.isNotBlank() }.joinToString("  |  ")
}
