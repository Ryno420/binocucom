package com.parzival.binocucom.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parzival.binocucom.data.db.OutboxState
import com.parzival.binocucom.sound.FeedbackCue

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Filled.Home),
    Builds("Builds", Icons.Filled.Android),
    Activity("Activity", Icons.Filled.History),
}

/** Full screens that sit on top of the tabs; Back closes them. */
private enum class Overlay(val title: String) {
    None("Binocucom"),
    Compose("New drop"),
    Trackpad("Trackpad"),
    Settings("Settings"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(viewModel: MainViewModel, draftViewModel: DraftViewModel, buildsViewModel: BuildsViewModel) {
    val context = LocalContext.current
    val view = LocalView.current
    val feedback = LocalFeedback.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val drops by viewModel.drops.collectAsStateWithLifecycle()
    val draft by draftViewModel.state.collectAsStateWithLifecycle()
    val builds by buildsViewModel.state.collectAsStateWithLifecycle()
    val unsent = drops.count { it.state != OutboxState.SENT }
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    var overlay by rememberSaveable { mutableStateOf(Overlay.None) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // What a Home capture button asked the compose screen to do, until it has done it.
    var captureAction by rememberSaveable { mutableStateOf<CaptureAction?>(null) }

    fun openCompose(action: CaptureAction?) {
        draftViewModel.clearMessage()
        captureAction = action
        overlay = Overlay.Compose
    }

    // The server is the truth: re-sync whenever the app comes to the front.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.reloadSelectedProject()
        viewModel.refresh()
        buildsViewModel.refresh()
    }

    // Back from another tab goes Home first. Declared before the overlay handler, which wins.
    BackHandler(enabled = tab != Tab.Home) { tab = Tab.Home }
    BackHandler(enabled = overlay != Overlay.None) { overlay = Overlay.None }

    // Recording only runs while the compose screen is showing.
    LaunchedEffect(tab, overlay) {
        if (overlay != Overlay.Compose) draftViewModel.stopRecording()
        if (overlay == Overlay.None) {
            if (tab != Tab.Builds) viewModel.refresh()
            if (tab != Tab.Activity) buildsViewModel.refresh()
        }
    }

    InstallPrompts(buildsViewModel)

    NebulaBackground {
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = {
                if (!(overlay == Overlay.Trackpad && isLandscape)) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = MaterialTheme.colorScheme.onSurface,
                            navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        title = { Text(overlay.title, style = MaterialTheme.typography.titleLarge) },
                        navigationIcon = {
                            if (overlay != Overlay.None) {
                                IconButton(onClick = { overlay = Overlay.None }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            }
                        },
                        actions = {
                            if (overlay == Overlay.None) {
                                ConnectionBadge(state.status, onClick = { overlay = Overlay.Settings })
                                IconButton(
                                    onClick = {
                                        feedback?.play(FeedbackCue.Tap, view)
                                        overlay = Overlay.Trackpad
                                    },
                                ) {
                                    Icon(
                                        Icons.Filled.TouchApp,
                                        contentDescription = "Trackpad",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        feedback?.play(FeedbackCue.Tap, view)
                                        openRemoteDesktop(context)
                                    },
                                ) {
                                    Icon(
                                        Icons.Filled.DesktopWindows,
                                        contentDescription = "Chrome Remote Desktop",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { overlay = Overlay.Settings }) {
                                    Icon(
                                        Icons.Filled.Settings,
                                        contentDescription = "Settings",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (overlay == Overlay.None) {
                    Column {
                        HorizontalDivider(color = RynoColors.HairlineTeal)
                        NavigationBar(
                            containerColor = RynoColors.FloatingNavy,
                            tonalElevation = 0.dp,
                        ) {
                            Tab.entries.forEach { entry ->
                                NavigationBarItem(
                                    selected = tab == entry,
                                    onClick = { tab = entry },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    icon = {
                                        BadgedBox(
                                            badge = {
                                                if (entry == Tab.Activity && unsent > 0) {
                                                    Badge(
                                                        containerColor = MaterialTheme.colorScheme.secondary,
                                                        contentColor = MaterialTheme.colorScheme.onSecondary,
                                                    ) { Text("$unsent") }
                                                }
                                            },
                                        ) { Icon(entry.icon, contentDescription = null) }
                                    },
                                    label = { Text(entry.label) },
                                )
                            }
                        }
                    }
                }
            },
        ) { padding ->
            val content = Modifier.fillMaxSize().padding(padding)
            when (overlay) {
                Overlay.Settings -> SettingsScreen(
                    state = state,
                    onScanned = viewModel::pairFromQr,
                    onScanError = viewModel::reportPairingError,
                    onPairManually = viewModel::pairManually,
                    onTest = viewModel::refresh,
                    onUnpair = viewModel::unpair,
                    pairingQrPayload = viewModel::pairingQrPayload,
                    modifier = content,
                )
                Overlay.Trackpad -> TrackpadScreen(
                    modifier = content,
                    onBack = { overlay = Overlay.None },
                )
                Overlay.Compose -> DropScreen(
                    state = state,
                    draft = draft,
                    draftViewModel = draftViewModel,
                    startAction = captureAction,
                    onActionStarted = { captureAction = null },
                    refreshing = refreshing,
                    onRefresh = viewModel::refresh,
                    onSelectProject = viewModel::selectProject,
                    onOpenSettings = { overlay = Overlay.Settings },
                    onQueued = { overlay = Overlay.None },
                    modifier = content,
                )
                Overlay.None -> when (tab) {
                    Tab.Home -> HomeScreen(
                        status = state.status,
                        draft = draft,
                        builds = builds,
                        drops = drops,
                        waiting = drops.count { it.state == OutboxState.PENDING || it.state == OutboxState.SENDING },
                        refreshing = refreshing,
                        onRefresh = {
                            viewModel.refresh()
                            buildsViewModel.refresh()
                        },
                        onCapture = { openCompose(it) },
                        onContinueDraft = { openCompose(null) },
                        onPair = { overlay = Overlay.Settings },
                        onInstall = buildsViewModel::install,
                        onSeeBuilds = { tab = Tab.Builds },
                        onSeeActivity = { tab = Tab.Activity },
                        modifier = content,
                    )
                    Tab.Builds -> BuildsScreen(buildsViewModel, content)
                    Tab.Activity -> RecentScreen(
                        status = state.status,
                        drops = drops,
                        transcripts = state.transcripts,
                        onRetry = viewModel::retryDrop,
                        onDelete = viewModel::deleteDrop,
                        onSendNow = viewModel::refresh,
                        onNewDrop = { openCompose(CaptureAction.Note) },
                        modifier = content,
                    )
                }
            }
        }
    }
}

/** A dot and a word in the top bar: is the PC there? */
@Composable
private fun ConnectionBadge(status: ServerStatus, onClick: () -> Unit) {
    val (label, dot) = when (status) {
        is ServerStatus.Online -> "Online" to OnlineDotColor
        ServerStatus.Checking -> "Checking" to MaterialTheme.colorScheme.onSurfaceVariant
        ServerStatus.NotPaired -> "Not paired" to MaterialTheme.colorScheme.onSurfaceVariant
        is ServerStatus.Problem -> "Offline" to MaterialTheme.colorScheme.error
    }
    TextButton(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(8.dp)) { drawCircle(dot) }
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val CRD_PACKAGE = "com.google.chromeremotedesktop"
private const val CRD_WEB_URL = "https://remotedesktop.google.com/access"

private fun openRemoteDesktop(context: Context) {
    val appIntent = context.packageManager.getLaunchIntentForPackage(CRD_PACKAGE)
    val intent = (appIntent ?: Intent(Intent.ACTION_VIEW, CRD_WEB_URL.toUri()))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
