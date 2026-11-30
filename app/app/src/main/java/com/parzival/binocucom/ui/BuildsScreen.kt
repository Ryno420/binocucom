package com.parzival.binocucom.ui

import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parzival.binocucom.builds.InstallEvent
import com.parzival.binocucom.builds.ProjectBuilds
import com.parzival.binocucom.builds.groupBuilds
import com.parzival.binocucom.builds.modifiedAt
import com.parzival.binocucom.data.net.BuildDto
import com.parzival.binocucom.sound.FeedbackCue

/**
 * The Builds tab. One card per project on a phone; with [twoPane], the projects on the left and the
 * open one's builds, older ones included, on the right.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BuildsScreen(
    viewModel: BuildsViewModel,
    modifier: Modifier = Modifier,
    twoPane: Boolean = false,
    openProjectId: String? = null,
    onOpenProject: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    PullToRefreshBox(isRefreshing = state.loading, onRefresh = viewModel::refresh, modifier = modifier) {
        if (twoPane) {
            BuildsTwoPane(state, openProjectId, onOpenProject, viewModel::install, viewModel::refresh)
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                listNotices(state, viewModel::refresh)
                items(groupBuilds(state.builds), key = { it.projectId }) { project ->
                    FadeInItem {
                        ProjectCard(project, state, onInstall = viewModel::install)
                    }
                }
            }
        }
    }
}

/** The last install's result, why the list failed, or that it's empty: the same above either list. */
private fun LazyListScope.listNotices(state: BuildsState, onRefresh: () -> Unit) {
    state.message?.let { msg ->
        item {
            DuskCard(Modifier.fillMaxWidth()) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
            }
        }
    }
    state.listError?.let { err ->
        item {
            EmptyStateCard(message = err, actionLabel = "Retry", onAction = onRefresh)
        }
    }
    if (state.builds.isEmpty() && !state.loading && state.listError == null) {
        item {
            EmptyStateCard(
                message = "Builds exported on your PC will appear here ready to install.",
                actionLabel = "Refresh",
                onAction = onRefresh,
            )
        }
    }
}

@Composable
private fun BuildsTwoPane(
    state: BuildsState,
    openProjectId: String?,
    onOpenProject: (String) -> Unit,
    onInstall: (BuildDto) -> Unit,
    onRefresh: () -> Unit,
) {
    val projects = groupBuilds(state.builds)
    // Nothing picked, or the pick left the list: show the most recently built.
    val open = projects.firstOrNull { it.projectId == openProjectId } ?: projects.firstOrNull()
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(0.4f).fillMaxHeight(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listNotices(state, onRefresh)
            items(projects, key = { it.projectId }) { project ->
                FadeInItem {
                    ProjectListRow(
                        project,
                        state,
                        isOpen = project.projectId == open?.projectId,
                        onClick = { onOpenProject(project.projectId) },
                    )
                }
            }
        }
        VerticalDivider(color = RynoColors.HairlineTeal)
        val pane = Modifier.weight(0.6f).fillMaxHeight()
        if (open == null) {
            Spacer(pane)
        } else {
            // Keyed so each project starts scrolled to its current build.
            key(open.projectId) { ProjectDetail(open, state, onInstall, pane) }
        }
    }
}

/** One line of the two-pane list: the project, its current build, and what else there is. */
@Composable
private fun ProjectListRow(project: ProjectBuilds, state: BuildsState, isOpen: Boolean, onClick: () -> Unit) {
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
                    project.projectName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                project.current.version?.let {
                    Text("v$it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
            Text(
                project.current.filename,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            val status = when {
                state.active?.project == project.projectId -> "Downloading ${(state.progress * 100).toInt()}%"
                project.older.isEmpty() -> age(project.current)
                else -> "${age(project.current)}  -  ${project.older.size} older"
            }
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The open project: its current build with Install, then the older ones, already unfolded. */
@Composable
private fun ProjectDetail(
    project: ProjectBuilds,
    state: BuildsState,
    onInstall: (BuildDto) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            DuskCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val version = project.current.version?.let { "  v$it" }.orEmpty()
                    Text(project.projectName + version, style = MaterialTheme.typography.titleLarge)
                    BuildEntry(project.current, state, onInstall)
                }
            }
        }
        if (project.older.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Older builds (${project.older.size})", style = MaterialTheme.typography.titleMedium)
                    OlderBuildsNote()
                }
            }
            items(project.older, key = { it.filename }) { build ->
                DuskCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) { BuildEntry(build, state, onInstall) }
                }
            }
        }
    }
}

@Composable
private fun OlderBuildsNote() {
    Text(
        "Android won't install an older version over a newer one.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The project's current build with its Install button; older builds open underneath on request. */
@Composable
private fun ProjectCard(project: ProjectBuilds, state: BuildsState, onInstall: (BuildDto) -> Unit) {
    var showOlder by rememberSaveable(project.projectId) { mutableStateOf(false) }
    DuskCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val version = project.current.version?.let { "  v$it" }.orEmpty()
            Text(project.projectName + version, style = MaterialTheme.typography.titleMedium)
            BuildEntry(project.current, state, onInstall)
            if (project.older.isNotEmpty()) {
                TextButton(onClick = { showOlder = !showOlder }) {
                    Text(if (showOlder) "Hide older builds" else "Older builds (${project.older.size})")
                }
            }
            if (showOlder) {
                OlderBuildsNote()
                project.older.forEach { build ->
                    HorizontalDivider(
                        Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    BuildEntry(build, state, onInstall)
                }
            }
        }
    }
}

@Composable
private fun BuildEntry(build: BuildDto, state: BuildsState, onInstall: (BuildDto) -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            build.filename,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val size = Formatter.formatShortFileSize(context, build.size)
        Text(
            "$size  -  ${age(build)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.active == build) {
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            Text(
                "Downloading ${(state.progress * 100).toInt()}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Button(
                onClick = { onInstall(build) },
                enabled = state.active == null,
                shape = CircleShape,
            ) { Text("Install") }
        }
    }
}

private fun age(build: BuildDto): String =
    DateUtils.getRelativeTimeSpanString(modifiedAt(build).toEpochMilli()).toString()

/** Install follow-ups that must work whichever tab is showing. */
@Composable
fun InstallPrompts(viewModel: BuildsViewModel) {
    val context = LocalContext.current
    val view = LocalView.current
    val feedback = LocalFeedback.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Collected only while the app is visible, so Android's dialog is never launched from the background.
    val event by viewModel.installEvents.latest.collectAsStateWithLifecycle()

    LaunchedEffect(event) {
        val current = event ?: return@LaunchedEffect
        when (current) {
            is InstallEvent.NeedsConfirmation ->
                context.startActivity(Intent(current.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            InstallEvent.Succeeded -> feedback?.play(FeedbackCue.Installed, view)
            is InstallEvent.Failed -> feedback?.play(FeedbackCue.Error, view)
        }
        viewModel.eventHandled(current)
    }

    LaunchedEffect(state.listError) {
        if (state.listError != null) feedback?.play(FeedbackCue.Error, view)
    }

    LaunchedEffect(state.message) {
        val msg = state.message
        if (msg != null && msg != "Installed.") {
            feedback?.play(FeedbackCue.Error, view)
        }
    }

    if (state.needsPermission) {
        AlertDialog(
            onDismissRequest = viewModel::permissionPromptDone,
            title = { Text("Allow installs") },
            text = { Text("Android needs your OK once before Binocucom can install apps. Then tap Install again.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.permissionPromptDone()
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                "package:${context.packageName}".toUri(),
                            ),
                        )
                    },
                ) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = viewModel::permissionPromptDone) { Text("Cancel") } },
        )
    }
}
