package com.parzival.binocucom.ui

import androidx.compose.ui.unit.dp

/** How the app is laid out, decided by how much room its window has. */
enum class LayoutMode {
    /** Phones, either way up: bottom bar, one column, full screens on top. */
    Compact,

    /** Tablet portrait: navigation rail, one centered column. */
    Medium,

    /** Tablet landscape: navigation rail and two panes, list on the left. */
    Expanded,
}

/**
 * Goes by the window's size in dp, not the device, so split screen follows along. The height floor keeps
 * a phone turned sideways (wide, but only about 410 dp tall) on the phone layout.
 */
fun layoutModeFor(widthDp: Int, heightDp: Int): LayoutMode = when {
    widthDp < 600 || heightDp < 480 -> LayoutMode.Compact
    widthDp < 840 -> LayoutMode.Medium
    else -> LayoutMode.Expanded
}

/** The widest a single column of text and forms gets on a tablet. */
val ColumnMaxWidth = 720.dp

/** The widest the two columns of Settings get. */
val TwoColumnMaxWidth = 1120.dp
