package com.parzival.binocucom.ui

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import com.parzival.binocucom.outbox.DropFiles
import com.parzival.binocucom.outbox.FakeOutboxDao
import com.parzival.binocucom.outbox.ImportResult
import com.parzival.binocucom.outbox.OutboxRepository
import com.parzival.binocucom.voice.AudioRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

private class FakeRecorder(private val files: DropFiles) : AudioRecorder {
    var canStart = true
    var tooShort = false
    var starts = 0
    var onLimit: () -> Unit = {}
    private var target: File? = null

    override fun start(maxBytes: Long, onLimit: () -> Unit): Boolean {
        if (!canStart) return false
        starts++
        this.onLimit = onLimit
        target = files.newStagingFile().apply { writeText("audio") }
        return true
    }

    override fun stop(): File? = target.takeUnless { tooShort }.also { target = null }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DraftRecordingTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val files by lazy { DropFiles(temp.root) }
    private val recorder by lazy { FakeRecorder(files) }
    private val model by lazy {
        DraftViewModel(
            { _, _ -> ImportResult.Failed("unused") },
            OutboxRepository(FakeOutboxDao(), files, {}),
            files,
            SavedStateHandle(),
            recorder,
        )
    }

    @Test
    fun recordingBlocksDropThenAttachesAVoiceFile() {
        model.setText("note")
        model.startRecording()
        assertNotNull(model.state.value.recordingSince)
        assertFalse(model.state.value.canDrop)
        model.startRecording() // a second tap does nothing
        assertEquals(1, recorder.starts)

        model.stopRecording()
        val file = model.state.value.files.single()
        assertTrue(file.voice)
        assertEquals("voice-note.m4a", file.name)
        assertTrue(model.state.value.canDrop)
        model.stopRecording() // stopping again adds nothing
        assertEquals(1, model.state.value.files.size)
    }

    @Test
    fun tooShortRecordingIsReportedNotAttached() {
        recorder.tooShort = true
        model.startRecording()
        model.stopRecording()
        assertTrue(model.state.value.files.isEmpty())
        assertTrue(model.state.value.isError)
        assertNull(model.state.value.recordingSince)
    }

    @Test
    fun microphoneThatWontStartIsReported() {
        recorder.canStart = false
        model.startRecording()
        assertNull(model.state.value.recordingSince)
        assertTrue(model.state.value.isError)
    }

    @Test
    fun hittingTheLimitKeepsTheRecording() {
        model.startRecording()
        recorder.onLimit()
        assertNull(model.state.value.recordingSince)
        assertEquals(1, model.state.value.files.size)
        assertTrue(model.state.value.message!!.startsWith("Stopped"))
    }
}
