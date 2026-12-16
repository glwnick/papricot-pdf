// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.Rect as PageRect

/**
 * How MuPDF draws a note (`pdf_write_icon_appearance` in the vendored `pdf-appearance.c`), so the app draws it the same
 * where it draws one itself (docs/adr/0043-notes.md): a square of [UNITS] units, filled with the note's color with a
 * black line one unit wide half a unit inside its edge, and the icon's glyph ([NoteIconPaths]) in the middle, black, or
 * white on a dark color.
 */
internal object NoteLook {
    /** The side of the square a note is drawn in, in its own units, which are points on the page. */
    const val UNITS: Float = 16f

    /** [icon]'s glyph, in the square's units, y down. */
    fun glyphOf(icon: NoteIcon): Path = glyphs.getOrPut(icon) { parse(NoteIconPaths.of(icon)) }

    /** Whether MuPDF draws the glyph white on [color] (opaque RGB): one darker than a quarter of the way to white. */
    fun isDark(color: Int): Boolean {
        val red = (color shr RED_SHIFT and CHANNEL) / CHANNEL_MAX
        val green = (color shr GREEN_SHIFT and CHANNEL) / CHANNEL_MAX
        val blue = (color and CHANNEL) / CHANNEL_MAX
        return red * RED_WEIGHT + green * GREEN_WEIGHT + blue * BLUE_WEIGHT < DARK
    }

    private val glyphs = mutableMapOf<NoteIcon, Path>()

    /**
     * The path [operators] draw, in the square's units: MuPDF writes the glyphs in an 8 by 8 box turned upside down
     * (`1 0 0 -1 4 12 cm`) in a square whose upper edge is at 16, so a glyph's point (x, y) is drawn at (4 + x, 4 + y).
     */
    private fun parse(operators: String): Path {
        val path = Path().apply { fillType = PathFillType.NonZero }
        var shift = Offset(GLYPH_INSET, GLYPH_INSET)
        for (line in operators.lines()) {
            val words = line.trim().split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val pairs = words.dropLast(1).map { it.toFloat() }.chunked(2) { Offset(it[0], it.getOrElse(1) { 0f }) }
            // A move of the glyph's box: the last pair of a matrix that only moves.
            if (words.last() == "cm") shift += pairs.last() else path.add(words.last(), pairs, shift)
        }
        return path
    }

    /** Adds what [operator] draws through the [pairs] of numbers before it, moved by [shift], to this path. */
    private fun Path.add(operator: String, pairs: List<Offset>, shift: Offset) {
        val points = pairs.map { it + shift }
        when (operator) {
            "m" -> moveTo(points[0].x, points[0].y)
            "l" -> lineTo(points[0].x, points[0].y)
            "c" -> cubicTo(points[0].x, points[0].y, points[1].x, points[1].y, points[2].x, points[2].y)
            // A corner, then a width and a height, which do not move.
            "re" -> addRect(Rect(points[0], Size(pairs[1].x, pairs[1].y)))
            "h" -> close()
            "f" -> Unit
            else -> error("Unknown operator in a note icon: $operator")
        }
    }

    private const val GLYPH_INSET = 4f
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val CHANNEL = 0xFF
    private const val CHANNEL_MAX = 255f
    private const val RED_WEIGHT = 0.3f
    private const val GREEN_WEIGHT = 0.59f
    private const val BLUE_WEIGHT = 0.11f
    private const val DARK = 0.25f
}

/**
 * Draws a note in [style] in a square [side] pixels wide at [topLeft], as MuPDF draws it, through the reading mode's
 * [filter], as the page is drawn.
 */
internal fun DrawScope.drawNote(style: NoteStyle, topLeft: Offset, side: Float, filter: ColorFilter? = null) {
    val scale = side / NoteLook.UNITS
    val glyph = if (NoteLook.isDark(style.color)) Color.White else Color.Black
    val opacity = style.opacity
    translate(topLeft.x, topLeft.y) {
        withTransform({ scale(scale, scale, Offset.Zero) }) {
            val square = Rect(HALF, HALF, NoteLook.UNITS - HALF, NoteLook.UNITS - HALF)
            drawRect(Color(OPAQUE or style.color), square.topLeft, square.size, alpha = opacity, colorFilter = filter)
            drawRect(Color.Black, square.topLeft, square.size, alpha = opacity, style = Stroke(width = 1f), colorFilter = filter)
            drawPath(NoteLook.glyphOf(style.icon), glyph, alpha = opacity, colorFilter = filter)
        }
    }
}

/**
 * Draws a note in [style] over [bounds] of a page whose top left is at [origin], [scale] pixels a point, as MuPDF draws
 * one (docs/adr/0043-notes.md): a note is always "no zoom" to MuPDF (`pdf_annot_flags`), which draws its appearance as
 * large as the appearance says, 16 points for the one it makes, at the top left of the note's bounds, whatever their size.
 */
fun DrawScope.drawNoteAt(style: NoteStyle, bounds: PageRect, origin: Offset, scale: Float, filter: ColorFilter? = null) {
    val side = NoteLook.UNITS * scale
    drawNote(style, origin + Offset(bounds.left * scale, bounds.top * scale), side, filter)
}

/** How a note looks: drawn as [icon] in [color], opaque RGB (`0xRRGGBB`), at [opacity]. */
@Immutable
data class NoteStyle(val icon: NoteIcon, val color: Int, val opacity: Float)

private const val OPAQUE = 0xFF000000.toInt()
private const val HALF = 0.5f
