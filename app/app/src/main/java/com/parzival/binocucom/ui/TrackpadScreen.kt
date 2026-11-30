package com.parzival.binocucom.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.prefs.TrackpadPrefs
import com.parzival.binocucom.remote.KeyboardAction
import com.parzival.binocucom.remote.KeyboardLiveDiff
import com.parzival.binocucom.remote.ScrollFling
import com.parzival.binocucom.remote.ScrollVelocityTracker
import com.parzival.binocucom.remote.TrackpadClient
import com.parzival.binocucom.remote.TrackpadStatus
import com.parzival.binocucom.sound.FeedbackCue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.hypot

private const val HOLD_RIGHT_CLICK_MS = 420L
private const val TAP_MAX_MS = 260L
private const val TWO_FINGER_TAP_MAX_MS = 280L
private const val DOUBLE_TAP_WINDOW_MS = 280L
private const val SCROLL_TICK_STEP_DP = 20f
private const val SCROLL_TICK_MIN_INTERVAL_MS = 45L
private const val ORIENTATION_AUTO = 0
private const val ORIENTATION_LANDSCAPE = 1
private const val ORIENTATION_PORTRAIT = 2

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun TrackpadScreen(
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val app = context.applicationContext as BinocucomApp
    val view = LocalView.current
    val feedback = LocalFeedback.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sensitivity by app.trackpadPrefs.sensitivity.collectAsStateWithLifecycle()
    val connection by app.connectionStore.connection.collectAsStateWithLifecycle(initialValue = null)
    val client = remember { TrackpadClient(BinocucomApi.defaultClient()) }
    val status by client.status.collectAsStateWithLifecycle()
    var dragLocked by remember { mutableStateOf(false) }
    var leftDown by remember { mutableStateOf(false) }
    var doubleTapDragging by remember { mutableStateOf(false) }
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }
    var orientationMode by rememberSaveable { mutableStateOf(ORIENTATION_AUTO) }
    var activeMods by remember { mutableStateOf(emptySet<String>()) }
    var fieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = KeyboardLiveDiff.SENTINEL,
                selection = TextRange(KeyboardLiveDiff.SENTINEL.length),
            ),
        )
    }
    val keyboardFocus = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(activity, orientationMode) {
        activity?.requestedOrientation = when (orientationMode) {
            ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(activity) {
        onDispose {
            // Only restore unspecified when leaving Trackpad, not during orientation recreation.
            if (activity != null && !activity.isChangingConfigurations) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    LaunchedEffect(connection) {
        dragLocked = false
        leftDown = false
        doubleTapDragging = false
        activeMods = emptySet()
        client.connect(connection)
    }

    LaunchedEffect(keyboardOpen) {
        if (keyboardOpen) {
            delay(60L)
            keyboardFocus.requestFocus()
            keyboardController?.show()
        } else {
            keyboardController?.hide()
            activeMods = emptySet()
        }
    }

    DisposableEffect(client) {
        onDispose { client.close() }
    }

    fun dispatchSpecialKey(key: String) {
        feedback?.play(FeedbackCue.Tap, view)
        client.sendKey(key, activeMods.toList())
        if (activeMods.isNotEmpty()) activeMods = emptySet()
    }

    fun resetInputBuffer() {
        fieldValue = TextFieldValue(
            text = KeyboardLiveDiff.SENTINEL,
            selection = TextRange(KeyboardLiveDiff.SENTINEL.length),
        )
    }

    fun toggleKeyboard() {
        feedback?.play(FeedbackCue.Tap, view)
        keyboardOpen = !keyboardOpen
    }

    fun toggleRotation() {
        feedback?.play(FeedbackCue.Tap, view)
        orientationMode = when {
            !isLandscape -> ORIENTATION_LANDSCAPE
            orientationMode == ORIENTATION_LANDSCAPE -> ORIENTATION_AUTO
            else -> ORIENTATION_PORTRAIT
        }
    }

    fun onKeyboardValueChange(incoming: TextFieldValue) {
        if (incoming.text == fieldValue.text) {
            fieldValue = incoming
            return
        }
        val diff = KeyboardLiveDiff.diff(
            previous = fieldValue.text,
            current = incoming.text,
            activeMods = activeMods.toList(),
            composing = incoming.composition != null,
        )
        diff.actions.forEach { action ->
            when (action) {
                is KeyboardAction.Text -> client.sendText(action.text)
                is KeyboardAction.Key -> client.sendKey(action.key, action.mods)
            }
        }
        if (diff.consumedModifiers) activeMods = emptySet()
        fieldValue = if (diff.nextBuffer == incoming.text) {
            incoming
        } else {
            TextFieldValue(
                text = diff.nextBuffer,
                selection = TextRange(diff.nextBuffer.length),
            )
        }
    }

    fun onLeftPressChange(pressed: Boolean) {
        leftDown = pressed
        if (pressed) {
            dragLocked = false
            feedback?.play(FeedbackCue.Tap, view)
            client.sendDown("left")
        } else {
            client.sendUp("left")
        }
    }

    fun onDragToggle() {
        feedback?.play(FeedbackCue.Tap, view)
        dragLocked = !dragLocked
        if (dragLocked) client.sendDown("left") else client.sendUp("left")
    }

    fun onRightButtonClick() {
        feedback?.play(FeedbackCue.Tap, view)
        client.sendClick("right")
    }

    val latestSensitivity by rememberUpdatedState(sensitivity)

    @Composable
    fun padSurface(surfaceModifier: Modifier) {
        TrackpadSurface(
            modifier = surfaceModifier,
            dragHighlight = dragLocked || doubleTapDragging,
            onMove = { dxDp, dyDp -> client.sendMove(dxDp, dyDp, latestSensitivity) },
            onScroll = { dxDp, dyDp -> client.sendScroll(dxDp, dyDp) },
            onScrollTick = { feedback?.play(FeedbackCue.Scroll, view) },
            onLeftClick = {
                feedback?.play(FeedbackCue.Tap, view)
                client.sendClick("left")
            },
            onLeftDown = {
                dragLocked = false
                feedback?.play(FeedbackCue.Tap, view)
                client.sendDown("left")
            },
            onLeftUp = { client.sendUp("left") },
            onDoubleTapDragChange = { doubleTapDragging = it },
            onRightClick = { fromHold ->
                if (fromHold) {
                    val haptic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.CONFIRM
                    } else {
                        HapticFeedbackConstants.LONG_PRESS
                    }
                    view.performHapticFeedback(haptic)
                    feedback?.play(FeedbackCue.Tap, null)
                } else {
                    feedback?.play(FeedbackCue.Tap, view)
                }
                client.sendClick("right")
            },
        )
    }

    @Composable
    fun keyboardSection() {
        KeyboardDock(
            fieldValue = fieldValue,
            focusRequester = keyboardFocus,
            activeMods = activeMods,
            onToggleMod = { mod ->
                feedback?.play(FeedbackCue.Tap, view)
                activeMods = if (mod in activeMods) activeMods - mod else activeMods + mod
            },
            onValueChange = ::onKeyboardValueChange,
            onEnterAction = {
                dispatchSpecialKey("enter")
                resetInputBuffer()
            },
            onBackspaceClick = {
                dispatchSpecialKey("backspace")
                resetInputBuffer()
            },
            onSpecialKey = ::dispatchSpecialKey,
        )
    }

    val rotationHighlighted = orientationMode == ORIENTATION_LANDSCAPE

    if (isLandscape) {
        Row(
            modifier
                .displayCutoutPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                padSurface(Modifier.weight(1f).fillMaxWidth())
                if (keyboardOpen) {
                    keyboardSection()
                }
            }
            Column(
                Modifier.width(136.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LandscapeControlCard(
                    status = status,
                    sensitivity = sensitivity,
                    keyboardOpen = keyboardOpen,
                    rotationLockedLandscape = rotationHighlighted,
                    onBack = onBack,
                    onToggleKeyboard = ::toggleKeyboard,
                    onToggleRotation = ::toggleRotation,
                    onSensitivityChange = app.trackpadPrefs::setSensitivity,
                    onReconnect = client::reconnect,
                )
                if (!keyboardOpen) {
                    HoldButton(
                        label = "Left",
                        active = leftDown || dragLocked || doubleTapDragging,
                        onPressChange = ::onLeftPressChange,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        fillHeight = true,
                    )
                    DragButton(
                        dragLocked = dragLocked,
                        onClick = ::onDragToggle,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        verticalPadding = 10.dp,
                    )
                    RightButton(
                        onClick = ::onRightButtonClick,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        fillHeight = true,
                    )
                } else {
                    Row(
                        Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HoldButton(
                            label = "L",
                            active = leftDown || dragLocked || doubleTapDragging,
                            onPressChange = ::onLeftPressChange,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            fillHeight = true,
                        )
                        RightButton(
                            label = "R",
                            onClick = ::onRightButtonClick,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            fillHeight = true,
                        )
                    }
                    DragButton(
                        dragLocked = dragLocked,
                        onClick = ::onDragToggle,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        verticalPadding = 6.dp,
                    )
                }
            }
        }
    } else {
        Column(
            modifier.imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusAndSpeedCard(
                status = status,
                sensitivity = sensitivity,
                keyboardOpen = keyboardOpen,
                rotationLockedLandscape = rotationHighlighted,
                onToggleKeyboard = ::toggleKeyboard,
                onToggleRotation = ::toggleRotation,
                onSensitivityChange = app.trackpadPrefs::setSensitivity,
                onReconnect = client::reconnect,
            )

            padSurface(Modifier.weight(1f).fillMaxWidth())

            if (keyboardOpen) {
                keyboardSection()
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HoldButton(
                    label = "Left",
                    active = leftDown || dragLocked || doubleTapDragging,
                    onPressChange = ::onLeftPressChange,
                    modifier = Modifier.weight(1f),
                )
                DragButton(
                    dragLocked = dragLocked,
                    onClick = ::onDragToggle,
                    modifier = Modifier.widthIn(min = 84.dp),
                    shape = CircleShape,
                    verticalPadding = 14.dp,
                )
                RightButton(
                    onClick = ::onRightButtonClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun StatusAndSpeedCard(
    status: TrackpadStatus,
    sensitivity: Float,
    keyboardOpen: Boolean,
    rotationLockedLandscape: Boolean,
    onToggleKeyboard: () -> Unit,
    onToggleRotation: () -> Unit,
    onSensitivityChange: (Float) -> Unit,
    onReconnect: () -> Unit,
) {
    val (label, dot) = when (status) {
        TrackpadStatus.Connected -> "Connected" to OnlineDotColor
        TrackpadStatus.Connecting -> "Connecting..." to RynoColors.CosmicTeal
        TrackpadStatus.NotPaired -> "Not paired (Settings)" to RynoColors.NebulaMist
        TrackpadStatus.AuthFailed -> "Token rejected — re-pair in Settings" to RynoColors.ErrorRed
        TrackpadStatus.Disconnected -> "Disconnected" to RynoColors.ErrorRed
        TrackpadStatus.RemoteOff -> "Remote is switched off on the PC" to RynoColors.ErrorRed
        TrackpadStatus.IdleClosed -> "Closed after 2 h idle — tap to reconnect" to RynoColors.NebulaMist
    }
    DuskCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(8.dp)) { drawCircle(dot) }
                Spacer(Modifier.width(8.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    color = RynoColors.StarlightWhite,
                    modifier = Modifier.weight(1f),
                )
                if (status == TrackpadStatus.Disconnected || status == TrackpadStatus.IdleClosed || status == TrackpadStatus.RemoteOff) {
                    TextButton(
                        onClick = onReconnect,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 28.dp),
                    ) { Text("Reconnect") }
                }
                IconButton(
                    onClick = onToggleKeyboard,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = if (keyboardOpen) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard,
                        contentDescription = if (keyboardOpen) "Hide keyboard" else "Show keyboard",
                        tint = if (keyboardOpen) RynoColors.NeonGreen else RynoColors.StarlightWhite,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onToggleRotation,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ScreenRotation,
                        contentDescription = "Rotate trackpad",
                        tint = if (rotationLockedLandscape) RynoColors.NeonGreen else RynoColors.StarlightWhite,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            if (!keyboardOpen) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Speed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 10.dp),
                    )
                    Slider(
                        value = sensitivity,
                        onValueChange = onSensitivityChange,
                        valueRange = TrackpadPrefs.MIN_SENSITIVITY..TrackpadPrefs.MAX_SENSITIVITY,
                        colors = SliderDefaults.colors(
                            thumbColor = RynoColors.NeonGreen,
                            activeTrackColor = RynoColors.NeonGreen,
                            inactiveTrackColor = RynoColors.ElevatedNavy,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${"%.1f".format(sensitivity)}x",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LandscapeControlCard(
    status: TrackpadStatus,
    sensitivity: Float,
    keyboardOpen: Boolean,
    rotationLockedLandscape: Boolean,
    onBack: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onToggleRotation: () -> Unit,
    onSensitivityChange: (Float) -> Unit,
    onReconnect: () -> Unit,
) {
    val dot = when (status) {
        TrackpadStatus.Connected -> OnlineDotColor
        TrackpadStatus.Connecting -> RynoColors.CosmicTeal
        TrackpadStatus.NotPaired -> RynoColors.NebulaMist
        TrackpadStatus.AuthFailed, TrackpadStatus.Disconnected, TrackpadStatus.RemoteOff -> RynoColors.ErrorRed
        TrackpadStatus.IdleClosed -> RynoColors.NebulaMist
    }
    DuskCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(
            Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = RynoColors.StarlightWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(4.dp))
                Canvas(Modifier.size(8.dp)) { drawCircle(dot) }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onToggleKeyboard, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = if (keyboardOpen) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard,
                        contentDescription = if (keyboardOpen) "Hide keyboard" else "Show keyboard",
                        tint = if (keyboardOpen) RynoColors.NeonGreen else RynoColors.StarlightWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onToggleRotation, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Filled.ScreenRotation,
                        contentDescription = "Rotate trackpad",
                        tint = if (rotationLockedLandscape) RynoColors.NeonGreen else RynoColors.StarlightWhite,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            if (status == TrackpadStatus.Disconnected || status == TrackpadStatus.IdleClosed || status == TrackpadStatus.RemoteOff) {
                TextButton(
                    onClick = onReconnect,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 24.dp),
                ) { Text("Reconnect", style = MaterialTheme.typography.labelSmall) }
            }
            if (!keyboardOpen) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${"%.1f".format(sensitivity)}x",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    Slider(
                        value = sensitivity,
                        onValueChange = onSensitivityChange,
                        valueRange = TrackpadPrefs.MIN_SENSITIVITY..TrackpadPrefs.MAX_SENSITIVITY,
                        colors = SliderDefaults.colors(
                            thumbColor = RynoColors.NeonGreen,
                            activeTrackColor = RynoColors.NeonGreen,
                            inactiveTrackColor = RynoColors.ElevatedNavy,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DragButton(
    dragLocked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    verticalPadding: Dp = 14.dp,
) {
    DuskClickableCard(
        onClick = onClick,
        modifier = modifier,
        shape = shape,
        containerColor = if (dragLocked) {
            RynoColors.TonalEmerald.copy(alpha = 0.92f)
        } else {
            RynoColors.DeepNavy.copy(alpha = 0.80f)
        },
        borderColor = if (dragLocked) {
            RynoColors.NeonGreen.copy(alpha = 0.8f)
        } else {
            RynoColors.HairlineTeal
        },
    ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = verticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Drag",
                style = MaterialTheme.typography.labelLarge,
                color = if (dragLocked) RynoColors.NeonGreen else RynoColors.StarlightWhite,
            )
        }
    }
}

@Composable
private fun RightButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Right",
    fillHeight: Boolean = false,
) {
    DuskClickableCard(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
    ) {
        Box(
            if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth().padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

private val MOD_KEYS = listOf("Ctrl" to "ctrl", "Alt" to "alt", "Shift" to "shift", "Win" to "win")
private val SPECIAL_KEYS = listOf(
    "Esc" to "escape",
    "Tab" to "tab",
    "Start" to "win",
    "←" to "left",
    "↑" to "up",
    "↓" to "down",
    "→" to "right",
    "Del" to "delete",
    "Home" to "home",
    "End" to "end",
    "PgUp" to "pageup",
    "PgDn" to "pagedown",
)

@Composable
private fun KeyboardDock(
    fieldValue: TextFieldValue,
    focusRequester: FocusRequester,
    activeMods: Set<String>,
    onToggleMod: (String) -> Unit,
    onValueChange: (TextFieldValue) -> Unit,
    onEnterAction: () -> Unit,
    onBackspaceClick: () -> Unit,
    onSpecialKey: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DuskCard(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                containerColor = RynoColors.DeepNavy.copy(alpha = 0.88f),
                borderColor = RynoColors.CosmicTeal.copy(alpha = 0.55f),
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (fieldValue.text == KeyboardLiveDiff.SENTINEL) {
                        Text(
                            "Type on PC...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                    BasicTextField(
                        value = fieldValue,
                        onValueChange = onValueChange,
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = RynoColors.StarlightWhite),
                        cursorBrush = SolidColor(RynoColors.NeonGreen),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onEnterAction() }),
                    )
                }
            }
            DuskClickableCard(
                onClick = onBackspaceClick,
                shape = RoundedCornerShape(12.dp),
            ) {
                Box(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                        contentDescription = "Backspace",
                        tint = RynoColors.StarlightWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            DuskClickableCard(
                onClick = onEnterAction,
                shape = RoundedCornerShape(12.dp),
            ) {
                Box(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardReturn,
                        contentDescription = "Enter",
                        tint = RynoColors.NeonGreen,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MOD_KEYS.forEach { (label, mod) ->
                KeyChip(
                    label = label,
                    active = mod in activeMods,
                    onClick = { onToggleMod(mod) },
                )
            }
            SPECIAL_KEYS.forEach { (label, key) ->
                KeyChip(
                    label = label,
                    active = false,
                    onClick = { onSpecialKey(key) },
                )
            }
        }
    }
}

@Composable
private fun KeyChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    DuskClickableCard(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        containerColor = if (active) {
            RynoColors.TonalEmerald.copy(alpha = 0.92f)
        } else {
            RynoColors.DeepNavy.copy(alpha = 0.80f)
        },
        borderColor = if (active) RynoColors.NeonGreen.copy(alpha = 0.8f) else RynoColors.HairlineTeal,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) RynoColors.NeonGreen else RynoColors.StarlightWhite,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun TrackpadSurface(
    modifier: Modifier = Modifier,
    dragHighlight: Boolean,
    onMove: (Float, Float) -> Unit,
    onScroll: (Float, Float) -> Unit,
    onScrollTick: () -> Unit,
    onLeftClick: () -> Unit,
    onLeftDown: () -> Unit,
    onLeftUp: () -> Unit,
    onDoubleTapDragChange: (Boolean) -> Unit,
    onRightClick: (fromHold: Boolean) -> Unit,
) {
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val density = LocalDensity.current.density
    val doubleTapSlopPx = 48f * density
    val flingScope = rememberCoroutineScope()
    var flingJob by remember { mutableStateOf<Job?>(null) }
    var touchPoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var rightClickFlash by remember { mutableStateOf<Offset?>(null) }

    DisposableEffect(Unit) {
        onDispose { flingJob?.cancel() }
    }

    LaunchedEffect(rightClickFlash) {
        if (rightClickFlash != null) {
            delay(260L)
            rightClickFlash = null
        }
    }

    DuskCard(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        containerColor = RynoColors.DeepNavy.copy(alpha = 0.78f),
        borderColor = if (dragHighlight) {
            RynoColors.NeonGreen.copy(alpha = 0.75f)
        } else {
            RynoColors.CosmicTeal.copy(alpha = 0.35f)
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(touchSlop, density) {
                    var lastTapUpTime = 0L
                    var lastTapPos = Offset.Zero
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        // Touching the pad immediately catches/stops a coasting scroll.
                        flingJob?.cancel()
                        flingJob = null

                        val downTime = SystemClock.uptimeMillis()
                        val doubleTapDrag = (downTime - lastTapUpTime) <= DOUBLE_TAP_WINDOW_MS &&
                            (firstDown.position - lastTapPos).getDistance() <= doubleTapSlopPx
                        if (doubleTapDrag) {
                            lastTapUpTime = 0L
                            onDoubleTapDragChange(true)
                            onLeftDown()
                        }

                        var maxPointers = 1
                        var totalMove1 = 0f
                        var totalScroll2 = 0f
                        var scrollTickDistDp = 0f
                        var lastScrollTickMs = 0L
                        val scrollTracker = ScrollVelocityTracker()
                        var pendingFling: Pair<Float, Float>? = null
                        var wasTwoFinger = false
                        var moved = false
                        var scrolled = false
                        var holdTriggered = false
                        touchPoints = listOf(firstDown.position)

                        try {
                            while (true) {
                                val event = if (!holdTriggered && !moved && !doubleTapDrag && maxPointers == 1) {
                                    val remaining = (HOLD_RIGHT_CLICK_MS - (SystemClock.uptimeMillis() - downTime))
                                        .coerceAtLeast(1L)
                                    val timed = withTimeoutOrNull(remaining) {
                                        awaitPointerEvent(PointerEventPass.Main)
                                    }
                                    if (timed == null) {
                                        holdTriggered = true
                                        rightClickFlash = touchPoints.firstOrNull() ?: firstDown.position
                                        onRightClick(true)
                                        continue
                                    }
                                    timed
                                } else {
                                    awaitPointerEvent(PointerEventPass.Main)
                                }

                                val pressed = event.changes.filter { it.pressed }
                                touchPoints = pressed.map { it.position }
                                if (pressed.isEmpty()) {
                                    if (wasTwoFinger && scrolled && pendingFling == null) {
                                        val (vx, vy) = scrollTracker.velocityDpPerSec(SystemClock.uptimeMillis())
                                        pendingFling = ScrollFling.clampLaunchVelocity(vx, vy)
                                    }
                                    break
                                }

                                if (pressed.size > maxPointers) maxPointers = pressed.size
                                if (wasTwoFinger && pressed.size < 2) {
                                    if (scrolled && pendingFling == null) {
                                        val (vx, vy) = scrollTracker.velocityDpPerSec(SystemClock.uptimeMillis())
                                        pendingFling = ScrollFling.clampLaunchVelocity(vx, vy)
                                    }
                                    wasTwoFinger = false
                                }

                                if (holdTriggered) {
                                    event.changes.forEach { it.consume() }
                                    continue
                                }

                                if (pressed.size == 1 && maxPointers == 1) {
                                    val change = pressed[0]
                                    val delta = if (change.previousPressed) change.positionChange() else Offset.Zero
                                    if (doubleTapDrag) {
                                        if (delta != Offset.Zero) onMove(delta.x / density, delta.y / density)
                                    } else {
                                        totalMove1 += delta.getDistance()
                                        if (!moved && totalMove1 > touchSlop) moved = true
                                        if (moved && delta != Offset.Zero) onMove(delta.x / density, delta.y / density)
                                    }
                                    change.consume()
                                } else if (pressed.size >= 2) {
                                    wasTwoFinger = true
                                    var sumX = 0f
                                    var sumY = 0f
                                    var count = 0
                                    pressed.forEach { c ->
                                        if (c.previousPressed) {
                                            val d = c.positionChange()
                                            sumX += d.x
                                            sumY += d.y
                                            count++
                                        }
                                        c.consume()
                                    }
                                    if (count > 0) {
                                        val avg = Offset(sumX / count, sumY / count)
                                        totalScroll2 += avg.getDistance()
                                        if (!scrolled && totalScroll2 > touchSlop) scrolled = true
                                        if (scrolled && avg != Offset.Zero) {
                                            val dxDp = avg.x / density
                                            val dyDp = avg.y / density
                                            val nowTick = SystemClock.uptimeMillis()
                                            scrollTracker.add(nowTick, dxDp, dyDp)
                                            onScroll(dxDp, dyDp)
                                            scrollTickDistDp += Offset(dxDp, dyDp).getDistance()
                                            if (scrollTickDistDp >= SCROLL_TICK_STEP_DP &&
                                                nowTick - lastScrollTickMs >= SCROLL_TICK_MIN_INTERVAL_MS
                                            ) {
                                                scrollTickDistDp = (scrollTickDistDp - SCROLL_TICK_STEP_DP).coerceAtLeast(0f)
                                                lastScrollTickMs = nowTick
                                                onScrollTick()
                                            }
                                        }
                                    }
                                } else {
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } finally {
                            touchPoints = emptyList()
                            if (doubleTapDrag) {
                                onDoubleTapDragChange(false)
                                onLeftUp()
                            }
                        }

                        val nowUp = SystemClock.uptimeMillis()
                        val elapsed = nowUp - downTime
                        if (!holdTriggered && !doubleTapDrag) {
                            if (maxPointers == 1 && !moved && elapsed < TAP_MAX_MS) {
                                onLeftClick()
                                lastTapUpTime = nowUp
                                lastTapPos = firstDown.position
                            } else if (maxPointers >= 2 && !scrolled && elapsed < TWO_FINGER_TAP_MAX_MS) {
                                onRightClick(false)
                            } else if (scrolled) {
                                val launch = pendingFling
                                if (launch != null) {
                                    val (startVx, startVy) = launch
                                    flingJob = flingScope.launch {
                                        var curVx = startVx
                                        var curVy = startVy
                                        var tickDist = 0f
                                        var lastTick = SystemClock.uptimeMillis()
                                        while (isActive) {
                                            val step = ScrollFling.step(curVx, curVy, 0.016f)
                                            onScroll(step.dxDp, step.dyDp)
                                            tickDist += hypot(step.dxDp, step.dyDp)
                                            val now = SystemClock.uptimeMillis()
                                            if (tickDist >= SCROLL_TICK_STEP_DP &&
                                                now - lastTick >= SCROLL_TICK_MIN_INTERVAL_MS
                                            ) {
                                                tickDist = (tickDist - SCROLL_TICK_STEP_DP).coerceAtLeast(0f)
                                                lastTick = now
                                                onScrollTick()
                                            }
                                            curVx = step.nextVx
                                            curVy = step.nextVy
                                            if (step.done) break
                                            delay(16L)
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                touchPoints.forEach { pt ->
                    drawCircle(
                        color = RynoColors.CosmicTeal.copy(alpha = 0.28f),
                        radius = 28.dp.toPx(),
                        center = pt,
                    )
                    drawCircle(
                        color = RynoColors.NeonGreen.copy(alpha = 0.75f),
                        radius = 7.dp.toPx(),
                        center = pt,
                    )
                }
                rightClickFlash?.let { pt ->
                    drawCircle(
                        color = RynoColors.NeonGreen.copy(alpha = 0.85f),
                        radius = 36.dp.toPx(),
                        center = pt,
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }
            }
            Text(
                "Move  |  tap: left  |  2x tap+drag: select  |  hold: right  |  2-finger: scroll",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(14.dp),
            )
        }
    }
}

@Composable
private fun HoldButton(
    label: String,
    active: Boolean,
    onPressChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    fillHeight: Boolean = false,
) {
    DuskCard(
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false).consume()
                onPressChange(true)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        event.changes.forEach { it.consume() }
                        if (event.changes.none { it.pressed }) break
                    }
                } finally {
                    onPressChange(false)
                }
            }
        },
        shape = RoundedCornerShape(16.dp),
        containerColor = if (active) {
            RynoColors.TonalEmerald.copy(alpha = 0.90f)
        } else {
            RynoColors.DeepNavy.copy(alpha = 0.80f)
        },
        borderColor = if (active) RynoColors.NeonGreen.copy(alpha = 0.75f) else RynoColors.HairlineTeal,
    ) {
        Box(
            if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth().padding(vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (active) RynoColors.NeonGreen else RynoColors.StarlightWhite,
            )
        }
    }
}
