// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.CanvasShaping
import eu.gn33.papricot.feature.viewer.canvas.DrawnShape
import eu.gn33.papricot.feature.viewer.canvas.ShapeDraft
import eu.gn33.papricot.feature.viewer.canvas.ShapeKind
import eu.gn33.papricot.feature.viewer.canvas.ShapeStyle
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The shapes the shape tool draws (docs/adr/0041-shapes.md), each drawn in the style of its [tool], as a [kind] of shape;
 * [icon] and [label] show it.
 */
internal enum class ShapeTool(val tool: AnnotatingTool, val kind: ShapeKind, @DrawableRes val icon: Int, @StringRes val label: Int) {
    Rectangle(AnnotatingTool.Rectangle, ShapeKind.Rectangle, UiR.drawable.ic_rectangle_24, R.string.viewer_shape_rectangle),
    Ellipse(AnnotatingTool.Ellipse, ShapeKind.Ellipse, UiR.drawable.ic_circle_24, R.string.viewer_shape_ellipse),
    Line(AnnotatingTool.Line, ShapeKind.Line, UiR.drawable.ic_pen_size_2_24, R.string.viewer_shape_line),
    Arrow(AnnotatingTool.Arrow, ShapeKind.Arrow, UiR.drawable.ic_arrow_outward_24, R.string.viewer_shape_arrow),
    Polygon(AnnotatingTool.Polygon, ShapeKind.Polygon, UiR.drawable.ic_pentagon_24, R.string.viewer_shape_polygon),
    Polyline(AnnotatingTool.Polyline, ShapeKind.Polyline, UiR.drawable.ic_polyline_24, R.string.viewer_shape_polyline),
    Cloud(AnnotatingTool.Cloud, ShapeKind.Cloud, UiR.drawable.ic_cloud_24, R.string.viewer_shape_cloud),
    ;

    companion object {
        /** The shape [tool] draws; a rectangle for a tool that draws none. */
        fun of(tool: AnnotatingTool): ShapeTool = entries.firstOrNull { it.tool == tool } ?: Rectangle
    }
}

/** The line endings offered for a line's start and end, with their names: reversed arrows are arrows at the other end. */
internal val OFFERED_ENDINGS: List<Pair<LineEnding, Int>> = listOf(
    LineEnding.None to R.string.viewer_ending_none,
    LineEnding.OpenArrow to R.string.viewer_ending_open_arrow,
    LineEnding.ClosedArrow to R.string.viewer_ending_closed_arrow,
    LineEnding.Circle to R.string.viewer_ending_circle,
    LineEnding.Square to R.string.viewer_ending_square,
    LineEnding.Diamond to R.string.viewer_ending_diamond,
    LineEnding.Butt to R.string.viewer_ending_butt,
    LineEnding.Slash to R.string.viewer_ending_slash,
)

/** How a tool in this style draws shapes. */
internal fun ToolStyle.shapeStyle(): ShapeStyle = ShapeStyle(color, width, opacity, fill, lineStart, lineEnd)

/**
 * The shape tool of annotate mode: which shape it draws and in what style, as the [settings] say; the shape being drawn
 * corner by corner ([draft]); and the shapes made into annotations through [annotate] that the pages do not show yet
 * ([pending]). Only used on the main thread.
 */
@Stable
internal class AnnotateShapes(
    private val settings: AnnotatingSource,
    private val annotate: (page: Int, content: AnnotationContent, then: () -> Unit) -> Unit,
) {
    val draft = ShapeDraft()
    val pending: MutableList<DrawnShape> = mutableStateListOf()

    /** The shape the tool draws now. */
    val shape: ShapeTool get() = ShapeTool.of(settings.now().shape)

    private val style: ShapeStyle get() = settings.now().styleOf(shape.tool).shapeStyle()

    /** Draws [shape] from now on, once the shape being drawn is finished. */
    fun choose(shape: ShapeTool) {
        finish()
        settings.change { it.copy(shape = shape.tool) }
    }

    /** Finishes the shape being drawn corner by corner: made if it has corners enough, else let go. */
    fun finish() = draft.finish(shape.kind, style, ::add)

    /** Takes back the last corner of the shape being drawn; false if there is none. */
    fun takeBackCorner(): Boolean {
        if (draft.isEmpty) return false
        draft.corners.removeAt(draft.corners.lastIndex)
        if (draft.isEmpty) draft.clear()
        return true
    }

    /** What the canvas draws shapes with. */
    fun shaping(): CanvasShaping = CanvasShaping(shape.kind, style, draft, ::add)

    /** What to do next while a shape is drawn corner by corner; null for shapes that are dragged. */
    @get:StringRes
    val hint: Int?
        get() {
            val kind = shape.kind
            return when {
                !kind.byCorners -> null
                draft.corners.size < kind.fewestCorners -> R.string.viewer_shape_hint_corners
                kind.closed -> R.string.viewer_shape_hint_close
                else -> R.string.viewer_shape_hint_finish
            }
        }

    /** Makes [shape] an annotation; it stays drawn over its page until the page's images show it. */
    private fun add(shape: DrawnShape) {
        val content = shape.content(settings.now().author) ?: return
        pending.add(shape)
        annotate(shape.page, content) { pending.remove(shape) }
    }
}
