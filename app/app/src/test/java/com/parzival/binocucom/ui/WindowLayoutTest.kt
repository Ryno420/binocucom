package com.parzival.binocucom.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WindowLayoutTest {
    @Test
    fun phonesStayCompactEitherWayUp() {
        assertEquals(LayoutMode.Compact, layoutModeFor(412, 915))
        assertEquals(LayoutMode.Compact, layoutModeFor(915, 412))
    }

    @Test
    fun tabletPortraitIsMediumAndLandscapeIsExpanded() {
        assertEquals(LayoutMode.Medium, layoutModeFor(800, 1280))
        assertEquals(LayoutMode.Expanded, layoutModeFor(1280, 800))
    }

    @Test
    fun mediumStartsAt600Wide() {
        assertEquals(LayoutMode.Compact, layoutModeFor(599, 900))
        assertEquals(LayoutMode.Medium, layoutModeFor(600, 900))
    }

    @Test
    fun expandedStartsAt840Wide() {
        assertEquals(LayoutMode.Medium, layoutModeFor(839, 900))
        assertEquals(LayoutMode.Expanded, layoutModeFor(840, 900))
    }

    @Test
    fun anythingUnder480TallIsCompact() {
        assertEquals(LayoutMode.Compact, layoutModeFor(700, 479))
        assertEquals(LayoutMode.Medium, layoutModeFor(700, 480))
        assertEquals(LayoutMode.Compact, layoutModeFor(1280, 479))
        assertEquals(LayoutMode.Expanded, layoutModeFor(1280, 480))
    }
}
