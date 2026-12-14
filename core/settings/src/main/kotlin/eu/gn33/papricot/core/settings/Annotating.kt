// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The tools that annotate, by the [key] the settings keep their styles under: those that draw on pages in annotate mode
 * (docs/adr/0038-annotate-mode.md), and those that mark text (docs/adr/0039-text-markup.md), whose lines MuPDF draws as
 * wide as the text is high, so they have no width of their own ([hasWidth]).
 */
enum class AnnotatingTool(val key: String, val shipped: ToolStyle, val hasWidth: Boolean = false) {
    Pen("pen", ToolStyle(color = 0x1565C0, width = 2f, opacity = 1f), hasWidth = true),
    Highlighter("highlighter", ToolStyle(color = 0xFFEB3B, width = 12f, opacity = 0.5f), hasWidth = true),
    TextHighlight("text-highlight", ToolStyle(color = 0xFFEB3B, width = 1f, opacity = 1f)),
    Underline("underline", ToolStyle(color = 0x1565C0, width = 1f, opacity = 1f)),
    StrikeOut("strikeout", ToolStyle(color = 0xD32F2F, width = 1f, opacity = 1f)),
    Squiggly("squiggly", ToolStyle(color = 0x43A047, width = 1f, opacity = 1f)),
    ;

    /** Whether this tool marks text rather than drawing. */
    val marksText: Boolean get() = !hasWidth
}

/** How a tool draws: in [color], opaque RGB (`0xRRGGBB`), lines [width] points wide, with [opacity] above 0 and at most 1. */
data class ToolStyle(val color: Int, val width: Float, val opacity: Float) {
    init {
        require(color in 0..RGB_MAX) { "Color must be 0xRRGGBB: $color" }
        require(width.isFinite() && width > 0f) { "Width must be positive: $width" }
        require(opacity > 0f && opacity <= 1f) { "Opacity must be in (0, 1]: $opacity" }
    }

    private companion object {
        const val RGB_MAX = 0xFFFFFF
    }
}

/**
 * How the reader annotates: with a stylus only ([stylusOnly], fingers then scroll and zoom), under which [author] name
 * (blank for none, never taken from an account), how each tool draws ([styles], by tool; a tool missing there draws
 * as the app ships it), and which mark annotate mode's text tool makes ([textMark], one of the tools that mark text).
 */
data class Annotating(
    val stylusOnly: Boolean = false,
    val author: String = "",
    val styles: Map<AnnotatingTool, ToolStyle> = emptyMap(),
    val textMark: AnnotatingTool = AnnotatingTool.TextHighlight,
) {
    init {
        require(author.length <= MAX_AUTHOR) { "The author name is longer than $MAX_AUTHOR characters" }
        require(textMark.marksText) { "$textMark does not mark text" }
    }

    /** How [tool] draws. */
    fun styleOf(tool: AnnotatingTool): ToolStyle = styles[tool] ?: tool.shipped

    companion object {
        /** The longest author name kept; longer ones are cut there ([cut]). */
        const val MAX_AUTHOR: Int = 100

        /** [name] cut at [MAX_AUTHOR] characters, never in the middle of a character made of two. */
        fun cut(name: String): String {
            if (name.length <= MAX_AUTHOR) return name
            val end = if (Character.isHighSurrogate(name[MAX_AUTHOR - 1])) MAX_AUTHOR - 1 else MAX_AUTHOR
            return name.substring(0, end)
        }
    }
}

/** Where the viewer and the settings screen read and keep [Annotating]: the settings, or memory in tests. */
interface AnnotatingStore {
    val annotating: Flow<Annotating>

    /** Keeps what [change] makes of what is kept now, so changes made one after the other all stay. */
    suspend fun change(change: (Annotating) -> Annotating)

    /** Kept in memory only, starting from [initial]. */
    class InMemory(initial: Annotating = Annotating()) : AnnotatingStore {
        override val annotating = MutableStateFlow(initial)

        override suspend fun change(change: (Annotating) -> Annotating) {
            annotating.update(change)
        }
    }
}
