package com.parzival.binocucom.ui

import com.parzival.binocucom.data.db.OutboxEntity
import com.parzival.binocucom.data.db.OutboxState
import org.junit.Assert.assertEquals
import org.junit.Test

class DropLinesTest {
    private fun drop(text: String, attachments: String = "[]") = OutboxEntity(
        id = "a",
        projectId = "general",
        projectName = "General",
        created = "2026-11-30T00:00:00-05:00",
        createdMillis = 0,
        type = "note",
        tags = "",
        text = text,
        attachments = attachments,
        state = OutboxState.SENT,
        error = null,
        serverFile = null,
    )

    private val twoFiles = """[{"stored":"0","name":"shot.png"},{"stored":"1","name":"voice-note.m4a","voice":true}]"""

    @Test
    fun listRowShowsTheFirstLineWithWords() {
        assertEquals("Mini-player clips", firstLine(drop("\n  Mini-player clips  \nafter rotating", twoFiles)))
    }

    @Test
    fun listRowFallsBackToFileNames() {
        assertEquals("shot.png, voice-note.m4a", firstLine(drop("", twoFiles)))
        assertEquals("", firstLine(drop("", "not json")))
    }
}
