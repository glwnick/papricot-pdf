// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageTextStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * What a tool does: draws freehand, marks text, draws a shape, writes text in a box, leaves a note, erases ink, stamps, or writes
 * on the page.
 */
enum class ToolKind {
    Freehand,
    TextMark,
    Shape,
    TextBox,
    Note,
    Eraser,
    Stamp,
    PageText,
}

/**
 * The tools that annotate, by the [key] the settings keep their styles under: those that draw freehand on pages in
 * annotate mode (docs/adr/0038-annotate-mode.md), those that mark text (docs/adr/0039-text-markup.md), whose lines MuPDF
 * draws as wide as the text is high, so they have no width of their own ([hasWidth]), and those that draw shapes
 * (docs/adr/0041-shapes.md), and those that write text in a box, the callout with a border [ToolStyle.width] wide and a line
 * from it (docs/adr/0042-text-boxes.md), the one that leaves notes, drawn as an [ToolStyle.icon] (docs/adr/0043-notes.md),
 * and the eraser, which reaches [ToolStyle.width] points across and draws nothing (docs/adr/0044-selecting-and-erasing.md).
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
    TextBox("text-box", ToolStyle(color = SHAPE_RED, width = 1f, opacity = 1f), ToolKind.TextBox),
    Callout("callout", ToolStyle(color = SHAPE_RED, width = 1f, opacity = 1f, lineStart = LineEnding.OpenArrow), ToolKind.TextBox),
    Note("note", ToolStyle(color = NOTE_YELLOW, width = 1f, opacity = 1f, icon = NoteIcon.Comment), ToolKind.Note),
    Eraser("eraser", ToolStyle(color = 0x000000, width = 12f, opacity = 1f), ToolKind.Eraser),

    /** Stamps have their own colors (docs/adr/0046-outline-stamps-flattening.md): this style is never drawn. */
    Stamp("stamp", ToolStyle(color = 0x1565C0, width = 1f, opacity = 1f), ToolKind.Stamp),

    /** Writes text that becomes part of the page (docs/adr/0079-text-on-pages.md), as its [ToolStyle.text] says too. */
    PageText("page-text", ToolStyle(color = 0x000000, width = 1f, opacity = 1f), ToolKind.PageText),
    ;

    /** Whether this tool marks text rather than drawing. */
    val marksText: Boolean get() = kind == ToolKind.TextMark

    /** Whether this tool draws lines of its own width: a text box has none, a callout its border and line. */
    val hasWidth: Boolean get() = kind !in WITHOUT_LINES && this != TextBox

    /** Whether this tool draws a shape. */
    val drawsShape: Boolean get() = kind == ToolKind.Shape

    /** Whether this tool writes text in a box. */
    val writesText: Boolean get() = kind == ToolKind.TextBox

    /** Whether this tool's shapes are closed, so they can be filled ([ToolStyle.fill]). */
    val hasFill: Boolean get() = this == Rectangle || this == Ellipse || this == Polygon || this == Cloud || writesText

    /** Whether this tool's lines have ends to shape: [ToolStyle.lineStart], and [ToolStyle.lineEnd] unless [startOnly]. */
    val hasLineEndings: Boolean get() = this == Line || this == Arrow || this == Polyline || this == Callout

    /** Whether only the start of this tool's line has a shape: a callout's, where it points. */
    val startOnly: Boolean get() = this == Callout
}

/** The kinds of tools that draw no lines of a width of their own. */
private val WITHOUT_LINES = setOf(ToolKind.TextMark, ToolKind.Note, ToolKind.Stamp, ToolKind.PageText)

/** Review markings are red, by long habit. */
private const val SHAPE_RED = 0xD32F2F

/** Notes are yellow, as paper ones are. */
private const val NOTE_YELLOW = 0xFFEB3B

/**
 * How a tool draws: in [color], opaque RGB (`0xRRGGBB`), lines [width] points wide, with [opacity] above 0 and at most 1;
 * a closed shape filled with [fill] (opaque RGB, null for none), a line ending in [lineStart] and [lineEnd], text
 * [fontSize] points high, one of [FONT_SIZES]; a note drawn as [icon]; text on the page written as [text] says.
 */
data class ToolStyle(
    val color: Int,
    val width: Float,
    val opacity: Float,
    val fill: Int? = null,
    val lineStart: LineEnding = LineEnding.None,
    val lineEnd: LineEnding = LineEnding.None,
    val fontSize: Float = DEFAULT_FONT_SIZE,
    val icon: NoteIcon = NoteIcon.Note,
    val text: PageTextStyle = PageTextStyle(),
) {
    init {
        require(color in 0..RGB_MAX) { "Color must be 0xRRGGBB: $color" }
        require(width.isFinite() && width > 0f) { "Width must be positive: $width" }
        require(opacity > 0f && opacity <= 1f) { "Opacity must be in (0, 1]: $opacity" }
        require(fill == null || fill in 0..RGB_MAX) { "Fill must be 0xRRGGBB: $fill" }
        require(fontSize in FONT_SIZES) { "Font size must be one of $FONT_SIZES: $fontSize" }
    }

    companion object {
        private const val RGB_MAX = 0xFFFFFF

        /** The sizes text is written in, in points. */
        val FONT_SIZES: List<Float> = listOf(8f, 10f, 12f, 14f, 18f, 24f, 36f)
        const val DEFAULT_FONT_SIZE: Float = 12f
    }
}

/**
 * How the reader annotates: with a stylus only ([stylusOnly], fingers then scroll and zoom), under which [author] name
 * (blank for none, never taken from an account), how each tool draws ([styles], by tool; a tool missing there draws
 * as the app ships it), which mark annotate mode's text tool makes ([textMark], one of the tools that mark text), and
 * which shape its shape tool draws ([shape], one of the tools that draw shapes), and what its text box tool makes
 * ([textBox], one of the tools that write text); whether its eraser takes only the part of a stroke it touches
 * ([erasePartly]) rather than whole strokes; which stamp its stamp tool places ([stamp], a name the viewer gives it, empty
 * for its first), and whether with the day's date ([stampDate]); and whether signatures by hand are dated ([signatureDate]).
 */
data class Annotating(
    val stylusOnly: Boolean = false,
    val author: String = "",
    val styles: Map<AnnotatingTool, ToolStyle> = emptyMap(),
    val textMark: AnnotatingTool = AnnotatingTool.TextHighlight,
    val shape: AnnotatingTool = AnnotatingTool.Rectangle,
    val textBox: AnnotatingTool = AnnotatingTool.TextBox,
    val erasePartly: Boolean = false,
    val stamp: String = "",
    val stampDate: Boolean = false,
    val signatureDate: Boolean = false,
) {
    init {
        require(author.length <= MAX_AUTHOR) { "The author name is longer than $MAX_AUTHOR characters" }
        require(textMark.marksText) { "$textMark does not mark text" }
        require(shape.drawsShape) { "$shape does not draw a shape" }
        require(textBox.writesText) { "$textBox does not write text" }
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
