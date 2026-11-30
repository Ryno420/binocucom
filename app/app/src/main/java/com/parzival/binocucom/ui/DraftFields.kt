package com.parzival.binocucom.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.outbox.DropRules
import com.parzival.binocucom.outbox.StagedFile

// Pieces shared by the Drop tab and the share sheet.

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectPills(projects: List<ProjectEntity>, selectedId: String?, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        projects.forEach { project ->
            val selected = project.id == selectedId
            FilterChip(
                selected = selected,
                onClick = { onSelect(project.id) },
                shape = RoundedCornerShape(12.dp),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                label = { Text(if (project.available) project.name else "${project.name} (not mounted)") },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagChips(selected: Set<String>, onToggle: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DropRules.QUICK_TAGS.forEach { tag ->
            val active = tag in selected
            FilterChip(
                selected = active,
                onClick = { onToggle(tag) },
                shape = RoundedCornerShape(12.dp),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = active,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                label = { Text(tag) },
            )
        }
    }
}

@Composable
fun AttachmentList(files: List<StagedFile>, importing: Int, onRemove: (StagedFile) -> Unit) {
    val context = LocalContext.current
    files.forEach { file ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${file.name}  (${Formatter.formatShortFileSize(context, file.size)})",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { onRemove(file) }) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Remove ${file.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (importing > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                "Copying...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun DraftMessage(state: DraftState) {
    state.message?.let {
        Text(
            it,
            color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
