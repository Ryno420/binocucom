package com.parzival.binocucom.handwrite

import org.junit.Assert.assertEquals
import org.junit.Test

class HandwriteTest {

    @Test
    fun appendRecognizedText_intoEmptyNote_trimsWhitespace() {
        assertEquals("fix tablet nav", appendRecognizedText("", "  fix tablet nav  "))
        assertEquals("fix tablet nav", appendRecognizedText("   ", "fix tablet nav"))
    }

    @Test
    fun appendRecognizedText_appendsWithSingleSpace() {
        assertEquals(
            "fix tablet nav and add write tab",
            appendRecognizedText("fix tablet nav", "and add write tab"),
        )
    }

    @Test
    fun appendRecognizedText_respectsTrailingNewlineOrSpace() {
        assertEquals("line one\nline two", appendRecognizedText("line one\n", "line two"))
        assertEquals("hello world", appendRecognizedText("hello ", "world"))
    }

    @Test
    fun appendRecognizedText_blankRecognitionLeavesExistingUnchanged() {
        assertEquals("keep me", appendRecognizedText("keep me", "   "))
    }
}
