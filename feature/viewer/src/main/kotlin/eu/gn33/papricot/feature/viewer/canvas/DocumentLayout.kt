// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** How rows of pages follow each other: down a scrolled column, or side by side, one screen each. */
enum class Flow { Continuous, Paged }

/** What zoom 1 fits: the reading width, or the whole page (also its height, between the bars). */
enum class ZoomFit { Width, Page }

/**
 * How the canvas arranges pages (ADR 0015): the [flow] of rows, one page per row or two side by side ([twoPages],
 * with the first page alone when [coverAlone]), the order of pages in a row and of rows across the screen
 * ([rightToLeft]), and what zoom 1 [fit]s.
 */
data class LayoutMode(
    val flow: Flow = Flow.Continuous,
    val twoPages: Boolean = false,
    val coverAlone: Boolean = true,
    val rightToLeft: Boolean = false,
    val fit: ZoomFit = ZoomFit.Width,
)

/**
 * The room a layout has, in pixels: a row's pages are at most [readingWidth] wide, [margin] surrounds the document and
 * [gap] separates pages. [fitHeight] is the height between the bars, less the margins, which [ZoomFit.Page] fits pages
 * into and [Flow.Paged] centers rows in; [slotWidth] is the width of one screen, the slot of a row in [Flow.Paged].
 */
data class LayoutFrame(val readingWidth: Int, val margin: Int, val gap: Int, val fitHeight: Int = 0, val slotWidth: Int = 0) {
    init {
        require(readingWidth > 0 && margin >= 0 && gap >= 0 && fitHeight >= 0 && slotWidth >= 0) { "Invalid layout frame: $this" }
    }
}

/**
 * Where every page sits in the document at zoom 1, in whole pixels (ADR 0009, ADR 0015).
 *
 * Every page is a rectangle, drawn at its fit zoom ([fitZoom], pixels per point). Pages are grouped into rows of one
 * page, or two side by side, and the rows follow each other along the layout's [axis]: down the document
 * ([Flow.Continuous]) or across it, one screen per row ([Flow.Paged]). Each row has a slot along the axis (the row and
 * the gap after it; the first and last also hold the margins), so every position along the axis belongs to one row.
 * Everything that uses a layout reads rectangles and rows, never the mode, so every mode has the same fast paths.
 * A layout never changes; a new one is made when the mode, the room or a page size changes.
 */
class DocumentLayout private constructor(
    private val sizes: List<PageSize>,
    val mode: LayoutMode,
    internal val frame: LayoutFrame,
    private val rects: Rects,
    private val rows: Rows,
) {
    /** The axis rows follow each other along: vertical for [Flow.Continuous], horizontal for [Flow.Paged]. */
    val axis: Axis = if (mode.flow == Flow.Continuous) Axis.Vertical else Axis.Horizontal

    val margin: Int get() = frame.margin

    val gap: Int get() = frame.gap

    /** The document's size at zoom 1, margins included. */
    val width: Long get() = rects.documentWidth

    val height: Long get() = rects.documentHeight

    val pageCount: Int get() = sizes.size

    val rowCount: Int get() = rows.count

    private val lefts get() = rects.lefts
    private val tops get() = rects.tops
    private val widths get() = rects.widths
    private val heights get() = rects.heights

    fun size(page: Int): PageSize = sizes[page]

    fun left(page: Int): Long = lefts[page]

    fun top(page: Int): Long = tops[page]

    fun width(page: Int): Int = widths[page]

    fun height(page: Int): Int = heights[page]

    fun right(page: Int): Long = lefts[page] + widths[page]

    fun bottom(page: Int): Long = tops[page] + heights[page]

    /** Pixels per point that draw [page] at its size in this layout: the page's zoom at document zoom 1. */
    fun fitZoom(page: Int): Float = rects.fitZooms[page]

    /** The pages of [row], in document order. */
    fun pagesOf(row: Int): IntRange = rows.first[row] until rows.first[row + 1]

    /** The row [page] is in. */
    fun rowOf(page: Int): Int {
        require(page in 0 until pageCount) { "Page $page is outside the layout ($pageCount pages)" }
        var low = 0
        var high = rowCount - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (rows.first[middle] <= page) low = middle else high = middle - 1
        }
        return low
    }

    /** Where the slot of [row] starts along the axis. */
    fun slotStart(row: Int): Long = rows.slotStarts[rows.position(row)]

    /** How long the slot of [row] is along the axis. */
    fun slotLength(row: Int): Long = rows.slotStarts[rows.position(row) + 1] - rows.slotStarts[rows.position(row)]

    /** The row whose slot holds [along], a position along the axis, clamped to the document. */
    fun rowAt(along: Double): Int {
        var low = 0
        var high = rowCount - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (rows.slotStarts[middle] <= along) low = middle else high = middle - 1
        }
        return rows.row(low)
    }

    /** The pages that overlap the area from ([left], [top]) inclusive to ([right], [bottom]) exclusive, in order. */
    fun pagesIn(left: Double, top: Double, right: Double, bottom: Double): List<Int> {
        if (right <= left || bottom <= top) return emptyList()
        // The canvas asks about the same area several times per frame (current page, composed pages, render plan).
        val previous = lastQuery
        if (previous != null && previous.isFor(left, top, right, bottom)) return previous.pages
        val (start, end) = if (axis == Axis.Vertical) top to bottom else left to right
        // The first position whose slot ends after the area starts; slots are as long as their rows and gaps.
        var low = 0
        var high = rowCount
        while (low < high) {
            val middle = (low + high) ushr 1
            if (rows.slotStarts[middle + 1] <= start) low = middle + 1 else high = middle
        }
        var past = low
        while (past < rowCount && rows.slotStarts[past] < end) past++
        // Rows in document order, so pages come out in order: positions run backwards right to left in paged flow.
        val positions = if (rows.reversed) (past - 1 downTo low) else (low until past)
        val pages = ArrayList<Int>()
        for (position in positions) {
            for (page in pagesOf(rows.row(position))) if (rects.overlaps(page, left, top, right, bottom)) pages += page
        }
        lastQuery = Query(left, top, right, bottom, pages)
        return pages
    }

    /** The latest [pagesIn] call, used only on the main thread. */
    private var lastQuery: Query? = null

    private class Query(val left: Double, val top: Double, val right: Double, val bottom: Double, val pages: List<Int>) {
        fun isFor(left: Double, top: Double, right: Double, bottom: Double): Boolean =
            left == this.left && top == this.top && right == this.right && bottom == this.bottom
    }

    /** Page rectangles at zoom 1 and their zooms, by page; and the document's size. */
    private class Rects(count: Int) {
        val fitZooms = FloatArray(count)
        val lefts = LongArray(count)
        val tops = LongArray(count)
        val widths = IntArray(count)
        val heights = IntArray(count)
        var documentWidth = 0L
        var documentHeight = 0L

        fun overlaps(page: Int, left: Double, top: Double, right: Double, bottom: Double): Boolean {
            val horizontally = lefts[page] < right && lefts[page] + widths[page] > left
            return horizontally && tops[page] < bottom && tops[page] + heights[page] > top
        }
    }

    /**
     * The rows: the index of each row's first page (and the page count at the end), and the start of each row's slot
     * along the axis by position, not by row (and the document's end). Positions run against row order in paged flow
     * right to left ([reversed]), where the first row is at the right end.
     */
    private class Rows(val first: IntArray, val slotStarts: LongArray, val reversed: Boolean) {
        val count: Int get() = first.size - 1

        fun position(row: Int): Int = if (reversed) count - 1 - row else row

        fun row(position: Int): Int = if (reversed) count - 1 - position else position
    }

    /** The direction rows follow each other in. */
    enum class Axis { Vertical, Horizontal }

    companion object {
        /**
         * Pages taller than this many times their width are cut off in the layout, so a page written with an absurd
         * size cannot make the document billions of pixels tall. Long receipts and web page prints stay far below it.
         */
        const val MAX_ASPECT_RATIO: Int = 200

        /** One page per row down a column, each [pageWidth] pixels wide: the continuous layout at fit width. */
        operator fun invoke(sizes: List<PageSize>, pageWidth: Int, margin: Int, gap: Int): DocumentLayout =
            arrange(sizes, LayoutMode(), LayoutFrame(pageWidth, margin, gap))

        /** Arranges [sizes] in [mode] within [frame]. */
        fun arrange(sizes: List<PageSize>, mode: LayoutMode, frame: LayoutFrame): DocumentLayout {
            require(sizes.isNotEmpty()) { "A document has at least one page" }
            return Arranger(sizes.toList(), mode, frame).build()
        }

        /**
         * The zoom that renders [size] exactly [widthPx] pixels wide: rounding up, as engines size pages, must not add
         * a column, or a page meant to be drawn pixel for pixel would be scaled and blurred.
         */
        fun fitZoom(size: PageSize, widthPx: Int): Float {
            var zoom = widthPx / size.width
            while (size.pixelWidth(zoom) > widthPx) zoom = Math.nextDown(zoom)
            return zoom
        }

        private const val ROUNDING_EPSILON = 1e-6

        /** The height [size] has when drawn [widthPx] wide at [zoom], within [MAX_ASPECT_RATIO]. */
        internal fun heightAt(size: PageSize, zoom: Float, widthPx: Int): Int {
            val limit = widthPx.toLong() * MAX_ASPECT_RATIO
            val exact = if (zoom <= RenderRequest.MAX_ZOOM && size.height / size.width <= MAX_ASPECT_RATIO) {
                size.pixelHeight(zoom).toLong()
            } else {
                ceil(size.height.toDouble() * widthPx / size.width).toLong()
            }
            return max(1L, min(exact, limit)).toInt()
        }
    }

    /** Builds a layout: sizes each row's pages, then places the rows along the axis. */
    private class Arranger(val sizes: List<PageSize>, val mode: LayoutMode, val frame: LayoutFrame) {
        val count = sizes.size
        val rects = Rects(count)
        val fitZooms = rects.fitZooms
        val lefts = rects.lefts
        val tops = rects.tops
        val widths = rects.widths
        val heights = rects.heights

        fun build(): DocumentLayout {
            val rows = rows()
            rows.forEach(::sizeRow)
            val rowFirst = IntArray(rows.size + 1).also { firsts ->
                rows.forEachIndexed { index, row -> firsts[index] = row.first }
                firsts[rows.size] = count
            }
            val slotStarts = LongArray(rows.size + 1)
            val (width, height) = if (mode.flow == Flow.Continuous) placeDown(rows, slotStarts) else placeAcross(rows, slotStarts)
            rects.documentWidth = width
            rects.documentHeight = height
            return DocumentLayout(sizes, mode, frame, rects, Rows(rowFirst, slotStarts, mode.flow == Flow.Paged && mode.rightToLeft))
        }

        /** Pages grouped into rows, in document order. */
        fun rows(): List<IntRange> {
            if (!mode.twoPages) return List(count) { it..it }
            val rows = ArrayList<IntRange>()
            var page = 0
            if (mode.coverAlone) {
                rows += 0..0
                page = 1
            }
            while (page < count) {
                val last = min(page + 1, count - 1)
                rows += page..last
                page = last + 1
            }
            return rows
        }

        /** Gives the pages of [row] their widths, heights and zooms: the row fills the reading width, or fits the page. */
        fun sizeRow(row: IntRange) {
            val gaps = frame.gap * (row.last - row.first)
            // In two-page mode a page alone (the cover, an odd last page) is as large as one page of a spread.
            val available = if (mode.twoPages && row.first == row.last) (frame.readingWidth - frame.gap) / 2 else frame.readingWidth - gaps
            // Pages of one row share a height: their widths are in proportion to their aspect ratios.
            val aspects = row.map { sizes[it].width.toDouble() / sizes[it].height }
            var total = available.toDouble()
            if (mode.fit == ZoomFit.Page && frame.fitHeight > 0) total = min(total, frame.fitHeight * aspects.sum())
            val totalPixels = max(row.count(), floor(total).toInt())
            row.forEachIndexed { index, page ->
                // Every page rounds down, so pages of the same shape get the same size; the pixel or two left over
                // goes to centering the row.
                val share = if (row.first == row.last) totalPixels.toDouble() else totalPixels * aspects[index] / aspects.sum()
                // The epsilon keeps a share that is a whole number in exact arithmetic from rounding down a pixel.
                val pageWidth = max(1, floor(share + ROUNDING_EPSILON).toInt())
                widths[page] = pageWidth
                fitZooms[page] = fitZoom(sizes[page], pageWidth)
                heights[page] = heightAt(sizes[page], fitZooms[page], pageWidth)
            }
        }

        /** The row's pages side by side starting at [left], in reading order, and the row's total width. */
        fun rowWidth(row: IntRange): Int = row.sumOf { widths[it] } + frame.gap * (row.last - row.first)

        fun placeInRow(row: IntRange, left: Long, top: Long, rowHeight: Int) {
            var x = left
            val ordered = if (mode.rightToLeft) row.reversed() else row.toList()
            for (page in ordered) {
                lefts[page] = x
                tops[page] = top + (rowHeight - heights[page]) / 2
                x += widths[page] + frame.gap
            }
        }

        /** Rows down a column, centered in the reading width. */
        fun placeDown(rows: List<IntRange>, slotStarts: LongArray): Pair<Long, Long> {
            val margin = frame.margin
            var y = margin.toLong()
            rows.forEachIndexed { index, row ->
                val rowHeight = row.maxOf { heights[it] }
                placeInRow(row, margin + (frame.readingWidth - rowWidth(row)) / 2L, y, rowHeight)
                slotStarts[index] = if (index == 0) 0 else y
                y += rowHeight + frame.gap
            }
            val height = y - frame.gap + margin
            slotStarts[rows.size] = height
            return (frame.readingWidth + 2L * margin) to height
        }

        /** Rows side by side, one screen ([LayoutFrame.slotWidth]) each, centered in it and between the bars. */
        fun placeAcross(rows: List<IntRange>, slotStarts: LongArray): Pair<Long, Long> {
            val margin = frame.margin
            val slot = max(frame.slotWidth, frame.readingWidth + 2 * margin).toLong()
            val tallest = rows.maxOf { row -> row.maxOf { heights[it] } }
            val content = max(frame.fitHeight, tallest)
            rows.forEachIndexed { index, row ->
                val position = if (mode.rightToLeft) rows.size - 1 - index else index
                val rowHeight = row.maxOf { heights[it] }
                val top = margin + (content - rowHeight) / 2L
                placeInRow(row, position * slot + (slot - rowWidth(row)) / 2, top, rowHeight)
                slotStarts[position] = position * slot
            }
            slotStarts[rows.size] = rows.size * slot
            return rows.size * slot to content + 2L * margin
        }
    }
}

/** Where the row's pages start along the axis (the top of a continuous row, the left of a paged one). */
fun DocumentLayout.rowStart(row: Int): Long = pagesOf(row).minOf { if (axis == DocumentLayout.Axis.Vertical) top(it) else left(it) }

/**
 * The page at layout point ([x], [y]): the row whose slot holds the point along the axis, and in it the page nearest
 * the point across the axis. The gap between two pages belongs to the first: the middle of the screen is there when
 * both fit, and a rounded pixel must not decide which page the reader is on.
 */
fun DocumentLayout.pageAt(x: Double, y: Double): Int {
    val vertical = axis == DocumentLayout.Axis.Vertical
    val across = if (vertical) x else y
    return pagesOf(rowAt(if (vertical) y else x)).minBy { page ->
        val start = (if (vertical) left(page) else top(page)).toDouble()
        val end = (if (vertical) right(page) else bottom(page)).toDouble()
        val distance = max(0.0, max(start - across, across - end))
        if (distance > 0) max(distance, gap.toDouble()) else distance
    }
}

/**
 * The layout mode when the reader has chosen none (ADR 0015): two pages side by side where they fit, on a tablet held
 * in landscape (wider than tall, the shorter side at least [TABLET_MIN_SIDE]); otherwise one page per row. Continuous
 * flow, left to right, fit width.
 */
internal fun Density.defaultLayoutMode(size: IntSize): LayoutMode {
    val tabletLandscape = size.width > size.height && min(size.width, size.height) >= TABLET_MIN_SIDE.roundToPx()
    return LayoutMode(twoPages = tabletLandscape)
}

/** The shorter side of a tablet: Material's medium width class starts here (docs/design.md section 2.2). */
private val TABLET_MIN_SIDE = 600.dp

/** Pages of these [sizes] laid out as these are. */
internal fun DocumentLayout.withSizes(sizes: List<PageSize>): DocumentLayout = DocumentLayout.arrange(sizes, mode, frame)
