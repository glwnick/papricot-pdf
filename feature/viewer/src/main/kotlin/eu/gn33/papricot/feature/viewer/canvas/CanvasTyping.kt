// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import kotlin.math.abs

/**
 * What is written (docs/adr/0042-text-boxes.md): a text box, or a callout, with a line to what it points to, or text that
 * becomes part of the page (docs/adr/0079-text-on-pages.md).
 */
enum class TextBoxKind { Box, Callout, Page }

/**
 * How a text box is written: its text in [color], opaque RGB, with [opacity], [fontSize] points high, on [fill] (null for
 * none), in a border [borderWidth] points wide (0 for none) in its text's color; a callout's line ends in [ending]. Text on
 * the page is written as [page] says, and has no box to be seen.
 */
data class TextBoxStyle(
    val color: Int,
    val opacity: Float,
    val fontSize: Float,
    val fill: Int? = null,
    val borderWidth: Float = 0f,
    val ending: LineEnding = LineEnding.None,
    val page: PageTextStyle? = null,
) {
    /**
     * How far a box's text is from its top, bottom and left, as MuPDF lays it out: inside its border, as much again of
     * padding; twice that from its right. Text on the page has room on its sides only, as much on each.
     */
    val inset: Float get() = 2 * borderWidth
    val insetLeft: Float get() = if (page == null) inset else fontSize * PageTextStyle.SIDE_PADDING
    val insetRight: Float get() = if (page == null) 2 * inset else insetLeft

    /** How far apart its lines are, in sizes of the text. */
    val lineHeight: Float get() = if (page == null) LINE_HEIGHT else PageTextStyle.LINE_HEIGHT

    /** How high one line of text is, with its padding: a box's least height. */
    val lineBoxHeight: Float get() = fontSize * lineHeight + 2 * inset
}

/** What a box narrower than its room keeps of it. */
enum class KeptSide { Left, Middle, Right }

/**
 * Where a text box's text goes on its page, in points: in [leftToRight] when it is written left to right, in
 * [rightToLeft] when right to left. A box narrower than its room keeps the side of it its text starts on, or the right
 * side if [keptSide] says so (true), the left if it says false. Text whose lines stand in the middle goes in [centered].
 */
data class TextBoxRoom(
    val leftToRight: Rect,
    val rightToLeft: Rect = leftToRight,
    val keptSide: Boolean? = null,
    val centered: Rect = leftToRight,
)

/**
 * A text box being written on [page], a [kind] in [style], the tool's as it was when the box was finished; a callout
 * points to [callout]. Its text starts at the top of its [room] and wraps within its width, for the way it is written,
 * as its first character with a direction says (the layout's, [layoutRightToLeft], while it has none). [text] is what is
 * written. While it is being written its style is still the tool's, so where the box is depends on the one asked with.
 */
@Stable
class TextBoxDraft(
    page: Int,
    val kind: TextBoxKind,
    style: TextBoxStyle,
    private val rooms: TextBoxRoom,
    val callout: Point? = null,
    val layoutRightToLeft: Boolean = false,
) {
    /** Its page now, which moves as pages do. */
    var page: Int by mutableIntStateOf(page)
        internal set

    val text = TextFieldState()

    /** How large the box is on screen, in points of the page, once it is laid out. */
    var size: PageSize? by mutableStateOf(null)
    var style: TextBoxStyle by mutableStateOf(style)

    /** Whether the text is written right to left, as it starts; as the layout is while that is not known. */
    val rightToLeft: Boolean get() = startsRightToLeft(text.text) ?: layoutRightToLeft

    /** Which side of its room the box keeps in [style], as it is narrower than that. */
    fun keeps(style: TextBoxStyle = this.style): KeptSide = when {
        style.alignment == TextAlignment.Center -> KeptSide.Middle
        rooms.keptSide ?: (rightToLeft == (style.alignment == TextAlignment.Start)) -> KeptSide.Right
        else -> KeptSide.Left
    }

    /** Where the text goes in [style], for the way it is written: away from the side it keeps. */
    fun room(style: TextBoxStyle = this.style): Rect = when {
        style.alignment == TextAlignment.Center -> rooms.centered
        rightToLeft == (style.alignment == TextAlignment.Start) -> rooms.rightToLeft
        else -> rooms.leftToRight
    }

    /** The box in [style] as it is on screen, in points of the page, once it is laid out: as large as it is there, in its room. */
    fun shown(style: TextBoxStyle = this.style): Rect? {
        val size = size ?: return null
        val room = room(style)
        val left = when (keeps(style)) {
            KeptSide.Left -> room.left
            KeptSide.Middle -> (room.left + room.right - size.width) / 2
            KeptSide.Right -> room.right - size.width
        }
        return Rect(left, room.top, left + size.width, room.top + size.height)
    }

    private val TextBoxStyle.alignment: TextAlignment get() = page?.alignment ?: TextAlignment.Start

    /**
     * The annotation this draft makes, under [author]; null while there is nothing written but space. Its bounds are the
     * box shown and a little more on the side it does not keep, within the room, for the fonts' differences: the engine
     * fits the box to its text within them from the side its text starts on, mostly the side the box keeps.
     */
    fun content(author: String): AnnotationContent? {
        val written = text.text.toString().trimEnd()
        if (written.isBlank()) return null
        val box = shown()
        val room = room()
        val keeps = keeps()
        val slack = (box?.width ?: 0f) * WIDTH_SLACK + style.fontSize
        // In a font only the engine opens, the text is as wide as it is there.
        val (left, right) = when {
            box == null || style.page?.font is PageFont.Added -> room.left to room.right
            keeps == KeptSide.Right -> maxOf(room.left, box.left - slack) to box.right
            keeps == KeptSide.Left -> box.left to minOf(room.right, box.right + slack)
            else -> minOf(slack / 2, box.left - room.left, room.right - box.right).coerceAtLeast(0f).let { box.left - it to box.right + it }
        }
        style.page?.let { page ->
            return AnnotationContent(
                kind = AnnotationKind.PageText,
                bounds = Rect(left, room.top, right, room.top + style.lineBoxHeight),
                color = style.color,
                text = written,
                fontSize = style.fontSize,
                textStyle = page,
            )
        }
        return AnnotationContent(
            kind = AnnotationKind.FreeText,
            bounds = Rect(left, room.top, right, room.top + style.lineBoxHeight),
            color = style.color,
            interiorColor = style.fill,
            opacity = style.opacity,
            borderWidth = style.borderWidth,
            text = written,
            author = author,
            fontSize = style.fontSize,
            callout = callout,
            lineStart = if (callout == null) LineEnding.None else style.ending,
        )
    }
}

/** What the reader does with the text box tool: opens a box, finishes the one open, or taps where a callout needs a drag. */
interface TextBoxPlacing {
    fun open(draft: TextBoxDraft)

    fun finish()

    fun tappedCallout()
}

/**
 * Writing text boxes on the pages: the tool writes a [kind] in [style]. A tap on a page opens a box there, its text
 * starting at the tap and going as far as the room towards the page's end it goes to; a drag across opens one as wide as
 * the drag; a callout is dragged from what it points to to where its text goes. An empty box is laid out as the layout
 * is, right to left if [rightToLeft]. While [draft] is open, a tap anywhere on the
 * pages finishes it. The reader's [placing] does each; [pending] boxes are written into annotations the page images do
 * not show yet.
 */
@Stable
class CanvasTyping(
    val kind: TextBoxKind,
    val style: TextBoxStyle,
    val draft: TextBoxDraft?,
    val pending: List<TextBoxDraft>,
    val rightToLeft: Boolean,
    val placing: TextBoxPlacing,
) : CanvasTool {
    /**
     * Where a box opened [at] on a page of [size] goes for text written [rightToLeft]: from there towards the page's end
     * the text goes, as far as a box opened by a tap is wide; or as wide as a drag [to].
     */
    fun roomFor(size: PageSize, at: Point, rightToLeft: Boolean, to: Point? = null): Rect {
        if (to != null && kind != TextBoxKind.Callout && abs(to.x - at.x) >= MIN_WIDTH) {
            return Rect(minOf(at.x, to.x), minOf(at.y, to.y), maxOf(at.x, to.x), minOf(at.y, to.y) + style.lineBoxHeight)
        }
        return towards(size, at, rightwards = !rightToLeft)
    }

    /** Where text whose lines stand in the middle goes when it is opened [at] there: as far on both sides, or as wide as a drag [to]. */
    fun centeredRoomFor(size: PageSize, at: Point, to: Point? = null): Rect {
        val right = roomFor(size, at, rightToLeft = false, to)
        if (right.left < at.x || right.width < 2 * MIN_WIDTH) return right
        val margin = minOf(PAGE_MARGIN, size.width / MARGIN_SHARE)
        val half = minOf(DEFAULT_WIDTH / 2, at.x - margin, size.width - margin - at.x).coerceAtLeast(MIN_WIDTH / 2)
        return right.copy(left = at.x - half, right = at.x + half)
    }

    /** Where a callout's box goes when it is dragged from [target] [to] there: on the side away from what it points to. */
    fun calloutRoomFor(size: PageSize, target: Point, to: Point): Rect = towards(size, to, rightwards = to.x >= target.x)

    /** The room from [at], one line high around it, towards the page's right edge or, unless [rightwards], its left. */
    private fun towards(size: PageSize, at: Point, rightwards: Boolean): Rect {
        val top = (at.y - style.lineBoxHeight / 2).coerceIn(0f, (size.height - style.lineBoxHeight).coerceAtLeast(0f))
        val margin = minOf(PAGE_MARGIN, size.width / MARGIN_SHARE)
        val least = minOf(MIN_WIDTH, size.width)
        val (left, right) = if (rightwards) {
            val left = at.x.coerceAtMost(size.width - least)
            left to minOf(size.width - margin, left + DEFAULT_WIDTH).coerceAtLeast(left + least)
        } else {
            val right = at.x.coerceAtLeast(least)
            maxOf(margin, right - DEFAULT_WIDTH).coerceAtMost(right - least) to right
        }
        return Rect(left, top, right, top + style.lineBoxHeight)
    }

    /**
     * The box opened [from] there on [page], of [size], by a tap or a drag to [dragged]; null for a callout that was not
     * dragged, as it has nowhere to point.
     */
    fun draftFrom(page: Int, size: PageSize, from: Point, dragged: Point?): TextBoxDraft? = when {
        kind != TextBoxKind.Callout -> TextBoxDraft(
            page,
            kind,
            style,
            TextBoxRoom(
                leftToRight = roomFor(size, from, rightToLeft = false, dragged),
                rightToLeft = roomFor(size, from, rightToLeft = true, dragged),
                centered = centeredRoomFor(size, from, dragged),
            ),
            layoutRightToLeft = rightToLeft,
        )
        // A callout's box keeps the side towards what it points to, whichever way its text goes.
        dragged != null -> TextBoxDraft(
            page,
            kind,
            style,
            TextBoxRoom(calloutRoomFor(size, from, dragged), keptSide = dragged.x < from.x),
            callout = from,
            layoutRightToLeft = rightToLeft,
        )
        else -> null
    }

    private companion object {
        /** A box opened by a tap is this wide at most, and any box at least this wide, in points. */
        const val DEFAULT_WIDTH = 216f
        const val MIN_WIDTH = 48f

        /** How far from a page's edge a box opened by a tap ends: a page's usual margin, less on a narrow page. */
        const val PAGE_MARGIN = 36f
        const val MARGIN_SHARE = 8f
    }
}

/** How much wider than shown a box may be laid out by the engine, for its font's text to keep the same lines. */
private const val WIDTH_SLACK = 0.15f

/** What MuPDF's rich text layout takes a line to be, in ems of its text's size (`pdf-appearance.c`). */
internal const val LINE_HEIGHT = 1.2f

/**
 * Where a callout's line from [target] meets [box], as MuPDF draws it (`pdf_set_annot_callout_point`): on the way to the
 * box's center. A target inside the box gives its center.
 */
fun calloutEnd(box: Rect, target: Point): Point {
    val center = Point((box.left + box.right) / 2, (box.top + box.bottom) / 2)
    if (target in box) return center
    var x = target.x
    var y = target.y
    val slope = (y - center.y) / (x - center.x)
    // MuPDF's simplified Cohen-Sutherland: moved onto each edge the point lies beyond, in this order.
    repeat(EDGES) {
        when {
            y < box.top -> {
                x = center.x + (box.top - center.y) / slope
                y = box.top
            }
            y > box.bottom -> {
                x = center.x + (box.bottom - center.y) / slope
                y = box.bottom
            }
            x < box.left -> {
                y = center.y + (box.left - center.x) * slope
                x = box.left
            }
            x > box.right -> {
                y = center.y + (box.right - center.x) * slope
                x = box.right
            }
            else -> return Point(x, y)
        }
    }
    return Point(x, y)
}

private const val EDGES = 4

/** What a callout's line looks like from [target] to [box] in [style], as a line annotation draws it. */
fun calloutLook(box: Rect, target: Point, style: TextBoxStyle): AnnotationContent {
    val end = calloutEnd(box, target)
    return AnnotationContent(
        kind = AnnotationKind.Line,
        bounds = Rect(minOf(target.x, end.x), minOf(target.y, end.y), maxOf(target.x, end.x), maxOf(target.y, end.y)),
        color = style.color,
        interiorColor = style.fill,
        opacity = style.opacity,
        borderWidth = style.borderWidth,
        line = LineSegment(target, end),
        lineStart = style.ending,
    )
}

/** Where a text box is being placed by a drag, shown meanwhile: from [from] [to] on [page]. */
internal class LiveTyping {
    var page: Int by mutableIntStateOf(-1)
    var from: Point? by mutableStateOf(null)
    var to: Point? by mutableStateOf(null)
    var slop = 0f

    fun clear() {
        from = null
        to = null
    }
}

/**
 * One pointer on the pages with the text box tool, from its [down] on: a tap or a drag that opens a box, or, while one is
 * open, a tap that finishes it. A finger's is given up by a second finger, for the document to scroll or zoom.
 */
internal class TypingGesture private constructor(
    private val down: PointerInputChange,
    private val typing: CanvasTyping,
    private val place: StrokePlace?,
    private val size: PageSize?,
    private val page: Int,
    private val live: LiveTyping,
) : DrawingGesture {
    private var finished = false
    private var dragging = false
    private val byStylus = down.type == PointerType.Stylus

    override val byFinger: Boolean get() = down.type.isFinger()

    override fun follow(event: PointerEvent): Boolean {
        if (byStylus) event.changes.forEach { it.consume() }
        if (!finished && byFinger && event.changes.count { it.pressed } > 1) return false
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if (!finished) track(change)
        return change.pressed || (byStylus && event.changes.any { it.pressed })
    }

    /** Follows the pointer to [change]: a drag shows where the box goes, and the lift places it. */
    private fun track(change: PointerInputChange) {
        if ((change.position - down.position).getDistance() > live.slop) dragging = true
        val at = place?.of(change.position)
        if (!change.pressed) {
            finished = true
            lift(at)
        } else if (dragging && at != null && typing.draft == null) {
            live.to = at
        }
    }

    private fun lift(at: Point?) {
        val from = live.from
        val to = at ?: live.to
        live.clear()
        if (typing.draft != null) {
            typing.placing.finish()
            return
        }
        if (from == null || size == null) return
        val draft = typing.draftFrom(page, size, from, to.takeIf { dragging })
        if (draft == null) typing.placing.tappedCallout() else typing.placing.open(draft)
    }

    override fun stop() {
        if (!finished) live.clear()
        finished = true
    }

    companion object {
        /** The gesture from [down], if [drawing] writes text boxes and takes its pointer; null if not. */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            live: LiveTyping,
        ): TypingGesture? {
            val typing = drawing.typing ?: return null
            if (!drawing.draws(down.type)) return null
            val (page, _) = state.pagePointAt(down.position) ?: return if (typing.draft == null) {
                null
            } else {
                TypingGesture(down, typing, null, null, -1, live)
            }
            val size = pageSizes.getOrNull(page) ?: return null
            val place = StrokePlace(state, page, size, minimumStep = 0f)
            if (typing.draft == null) {
                live.page = page
                live.from = place.of(down.position) ?: return null
            }
            return TypingGesture(down, typing, place, size, page, live)
        }
    }
}

/**
 * Draws where [live] places a box of [typing] while it is dragged: the room a text box takes, as a dashed outline, or a
 * callout's line from what it points to, ending as it will, in the reading mode's [filter].
 */
internal fun DrawScope.drawPlacing(state: DocumentCanvasState, typing: CanvasTyping, live: LiveTyping, filter: ColorFilter?) {
    val from = live.from ?: return
    val to = live.to ?: return
    val origin = state.screenPlaceOf(live.page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(live.page)
    val style = typing.style
    when (typing.kind) {
        TextBoxKind.Callout -> {
            val line = AnnotationContent(
                kind = AnnotationKind.Line,
                bounds = Rect(minOf(from.x, to.x), minOf(from.y, to.y), maxOf(from.x, to.x), maxOf(from.y, to.y)),
                color = style.color,
                interiorColor = style.fill,
                opacity = style.opacity,
                borderWidth = style.borderWidth,
                line = LineSegment(from, to),
                lineStart = style.ending,
            )
            drawLook(line, origin, scale, filter)
        }
        TextBoxKind.Box, TextBoxKind.Page -> {
            val left = origin.x + minOf(from.x, to.x) * scale
            val top = origin.y + minOf(from.y, to.y) * scale
            val width = abs(to.x - from.x) * scale
            val height = style.lineBoxHeight * scale
            val dash = PLACING_DASH.toPx()
            drawRect(
                Color(PLACING_OPAQUE or style.color).copy(alpha = PLACING_ALPHA),
                topLeft = Offset(left, top),
                size = Size(width, height),
                style = Stroke(width = PLACING_LINE.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
                colorFilter = filter,
            )
        }
    }
}

private const val PLACING_OPAQUE = -0x1000000
private const val PLACING_ALPHA = 0.6f
private val PLACING_LINE = 1.dp
private val PLACING_DASH = 4.dp
