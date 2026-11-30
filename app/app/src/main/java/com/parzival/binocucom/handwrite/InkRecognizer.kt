package com.parzival.binocucom.handwrite

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A single sampled stylus or finger point on the handwriting pad. */
data class InkPoint(val x: Float, val y: Float, val t: Long)

/** One continuous pen-down to pen-up stroke. */
data class InkStroke(val points: List<InkPoint>)

/** Readiness of the on-device English handwriting model. */
sealed interface InkModelState {
    data object Checking : InkModelState
    data object Downloading : InkModelState
    data object Ready : InkModelState
    data class Error(val message: String) : InkModelState
}

/**
 * Joins newly recognized handwriting onto the existing note text cleanly, preserving paragraph
 * breaks and avoiding doubled spaces.
 */
fun appendRecognizedText(existing: String, recognized: String): String {
    val clean = recognized.trim()
    if (clean.isEmpty()) return existing
    if (existing.isBlank()) return clean
    val separator = when {
        existing.endsWith("\n") || existing.endsWith(" ") -> ""
        else -> " "
    }
    return existing + separator + clean
}

/**
 * On-device ML Kit Digital Ink recognizer for English handwriting ("en-US").
 * Downloads the ~20 MB model once and runs completely offline after that.
 */
class OfflineInkRecognizer(languageTag: String = "en-US") : AutoCloseable {
    private val model: DigitalInkRecognitionModel
    private val recognizer: DigitalInkRecognizer
    private val modelManager: RemoteModelManager = RemoteModelManager.getInstance()

    init {
        val identifier = DigitalInkRecognitionModelIdentifier.fromLanguageTag(languageTag)
            ?: error("Unsupported handwriting language tag: $languageTag")
        model = DigitalInkRecognitionModel.builder(identifier).build()
        recognizer = DigitalInkRecognition.getClient(
            DigitalInkRecognizerOptions.builder(model).build(),
        )
    }

    /** Ensures the offline handwriting model is downloaded on this device. */
    suspend fun ensureModelDownloaded(onDownloading: () -> Unit = {}): Result<Unit> = runCatching {
        val downloaded = modelManager.isModelDownloaded(model).await()
        if (!downloaded) {
            onDownloading()
            modelManager.download(model, DownloadConditions.Builder().build()).await()
        }
    }

    /** Recognizes the current strokes on-device and returns the top text candidate. */
    suspend fun recognize(strokes: List<InkStroke>): Result<String> = runCatching {
        if (strokes.isEmpty()) return@runCatching ""
        val inkBuilder = Ink.builder()
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            val strokeBuilder = Ink.Stroke.builder()
            for (pt in stroke.points) {
                strokeBuilder.addPoint(Ink.Point.create(pt.x, pt.y, pt.t))
            }
            inkBuilder.addStroke(strokeBuilder.build())
        }
        val result = recognizer.recognize(inkBuilder.build()).await()
        result.candidates.firstOrNull()?.text?.trim().orEmpty()
    }

    override fun close() {
        recognizer.close()
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { e ->
        if (cont.isActive) cont.resumeWithException(e)
    }
    addOnCanceledListener {
        cont.cancel()
    }
}
