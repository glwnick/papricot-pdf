// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import eu.gn33.papricot.core.model.LineEnding
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What a tool does: draws freehand, marks text, or draws a shape. */
enum class ToolKind {
    Freehand,
    TextMark,
    Shape,
}

/**
 * The tools that annotate, by the [key] the settings keep their styles under: those that draw freehand on pages in
 * annotate mode (docs/adr/0038-annotate-mode.md), those that mark text (docs/adr/0039-text-markup.md), whose lines MuPDF
 * draws as wide as the text is high, so they have no width of their own ([hasWidth]), and those that draw shapes
 * (docs/adr/0041-shapes.md).
 */
enum class AnnotatingTool(val key: String, val shipped: ToolStyle, val kind: ToolKind) {
    Pen("pen", ToolStyle(color = 0x1565C0, width = 2f, opacity = 1f), ToolKind.Freehand),
    Highlighter("highlighter", ToolStyle(color = 0xFFEB3B, width = 12f, opacity = 0.5f), ToolKind.Freehand),
    TextHighlight("text-highlight", ToolStyle(color = 0xFFEB3B, width = 1f, opacity = 1f), ToolKind.TextMark),
    Underline("underline", ToolStyle(color = 0x1565C0, width = 1f, opacity = 1f), ToolKind.TextMark),
    StrikeOut("strikeout", ToolStyle(color = 0xD32F2F, width = 1f, opacity = 1f), ToolKind.TextMark),
    Squiggly("squiggly", ToolStyle(color = 0x43A047, width = 1f, opacity = 1f), ToolKind.TextMark),
    Rectangle("rectangle", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f), ToolKind.Shape),
    Ellipse("ellipse", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f), ToolKind.Shape),
    Line("line", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f), ToolKind.Shape),
    Arrow("arrow", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f, lineEnd = LineEnding.OpenArrow), ToolKind.Shape),
    Polygon("polygon", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f), ToolKind.Shape),
    Polyline("polyline", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f), ToolKind.Shape),
    Cloud("cloud", ToolStyle(color = SHAPE_RED, width = 2f, opacity = 1f), ToolKind.Shape),
    ;

    /** Whether this tool marks text rather than drawing. */
    val marksText: Boolean get() = kind == ToolKind.TextMark

    /** Whether this tool draws lines of its own width. */
    val hasWidth: Boolean get() = kind != ToolKind.TextMark

    /** Whether this tool draws a shape. */
    val drawsShape: Boolean get() = kind == ToolKind.Shape

    /** Whether this tool's shapes are closed, so they can be filled ([ToolStyle.fill]). */
    val hasFill: Boolean get() = this == Rectangle || this == Ellipse || this == Polygon || this == Cloud

    /** Whether this tool's lines have ends to shape ([ToolStyle.lineStart]). */
    val hasLineEndings: Boolean get() = this == Line || this == Arrow || this == Polyline
}

/** Review markings are red, by long habit. */
private const val SHAPE_RED = 0xD32F2F

/**
 * How a tool draws: in [color], opaque RGB (`0xRRGGBB`), lines [width] points wide, with [opacity] above 0 and at most 1;
 * a closed shape filled with [fill] (opaque RGB, null for none), a line ending in [lineStart] and [lineEnd].
 */
data class ToolStyle(
    val color: Int,
    val width: Float,
    val opacity: Float,
    val fill: Int? = null,
    val lineStart: LineEnding = LineEnding.None,
    val lineEnd: LineEnding = LineEnding.None,
) {
    init {
        require(color in 0..RGB_MAX) { "Color must be 0xRRGGBB: $color" }
        require(width.isFinite() && width > 0f) { "Width must be positive: $width" }
        require(opacity > 0f && opacity <= 1f) { "Opacity must be in (0, 1]: $opacity" }
        require(fill == null || fill in 0..RGB_MAX) { "Fill must be 0xRRGGBB: $fill" }
    }

    private companion object {
        const val RGB_MAX = 0xFFFFFF
    }
}

/**
 * How the reader annotates: with a stylus only ([stylusOnly], fingers then scroll and zoom), under which [author] name
 * (blank for none, never taken from an account), how each tool draws ([styles], by tool; a tool missing there draws
 * as the app ships it), which mark annotate mode's text tool makes ([textMark], one of the tools that mark text), and
 * which shape its shape tool draws ([shape], one of the tools that draw shapes).
 */
data class Annotating(
    val stylusOnly: Boolean = false,
    val author: String = "",
    val styles: Map<AnnotatingTool, ToolStyle> = emptyMap(),
    val textMark: AnnotatingTool = AnnotatingTool.TextHighlight,
    val shape: AnnotatingTool = AnnotatingTool.Rectangle,
) {
    init {
        require(author.length <= MAX_AUTHOR) { "The author name is longer than $MAX_AUTHOR characters" }
        require(textMark.marksText) { "$textMark does not mark text" }
        require(shape.drawsShape) { "$shape does not draw a shape" }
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
