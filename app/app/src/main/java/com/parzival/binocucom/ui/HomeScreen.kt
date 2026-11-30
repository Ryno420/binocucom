package com.parzival.binocucom.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parzival.binocucom.builds.groupBuilds
import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.net.BuildDto
import com.parzival.binocucom.sound.FeedbackCue

/** What a capture button on Home opens the compose screen to do. */
enum class CaptureAction(val label: String, val icon: ImageVector) {
    Note("Note", Icons.AutoMirrored.Filled.NoteAdd),
    Voice("Voice", Icons.Filled.Mic),
    Photo("Photo", Icons.Filled.PhotoCamera),
    File("File", Icons.Filled.AttachFile),
}

private const val HOME_BUILDS = 3
private const val HOME_DROPS = 3
private const val HOME_DROPS_TWO_PANE = 8

/** The front door: capture in one tap, then what's new from the PC and what was sent lately. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    status: ServerStatus,
    draft: DraftState,
    builds: BuildsState,
    drops: List<OutboxEntity>,
    waiting: Int,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onCapture: (CaptureAction) -> Unit,
    onContinueDraft: () -> Unit,
    onPair: () -> Unit,
    onInstall: (BuildDto) -> Unit,
    onSeeBuilds: () -> Unit,
    onSeeActivity: () -> Unit,
    modifier: Modifier = Modifier,
    /** Tablet landscape: capture on the left; builds and more of the recent drops on the right. */
    twoPane: Boolean = false,
    /** Two panes only: a tapped drop opens on Activity. */
    onOpenDrop: (String) -> Unit = {},
) {
    val capture: @Composable () -> Unit = {
        CaptureSection(status, draft, waiting, onCapture, onContinueDraft, onPair)
    }
    val news: @Composable () -> Unit = {
        SectionHeader("Latest builds", onSeeBuilds)
        builds.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        val projects = groupBuilds(builds.builds).let { if (twoPane) it else it.take(HOME_BUILDS) }
        if (projects.isEmpty()) {
            if (builds.loading) {
                Text(
                    "Loading builds...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                EmptyStateCard(
                    message = builds.listError ?: "Builds exported on your PC will appear here ready to install.",
                    actionLabel = "Refresh",
                    onAction = onRefresh,
                )
            }
        }
        projects.forEach { project ->
            BuildRow(project.projectName, project.current, builds, onInstall)
        }

        SectionHeader("Recent drops", onSeeActivity)
        if (drops.isEmpty()) {
            EmptyStateCard(
                message = "Capture a note, voice memo, or photo to send it to your PC.",
                actionLabel = "New note",
                onAction = { onCapture(CaptureAction.Note) },
            )
        }
        drops.take(if (twoPane) HOME_DROPS_TWO_PANE else HOME_DROPS).forEach { drop ->
            DropLine(drop, showTime = twoPane) { if (twoPane) onOpenDrop(drop.id) else onSeeActivity() }
        }
    }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier) {
        if (twoPane) {
            Row(Modifier.fillMaxSize()) {
                HomePane(Modifier.weight(0.4f), PaddingValues(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 16.dp)) {
                    capture()
                }
                HomePane(Modifier.weight(0.6f), PaddingValues(start = 8.dp, top = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    news()
                }
            }
        } else {
            HomePane(Modifier.fillMaxWidth(), PaddingValues(16.dp)) {
                capture()
                news()
            }
        }
    }
}

/** One scrolling column of Home. */
@Composable
private fun HomePane(modifier: Modifier, padding: PaddingValues, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

/** The capture tiles, with whatever needs saying about the PC, the draft and the queue. */
@Composable
private fun CaptureSection(
    status: ServerStatus,
    draft: DraftState,
    waiting: Int,
    onCapture: (CaptureAction) -> Unit,
    onContinueDraft: () -> Unit,
    onPair: () -> Unit,
) {
    val feedback = LocalFeedback.current
    val view = LocalView.current

    if (status == ServerStatus.NotPaired) {
        StatusCard(status)
        Button(onClick = onPair, shape = CircleShape) { Text("Pair with PC") }
    } else if (status is ServerStatus.Problem) {
        StatusCard(status)
    }

    CaptureAction.entries.chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEach { action ->
                CaptureTile(
                    action = action,
                    onClick = {
                        feedback?.play(FeedbackCue.Tap, view)
                        onCapture(action)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    if (draft.text.isNotBlank() || draft.files.isNotEmpty()) {
        DuskClickableCard(onClick = onContinueDraft, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Unsent draft", style = MaterialTheme.typography.titleSmall)
                val files = when (draft.files.size) {
                    0 -> ""
                    1 -> "1 file"
                    else -> "${draft.files.size} files"
                }
                Text(
                    listOf(draft.text.trim(), files).filter { it.isNotEmpty() }.joinToString("  |  "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (waiting > 0) {
        Text(
            if (waiting == 1) "1 drop waiting to send" else "$waiting drops waiting to send",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CaptureTile(action: CaptureAction, onClick: () -> Unit, modifier: Modifier) {
    DuskClickableCard(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        containerColor = RynoColors.TonalEmerald.copy(alpha = 0.85f),
        contentColor = RynoColors.StarlightWhite,
        borderColor = RynoColors.CosmicTeal.copy(alpha = 0.35f),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                action.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp),
            )
            Text(action.label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun SectionHeader(title: String, onSeeAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onSeeAll) { Text("See all") }
    }
}

@Composable
private fun BuildRow(name: String, build: BuildDto, state: BuildsState, onInstall: (BuildDto) -> Unit) {
    DuskCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        build.version?.let { "v$it" } ?: build.filename,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state.active == build) {
                    Text(
                        "${(state.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Button(
                        onClick = { onInstall(build) },
                        enabled = state.active == null,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 34.dp),
                    ) { Text("Install") }
                }
            }
            if (state.active == build) {
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun DropLine(drop: OutboxEntity, showTime: Boolean, onClick: () -> Unit) {
    DuskClickableCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(summary(drop), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (showTime) "${drop.projectName}  -  ${timeAgo(drop)}" else drop.projectName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val (label, color) = stateLabel(drop.state)
            Text(label, color = color, style = MaterialTheme.typography.labelLarge)
        }
    }
}
