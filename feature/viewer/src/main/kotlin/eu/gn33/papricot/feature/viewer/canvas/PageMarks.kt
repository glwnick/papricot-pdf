// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad

/** A passage on a page, with an area for each of its lines, in points; [isCurrent] for the one the reader is at. */
data class PageMark(val areas: List<Quad>, val isCurrent: Boolean)

/** Passages to mark on the pages of the canvas, such as the matches of a search (ADR 0022). */
fun interface PageMarks {
    /** Reads Compose state, so the page is drawn again when its marks change. */
    fun on(page: Int): List<PageMark>
}

@Composable
internal fun rememberMarks(page: Int, marks: PageMarks?): State<List<PageMark>> =
    remember(page, marks) { derivedStateOf { marks?.on(page).orEmpty() } }

/**
 * Like a marker on paper, which is white in both themes, so the colors are always the same. The current mark also has a
 * frame, so it stands out without its color.
 */
internal fun DrawScope.drawMarks(marks: List<PageMark>, geometry: PageGeometry) {
    if (marks.isEmpty()) return
    val stroke = Stroke(FRAME_WIDTH.toPx())
    for (mark in marks) {
        for (area in mark.areas) {
            val place = Corners.of(area, geometry)
            if (!place.isIn(size)) continue
            if (mark.isCurrent) {
                drawPath(place.path(), CURRENT_FILL)
                drawPath(place.path(), CURRENT_FRAME, style = stroke)
            } else if (place.isUpright) {
                // By far the most, and the cheapest to draw.
                drawRect(FILL, place.upperLeft, Size(place.lowerRight.x - place.upperLeft.x, place.lowerRight.y - place.upperLeft.y))
            } else {
                drawPath(place.path(), FILL)
            }
        }
    }
}

/** The selected text: all its areas as one, so those of close lines are no darker where they overlap. */
internal fun DrawScope.drawSelection(areas: List<Quad>, geometry: PageGeometry, color: Color) {
    val path = Path()
    for (area in areas) Corners.of(area, geometry).takeIf { it.isIn(size) }?.let { path.addPath(it.path()) }
    if (!path.isEmpty) drawPath(path, color)
}

/** An area of a page in the pixels of its drawing. */
private class Corners(val upperLeft: Offset, val upperRight: Offset, val lowerRight: Offset, val lowerLeft: Offset) {
    private val all = listOf(upperLeft, upperRight, lowerRight, lowerLeft)

    val isUpright: Boolean
        get() = upperLeft.x == lowerLeft.x && upperRight.x == lowerRight.x &&
            upperLeft.y == upperRight.y && lowerLeft.y == lowerRight.y && upperLeft.x < upperRight.x && upperLeft.y < lowerLeft.y

    fun isIn(size: Size): Boolean =
        all.maxOf { it.x } > 0 && all.minOf { it.x } < size.width && all.maxOf { it.y } > 0 && all.minOf { it.y } < size.height

    fun path(): Path = Path().apply {
        moveTo(upperLeft.x, upperLeft.y)
        for (corner in all.drop(1)) lineTo(corner.x, corner.y)
        close()
    }

    companion object {
        fun of(area: Quad, geometry: PageGeometry): Corners {
            fun place(point: Point) =
                Offset(geometry.contentLeft + point.x * geometry.pointScale, geometry.contentTop + point.y * geometry.pointScale)
            return Corners(place(area.upperLeft), place(area.upperRight), place(area.lowerRight), place(area.lowerLeft))
        }
    }
}

/** Yellow and orange that black text is easy to read through. */
private val FILL = Color(0x66FFD600)
private val CURRENT_FILL = Color(0x80FF9100)
private val CURRENT_FRAME = Color(0xFFB34700)
private val FRAME_WIDTH = 1.5.dp
