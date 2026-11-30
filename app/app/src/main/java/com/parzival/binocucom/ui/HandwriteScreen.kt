package com.parzival.binocucom.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parzival.binocucom.data.db.ProjectEntity
import com.parzival.binocucom.handwrite.InkModelState
import com.parzival.binocucom.handwrite.InkPoint
import com.parzival.binocucom.handwrite.InkStroke
import com.parzival.binocucom.handwrite.OfflineInkRecognizer
import com.parzival.binocucom.handwrite.appendRecognizedText
import com.parzival.binocucom.sound.FeedbackCue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Kindle Scribe-style paper templates for the handwriting pad. */
private enum class PaperTemplate(val label: String) {
    Ruled("Ruled"),
    DotGrid("Dots"),
    Blank("Blank"),
}

/** Warm e-ink paper & graphite ink palette (plus dark e-ink for night use). */
private object KindlePalette {
    val PaperBg = Color(0xFFF4EFE6)
    val PaperChrome = Color(0xFFEBE4D7)
    val PaperBorder = Color(0xFFD6CEC0)
    val PaperRule = Color(0xFFD8D0C2)
    val PaperMargin = Color(0xFFE3C8C2)
    val GraphiteInk = Color(0xFF1E1E1E)
    val ActiveInk = Color(0xFF2B2B2B)
    val PaperMuted = Color(0xFF666057)

    val DarkBg = Color(0xFF141618)
    val DarkChrome = Color(0xFF1C1F22)
    val DarkBorder = Color(0xFF2E3338)
    val DarkRule = Color(0xFF262B30)
    val DarkInk = Color(0xFFEAE6DF)
    val DarkMuted = Color(0xFF9A958C)
}

/**
 * Tablet handwriting tab: Kindle Scribe-inspired e-ink notebook pad backed by offline ML Kit
 * Digital Ink Recognition, paired with a clean note panel to drop straight to an AI inbox.
 */
@Composable
fun HandwriteScreen(
    state: UiState,
    draft: DraftState,
    draftViewModel: DraftViewModel,
    onSelectProject: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    twoPane: Boolean = false,
) {
    val feedback = LocalFeedback.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val recognizer = remember { OfflineInkRecognizer("en-US") }
    DisposableEffect(recognizer) {
        onDispose { recognizer.close() }
    }

    var modelState by remember { mutableStateOf<InkModelState>(InkModelState.Checking) }
    var modelAttempt by remember { mutableStateOf(0) }
    var stylusOnly by rememberSaveable { mutableStateOf(false) }
    var paperMode by rememberSaveable { mutableStateOf(true) }
    var template by rememberSaveable { mutableStateOf(PaperTemplate.Ruled) }

    val strokes = remember { mutableStateListOf<InkStroke>() }
    val activePoints = remember { mutableStateListOf<InkPoint>() }
    var livePreview by remember { mutableStateOf("") }
    var recognizing by remember { mutableStateOf(false) }
    var statusError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(modelAttempt) {
        modelState = InkModelState.Checking
        val result = recognizer.ensureModelDownloaded {
            modelState = InkModelState.Downloading
        }
        modelState = result.fold(
            onSuccess = { InkModelState.Ready },
            onFailure = {
                InkModelState.Error(it.message ?: "Couldn't download the English handwriting model.")
            },
        )
    }

    // Live preview shortly after the pen lifts so the user can verify what ML Kit reads.
    LaunchedEffect(strokes.size, modelState) {
        if (strokes.isEmpty() || modelState != InkModelState.Ready) {
            livePreview = ""
            return@LaunchedEffect
        }
        delay(650)
        recognizing = true
        val snapshot = strokes.toList()
        val result = recognizer.recognize(snapshot)
        recognizing = false
        result.onSuccess { text ->
            livePreview = text
            statusError = null
        }.onFailure { err ->
            statusError = err.message ?: "Recognition failed."
        }
    }

    fun commitHandwriting() {
        if (strokes.isEmpty() || modelState != InkModelState.Ready) return
        val existingPreview = livePreview.trim()
        if (existingPreview.isNotEmpty()) {
            draftViewModel.setText(appendRecognizedText(draft.text, existingPreview))
            strokes.clear()
            livePreview = ""
            statusError = null
            feedback?.play(FeedbackCue.Tap, view)
            return
        }
        scope.launch {
            recognizing = true
            val result = recognizer.recognize(strokes.toList())
            recognizing = false
            result.onSuccess { text ->
                if (text.isNotEmpty()) {
                    draftViewModel.setText(appendRecognizedText(draft.text, text))
                    strokes.clear()
                    livePreview = ""
                    statusError = null
                    feedback?.play(FeedbackCue.Tap, view)
                }
            }.onFailure { err ->
                statusError = err.message ?: "Couldn't recognize handwriting."
                feedback?.play(FeedbackCue.Error, view)
            }
        }
    }

    val canvasPane: @Composable (Modifier) -> Unit = { paneMod ->
        KindleNotebookSheet(
            modelState = modelState,
            onRetryModel = { modelAttempt++ },
            paperMode = paperMode,
            onTogglePaperMode = {
                feedback?.play(FeedbackCue.Tap, view)
                paperMode = !paperMode
            },
            template = template,
            onCycleTemplate = {
                feedback?.play(FeedbackCue.Tap, view)
                val all = PaperTemplate.entries
                template = all[(all.indexOf(template) + 1) % all.size]
            },
            stylusOnly = stylusOnly,
            onToggleStylusOnly = {
                feedback?.play(FeedbackCue.Tap, view)
                stylusOnly = !stylusOnly
            },
            strokes = strokes,
            activePoints = activePoints,
            livePreview = livePreview,
            recognizing = recognizing,
            statusError = statusError,
            onUndo = {
                if (strokes.isNotEmpty()) {
                    strokes.removeAt(strokes.lastIndex)
                    feedback?.play(FeedbackCue.Tap, view)
                }
            },
            onClear = {
                strokes.clear()
                activePoints.clear()
                livePreview = ""
                statusError = null
                feedback?.play(FeedbackCue.Tap, view)
            },
            onAddToNote = ::commitHandwriting,
            modifier = paneMod,
        )
    }

    val notePane: @Composable (Modifier) -> Unit = { paneMod ->
        HandwriteNotePanel(
            state = state,
            draft = draft,
            draftViewModel = draftViewModel,
            onSelectProject = onSelectProject,
            onOpenSettings = onOpenSettings,
            hasPendingInk = strokes.isNotEmpty() && modelState == InkModelState.Ready,
            onCommitInkAndDrop = { project ->
                if (strokes.isNotEmpty() && modelState == InkModelState.Ready) {
                    scope.launch {
                        recognizing = true
                        val result = recognizer.recognize(strokes.toList())
                        recognizing = false
                        result.onSuccess { text ->
                            if (text.isNotEmpty()) {
                                draftViewModel.setText(appendRecognizedText(draft.text, text))
                            }
                            strokes.clear()
                            livePreview = ""
                            draftViewModel.submit(project) {
                                feedback?.play(FeedbackCue.Saved, view)
                            }
                        }.onFailure { err ->
                            statusError = err.message ?: "Couldn't recognize handwriting."
                            feedback?.play(FeedbackCue.Error, view)
                        }
                    }
                } else {
                    draftViewModel.submit(project) {
                        feedback?.play(FeedbackCue.Saved, view)
                    }
                }
            },
            modifier = paneMod,
        )
    }

    if (twoPane) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            canvasPane(Modifier.weight(1.45f).fillMaxHeight())
            notePane(Modifier.weight(0.95f).fillMaxHeight())
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            canvasPane(Modifier.fillMaxWidth().weight(1f))
            notePane(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun KindleNotebookSheet(
    modelState: InkModelState,
    onRetryModel: () -> Unit,
    paperMode: Boolean,
    onTogglePaperMode: () -> Unit,
    template: PaperTemplate,
    onCycleTemplate: () -> Unit,
    stylusOnly: Boolean,
    onToggleStylusOnly: () -> Unit,
    strokes: MutableList<InkStroke>,
    activePoints: MutableList<InkPoint>,
    livePreview: String,
    recognizing: Boolean,
    statusError: String?,
    onUndo: () -> Unit,
    onClear: () -> Unit,
    onAddToNote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetBg = if (paperMode) KindlePalette.PaperBg else KindlePalette.DarkBg
    val chromeBg = if (paperMode) KindlePalette.PaperChrome else KindlePalette.DarkChrome
    val borderCol = if (paperMode) KindlePalette.PaperBorder else KindlePalette.DarkBorder
    val inkCol = if (paperMode) KindlePalette.GraphiteInk else KindlePalette.DarkInk
    val activeInkCol = if (paperMode) KindlePalette.ActiveInk else KindlePalette.DarkInk
    val mutedCol = if (paperMode) KindlePalette.PaperMuted else KindlePalette.DarkMuted
    val ruleCol = if (paperMode) KindlePalette.PaperRule else KindlePalette.DarkRule

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = sheetBg,
        contentColor = inkCol,
        border = BorderStroke(1.dp, borderCol),
        shadowElevation = 2.dp,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimalist Kindle Scribe top toolbar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    Icons.Filled.Draw,
                    contentDescription = null,
                    tint = inkCol,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Notebook",
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                    color = inkCol,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                // Template switcher: Ruled -> Dots -> Blank
                TextButton(
                    onClick = onCycleTemplate,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(
                        when (template) {
                            PaperTemplate.Ruled -> Icons.AutoMirrored.Filled.FormatAlignLeft
                            PaperTemplate.DotGrid -> Icons.Filled.GridOn
                            PaperTemplate.Blank -> Icons.Filled.CropSquare
                        },
                        contentDescription = "Page template",
                        tint = inkCol,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        template.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = inkCol,
                    )
                }

                // S Pen palm rejection chip
                FilterChip(
                    selected = stylusOnly,
                    onClick = onToggleStylusOnly,
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.Transparent,
                        labelColor = mutedCol,
                        selectedContainerColor = inkCol,
                        selectedLabelColor = sheetBg,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = stylusOnly,
                        borderColor = borderCol,
                    ),
                    label = { Text("S Pen", style = MaterialTheme.typography.labelMedium) },
                )

                // Warm Paper / Dark E-Ink toggle
                IconButton(onClick = onTogglePaperMode) {
                    Icon(
                        if (paperMode) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                        contentDescription = if (paperMode) "Switch to dark e-ink" else "Switch to warm paper",
                        tint = inkCol,
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(onClick = onUndo, enabled = strokes.isNotEmpty()) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Undo stroke",
                        tint = if (strokes.isNotEmpty()) inkCol else mutedCol.copy(alpha = 0.4f),
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onClear, enabled = strokes.isNotEmpty() || activePoints.isNotEmpty()) {
                    Icon(
                        Icons.Filled.ClearAll,
                        contentDescription = "Clear page",
                        tint = if (strokes.isNotEmpty() || activePoints.isNotEmpty()) inkCol else mutedCol.copy(alpha = 0.4f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            HorizontalDivider(color = borderCol)

            // Model download status bar (only visible while downloading/checking/errored)
            when (modelState) {
                InkModelState.Checking, InkModelState.Downloading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(chromeBg.copy(alpha = 0.6f))
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = inkCol,
                        )
                        Text(
                            if (modelState == InkModelState.Downloading) {
                                "Downloading offline English handwriting model..."
                            } else {
                                "Preparing offline handwriting model..."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedCol,
                        )
                    }
                    HorizontalDivider(color = borderCol)
                }
                is InkModelState.Error -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(chromeBg)
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            modelState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRetryModel) { Text("Retry") }
                    }
                    HorizontalDivider(color = borderCol)
                }
                InkModelState.Ready -> Unit
            }

            // Full-bleed e-ink paper writing surface
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(0.dp))
                    .background(sheetBg)
                    .pointerInput(stylusOnly) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (stylusOnly && down.type != PointerType.Stylus && down.type != PointerType.Eraser) {
                                return@awaitEachGesture
                            }
                            down.consume()
                            activePoints.clear()
                            activePoints.add(
                                InkPoint(down.position.x, down.position.y, SystemClock.uptimeMillis()),
                            )
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                change.consume()
                                activePoints.add(
                                    InkPoint(
                                        change.position.x,
                                        change.position.y,
                                        SystemClock.uptimeMillis(),
                                    ),
                                )
                            }
                            if (activePoints.isNotEmpty()) {
                                strokes.add(InkStroke(activePoints.toList()))
                                activePoints.clear()
                            }
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    when (template) {
                        PaperTemplate.Ruled -> {
                            val lineSpacing = 44.dp.toPx()
                            var y = lineSpacing
                            while (y < size.height) {
                                drawLine(
                                    color = ruleCol,
                                    start = Offset(20.dp.toPx(), y),
                                    end = Offset(size.width - 20.dp.toPx(), y),
                                    strokeWidth = 1.dp.toPx(),
                                )
                                y += lineSpacing
                            }
                            if (paperMode) {
                                val marginX = 52.dp.toPx()
                                drawLine(
                                    color = KindlePalette.PaperMargin,
                                    start = Offset(marginX, 0f),
                                    end = Offset(marginX, size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            }
                        }
                        PaperTemplate.DotGrid -> {
                            val step = 28.dp.toPx()
                            val dotRadius = 1.25.dp.toPx()
                            var y = step
                            while (y < size.height) {
                                var x = step
                                while (x < size.width) {
                                    drawCircle(
                                        color = ruleCol,
                                        radius = dotRadius,
                                        center = Offset(x, y),
                                    )
                                    x += step
                                }
                                y += step
                            }
                        }
                        PaperTemplate.Blank -> Unit
                    }

                    val strokeStyle = Stroke(
                        width = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )

                    fun drawInk(points: List<InkPoint>, color: Color) {
                        if (points.isEmpty()) return
                        if (points.size == 1) {
                            drawCircle(
                                color = color,
                                radius = 1.6.dp.toPx(),
                                center = Offset(points[0].x, points[0].y),
                            )
                            return
                        }
                        val path = Path().apply {
                            moveTo(points[0].x, points[0].y)
                            for (i in 1 until points.size) {
                                val prev = points[i - 1]
                                val curr = points[i]
                                quadraticTo(
                                    prev.x,
                                    prev.y,
                                    (prev.x + curr.x) / 2f,
                                    (prev.y + curr.y) / 2f,
                                )
                            }
                            lineTo(points.last().x, points.last().y)
                        }
                        drawPath(path = path, color = color, style = strokeStyle)
                    }

                    strokes.forEach { drawInk(it.points, inkCol) }
                    if (activePoints.isNotEmpty()) {
                        drawInk(activePoints, activeInkCol)
                    }
                }

                if (strokes.isEmpty() && activePoints.isEmpty()) {
                    Text(
                        if (stylusOnly) "Write with your S Pen..." else "Write naturally with your S Pen or finger...",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                        color = mutedCol.copy(alpha = 0.65f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(20.dp),
                    )
                }
            }

            HorizontalDivider(color = borderCol)

            // Clean Kindle footer bar: serif live transcript + monochrome Add button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeBg)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    when {
                        statusError != null -> Text(
                            statusError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        recognizing -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = inkCol,
                            )
                            Text(
                                "Reading...",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Serif),
                                color = mutedCol,
                            )
                        }
                        livePreview.isNotEmpty() -> Text(
                            livePreview,
                            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif),
                            color = inkCol,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        else -> Text(
                            if (modelState == InkModelState.Ready) "Offline English · Ready" else "Waiting for model...",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Serif),
                            color = mutedCol,
                        )
                    }
                }
                Button(
                    onClick = onAddToNote,
                    enabled = strokes.isNotEmpty() && modelState == InkModelState.Ready && !recognizing,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = inkCol,
                        contentColor = sheetBg,
                        disabledContainerColor = borderCol,
                        disabledContentColor = mutedCol,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Add to note")
                }
            }
        }
    }
}

@Composable
private fun HandwriteNotePanel(
    state: UiState,
    draft: DraftState,
    draftViewModel: DraftViewModel,
    onSelectProject: (String) -> Unit,
    onOpenSettings: () -> Unit,
    hasPendingInk: Boolean,
    onCommitInkAndDrop: (ProjectEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = state.projects.firstOrNull { it.id == state.selectedProjectId }
    val canSend = selected != null && !draft.saving && (draft.text.isNotBlank() || hasPendingInk)

    DuskCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Note to AI inbox",
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                )
                if (draft.text.isNotBlank()) {
                    TextButton(
                        onClick = { draftViewModel.setText("") },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Clear")
                    }
                }
            }

            if (state.projects.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Pair with your PC to pick a project.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = onOpenSettings, shape = CircleShape) {
                        Text("Settings")
                    }
                }
            } else {
                ProjectPills(
                    projects = state.projects,
                    selectedId = state.selectedProjectId,
                    onSelect = onSelectProject,
                )
            }

            TagChips(
                selected = draft.tags,
                onToggle = draftViewModel::toggleTag,
            )

            OutlinedTextField(
                value = draft.text,
                onValueChange = draftViewModel::setText,
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 8,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif),
                label = { Text("Recognized text") },
                placeholder = { Text("Handwritten text lands here. Edit if needed, then drop.") },
                shape = RoundedCornerShape(12.dp),
            )

            DraftMessage(draft)

            Button(
                onClick = { selected?.let(onCommitInkAndDrop) },
                enabled = canSend,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = CircleShape,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        draft.saving -> "Dropping..."
                        selected != null -> "Drop to ${selected.name}"
                        else -> "Pick a project"
                    },
                )
            }
        }
    }
}
