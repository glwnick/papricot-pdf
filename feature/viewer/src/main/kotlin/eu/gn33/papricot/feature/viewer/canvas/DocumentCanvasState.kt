// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Scroll and zoom of a [DocumentCanvas]: the [camera] over the current [layout] (ADR 0009).
 *
 * Gestures and animations change the camera; a new layout (another width, or page sizes now known) keeps the same part
 * of the document on screen. Only the [CameraAnchor] and the page gone to are saved, so both survive rotation and recreation.
 */
@Stable
class DocumentCanvasState internal constructor(anchor: CameraAnchor, openedOn: PlaceGoneTo? = null) {
    var layout: DocumentLayout? by mutableStateOf(null)
        private set

    var viewport: Viewport by mutableStateOf(Viewport(0, 0))
        private set

    private val cameraState = mutableStateOf(Camera())

    var camera: Camera
        get() = cameraState.value
        private set(value) {
            cameraState.value = value
            wentTo = null
        }

    /** Where the reader went, until they move on from there. */
    private var wentTo: PlaceGoneTo? by mutableStateOf(openedOn)

    /** Whether the reader is still where they last went ([goTo]), rather than having moved on. */
    val isWhereReaderWent: Boolean get() = wentTo != null

    /** True while a pinch or a zoom animation changes the zoom; sharp tiles wait until it ends. */
    var isZooming: Boolean by mutableStateOf(false)
        private set

    /** The direction of the latest scroll: 1 towards the end of the document, -1 towards the start. */
    var direction: Int = 1
        private set

    private var pendingAnchor: CameraAnchor? = anchor
    private var animation: Job? = null

    /**
     * The page the reader is on: the one they went to ([goTo]), and once they move on from there, the one across the
     * middle of the screen; at the very start the first page, and at the very end the last one on screen.
     */
    val currentPage: Int by derivedStateOf { wentTo?.page ?: layout?.pageShownBy(camera, viewport) ?: pendingAnchor?.page ?: 0 }

    /** The pages beside the [currentPage] in its row, it included: with two pages side by side, both. */
    val currentPages: IntRange get() = layout?.let { it.pagesOf(it.rowOf(currentPage)) } ?: currentPage..currentPage

    /**
     * The page and the height on it, in points, that the reader is at: the place they went to, and once they move on from
     * there, the top of the screen below the bars. The table of contents marks its section (ADR 0021).
     */
    val readingPlace: PagePoint by derivedStateOf {
        val gone = wentTo
        val layout = layout
        when {
            gone?.y != null -> PagePoint(gone.page, gone.y)
            layout == null -> PagePoint(currentPage, 0f)
            else -> layout.topOfScreen(camera, viewport)
        }
    }

    /**
     * How far through the document the camera is, from 0 at the start to 1 at the end; 0 when the document fits on the
     * screen. The page scroller shows it.
     */
    val progress: Float by derivedStateOf {
        val layout = layout ?: return@derivedStateOf 0f
        val (start, end) = layout.scrollEnds(camera, viewport)
        if (end <= start) return@derivedStateOf 0f
        val fraction = ((camera.along(layout) - start) / (end - start)).toFloat().coerceIn(0f, 1f)
        if (layout.runsBackwards) 1f - fraction else fraction
    }

    /** Whether the document is longer than the screen along its flow, so a page scroller makes sense. */
    val canScroll: Boolean by derivedStateOf {
        val layout = layout ?: return@derivedStateOf false
        layout.scrollEnds(camera, viewport).let { (start, end) -> end > start }
    }

    /**
     * Shows [view] of [page], from its top if not said otherwise, at the same zoom and horizontal position; the end of the
     * document stops it as scrolling would. The gap above the page is centered on the edge of the top bars' room: the page
     * gap is twice the paper shadow's reach, so the page before it, shadow and all, stays under the bars (docs/adr/0014).
     * The first page shows as the document starts. Before the first layout, the canvas opens there.
     */
    fun goTo(page: Int, view: PageView = PageView.Top) {
        stopAnimation()
        val layout = layout
        if (layout == null) {
            pendingAnchor = (view as? PageView.Exactly)?.anchor ?: (pendingAnchor ?: CameraAnchor.START).copy(page = page, offset = 0.0)
            wentTo = PlaceGoneTo(page, view.y)
            return
        }
        val target = page.coerceIn(0, layout.pageCount - 1)
        // A view of another layout means nothing in this one.
        val shown = if (view is PageView.Exactly && view.mode != layout.mode) PageView.Top else view
        camera = when (shown) {
            PageView.Top -> camera.atRow(layout.rowOf(target), layout, viewport)
            is PageView.At -> camera.atPoint(target, shown.point, layout, viewport)
            is PageView.Around -> camera.around(target, shown.area, layout, viewport)
            is PageView.Exactly -> shown.anchor.camera(layout, viewport)
        }
        wentTo = PlaceGoneTo(target, shown.y)
        direction = 1
    }

    /**
     * Scrolls a screen towards the end ([forward]) or the start, as Page Down and Page Up do: the part of the screen
     * between the bars, less a little that stays in view so the reader keeps their place.
     */
    fun scrollByScreen(forward: Boolean) {
        stopAnimation()
        val layout = layout ?: return
        if (layout.axis == DocumentLayout.Axis.Horizontal) {
            // Paged flow turns a row.
            val row = (layout.rowOf(currentPage) + if (forward) 1 else -1).coerceIn(0, layout.rowCount - 1)
            goTo(layout.pagesOf(row).first)
            direction = if (forward) 1 else -1
            return
        }
        val visible = viewport.clearBottom - viewport.topPadding
        val step = max(visible * SCREEN_STEP, MIN_SCREEN_STEP_PX)
        scrollBy(0f, if (forward) step else -step)
    }

    /** Scrolls to the very start or end of the document, as Home and End do, keeping the zoom. */
    fun scrollToEnd(end: Boolean) {
        stopAnimation()
        val layout = layout ?: return
        if (layout.axis == DocumentLayout.Axis.Horizontal) {
            goTo(if (end) layout.pageCount - 1 else 0)
        } else {
            camera = camera.copy(scrollY = if (end) Double.MAX_VALUE else viewport.minScrollY).clamped(layout, viewport)
        }
        direction = if (end) 1 else -1
    }

    /** Where the camera looks, for saving. */
    fun anchor(): CameraAnchor = layout?.let { camera.anchor(it, viewport) } ?: pendingAnchor ?: CameraAnchor.START

    /** Lays the canvas out again, keeping the same part of the document on screen (or, in a new mode, the same page). */
    fun setLayout(layout: DocumentLayout, viewport: Viewport) {
        if (layout == this.layout && viewport == this.viewport) return
        val previous = this.layout
        // A new mode keeps the page the reader is on and shows it from its top, at zoom 1 (ADR 0015).
        val modeChanged = previous != null && previous.mode != layout.mode
        val page = currentPage
        val stillOn = wentTo?.let { it.copy(page = it.page.coerceIn(0, layout.pageCount - 1)) }
        val anchor = pendingAnchor ?: previous?.let { camera.anchor(it, this.viewport) } ?: CameraAnchor.START
        pendingAnchor = null
        this.layout = layout
        this.viewport = viewport
        if (modeChanged) {
            camera = CameraAnchor(page, 0.0).camera(layout, viewport)
            goTo(page)
        } else {
            camera = anchor.camera(layout, viewport)
            wentTo = stillOn
        }
    }

    /**
     * The pages moved, [placeOf] saying where each went, null for one that is gone, and are of these [sizes] now. What is on
     * screen stays where it moved as one with the page the reader is on; else that page shows from its top, or if it is gone,
     * the one [nearest] to it.
     */
    fun follow(sizes: List<PageSize>, placeOf: (page: Int) -> Int?, nearest: (page: Int) -> Int) {
        stopAnimation()
        val page = currentPage
        val place = placeOf(page)
        val gone = wentTo
        val anchor = anchor()
        val anchorPlace = placeOf(anchor.page)
        val layout = layout
        if (layout == null) {
            pendingAnchor = if (anchorPlace == null) CameraAnchor(nearest(anchor.page), 0.0) else anchor.copy(page = anchorPlace)
            wentTo = place?.let { gone?.copy(page = it) }
            return
        }
        val moved = layout.withSizes(sizes)
        this.layout = moved
        val shift = place?.minus(page)
        // In paged flow, a page that moved may have changed sides in its row, and the view with it.
        val keepsView = shift != null && anchorPlace == anchor.page + shift && (shift == 0 || layout.axis == DocumentLayout.Axis.Vertical)
        if (keepsView) {
            camera = anchor.copy(page = anchorPlace).camera(moved, viewport)
            wentTo = gone?.copy(page = page + shift)
        } else {
            goTo(place ?: nearest(page))
        }
    }

    /** Scrolls by ([dx], [dy]) screen pixels, as far as the document allows; returns how far it moved. */
    fun scrollBy(dx: Float, dy: Float): Offset {
        val layout = layout ?: return Offset.Zero
        val before = camera
        camera = before.scrolledBy(dx.toDouble(), dy.toDouble(), layout, viewport)
        // Towards the end of the document: down in continuous flow; across in paged flow, leftwards right to left.
        val along = if (layout.axis == DocumentLayout.Axis.Vertical) dy else if (layout.mode.rightToLeft) -dx else dx
        if (along != 0f) direction = if (along > 0) 1 else -1
        return Offset((camera.scrollX - before.scrollX).toFloat(), (camera.scrollY - before.scrollY).toFloat())
    }

    /** Zooms by [factor] around [focus], in screen pixels; part of a pinch until [endZoom]. */
    fun zoomBy(factor: Float, focus: Offset) {
        val layout = layout ?: return
        isZooming = true
        camera = camera.zoomedBy(factor, focus.x, focus.y, layout, viewport)
    }

    fun endZoom() {
        isZooming = false
    }

    /** Stops a fling or zoom animation, as touching the screen does; returns whether one was running. */
    fun stopAnimation(): Boolean {
        val running = animation?.isActive == true
        animation?.cancel()
        animation = null
        isZooming = false
        return running
    }

    /** Continues a drag that let go at [velocity] (screen pixels per second, in scroll direction). */
    fun fling(scope: CoroutineScope, velocity: Velocity, decay: DecayAnimationSpec<Offset>) = launchAnimation(scope) {
        flingWithin(velocity, decay, -Double.MAX_VALUE, Double.MAX_VALUE)
    }

    /**
     * Ends a drag that let go at [velocity] (screen pixels per second, in scroll direction). In continuous flow the
     * document keeps moving ([fling]). In paged flow a view between two rows settles on one of them: the next one in
     * the direction of a quick swipe, otherwise the one that fills more of the screen; a view inside one row (zoomed
     * in) keeps moving but stops at the row's edges, so turning a row always takes a drag past its edge (ADR 0015).
     */
    fun release(scope: CoroutineScope, velocity: Velocity, decay: DecayAnimationSpec<Offset>) {
        val layout = layout
        if (layout == null || layout.axis == DocumentLayout.Axis.Vertical) {
            fling(scope, velocity, decay)
            return
        }
        val zoom = camera.zoom.toDouble()
        val leftRow = layout.rowAt(camera.visibleLeft())
        val rightRow = layout.rowAt(camera.visibleRight(viewport) - EDGE_EPSILON)
        if (leftRow == rightRow) {
            val start = layout.slotStart(leftRow) * zoom
            val end = (layout.slotStart(leftRow) + layout.slotLength(leftRow)) * zoom - viewport.width
            launchAnimation(scope) { flingWithin(velocity, decay, start, max(start, end)) }
            return
        }
        // The boundary between the two rows, on screen.
        val rightmost = if (layout.slotStart(leftRow) < layout.slotStart(rightRow)) rightRow else leftRow
        val boundary = layout.slotStart(rightmost) * zoom - camera.scrollX
        val quick = abs(velocity.x) > viewport.width * SETTLE_SWIPE_SCREENS_PER_SECOND
        val toRight = if (quick) velocity.x > 0 else boundary < viewport.width / 2.0
        val target = if (toRight) rightRow else leftRow
        val slotStart = layout.slotStart(target) * zoom
        val slotEnd = (layout.slotStart(target) + layout.slotLength(target)) * zoom
        // Coming from the left, the row shows from its left edge; from the right, from its right edge.
        val targetX = if (toRight) slotStart else max(slotStart, slotEnd - viewport.width)
        direction = if (target > layout.rowOf(currentPage)) 1 else -1
        launchAnimation(scope) {
            val from = camera.scrollX
            animate(0f, 1f, animationSpec = tween(SETTLE_ANIMATION_MS)) { fraction, _ ->
                camera = camera.copy(scrollX = from + (targetX - from) * fraction).clamped(layout, viewport)
            }
        }
    }

    /**
     * Animates the camera to the camera [target] chooses from the one now, as a change of the whole view: the zoom
     * changes evenly and the middle of the screen moves straight to its new place. [target] may suspend briefly (as for
     * a page's text blocks); null keeps the camera. A touch stops it like any animation (ADR 0016).
     */
    fun animateCamera(scope: CoroutineScope, target: suspend (Camera) -> Camera?) = launchAnimation(scope) {
        val layout = layout ?: return@launchAnimation
        val start = camera
        val end = target(start)?.clamped(layout, viewport) ?: return@launchAnimation
        val startCenterX = (start.scrollX + viewport.width / 2.0) / start.zoom
        val startCenterY = (start.scrollY + viewport.height / 2.0) / start.zoom
        val endCenterX = (end.scrollX + viewport.width / 2.0) / end.zoom
        val endCenterY = (end.scrollY + viewport.height / 2.0) / end.zoom
        isZooming = true
        try {
            animate(0f, 1f, animationSpec = tween(ZOOM_ANIMATION_MS)) { fraction, _ ->
                val zoom = start.zoom * (end.zoom / start.zoom).pow(fraction)
                val centerX = startCenterX + (endCenterX - startCenterX) * fraction
                val centerY = startCenterY + (endCenterY - startCenterY) * fraction
                val frame = Camera(zoom, centerX * zoom - viewport.width / 2.0, centerY * zoom - viewport.height / 2.0)
                camera = frame.clamped(layout, viewport)
            }
            camera = end
        } finally {
            isZooming = false
        }
    }

    private fun launchAnimation(scope: CoroutineScope, block: suspend () -> Unit) {
        stopAnimation()
        animation = scope.launch {
            try {
                block()
            } catch (expected: CancellationException) {
                // Stopped by a touch or a newer animation.
            }
        }
    }

    companion object {
        /** A swipe at least this fast (screens per second) turns the row even if it moved less than half a screen. */
        private const val SETTLE_SWIPE_SCREENS_PER_SECOND = 0.5

        /** Short duration from docs/design.md section 6, for a row settling into place. */
        private const val SETTLE_ANIMATION_MS = 200

        /** Keeps a view that ends exactly at a row's edge inside that row. */
        private const val EDGE_EPSILON = 1e-6

        /** Share of the space between the bars that Page Down scrolls, so the last lines stay in view. */
        private const val SCREEN_STEP = 0.9f

        /** Page Down moves at least this far, even on a screen almost covered by bars. */
        private const val MIN_SCREEN_STEP_PX = 1f

        /** Medium duration from docs/design.md section 6, for a change of the whole view. */
        private const val ZOOM_ANIMATION_MS = 250

        val Saver: Saver<DocumentCanvasState, List<Any>> = Saver(
            save = { state -> state.anchor().saved() + (state.wentTo?.let { listOfNotNull(it.page, it.y) }).orEmpty() },
            restore = { saved ->
                val page = saved.getOrNull(CameraAnchor.SAVED_SIZE) as Int?
                val y = saved.getOrNull(CameraAnchor.SAVED_SIZE + 1) as Float?
                DocumentCanvasState(CameraAnchor.restored(saved), openedOn = page?.let { PlaceGoneTo(it, y) })
            },
        )
    }
}

/** What to show of a page gone to ([DocumentCanvasState.goTo]). */
sealed interface PageView {
    /** The page from its top. */
    data object Top : PageView

    /** The page from [point] on it, in points from its top left, as links ask for. */
    data class At(val point: Point) : PageView

    /** [area] of the page, in points, below some of what comes before it, as a match of a search shows. */
    data class Around(val area: Rect) : PageView

    /** The view the reader had before, as it was; in another layout than its [mode], the page from its top. */
    data class Exactly(val anchor: CameraAnchor, val mode: LayoutMode) : PageView
}

/** How far down the page this starts, in points; null if it is not for a certain place on it. */
private val PageView.y: Float?
    get() = when (this) {
        PageView.Top -> 0f
        is PageView.At -> point.y
        is PageView.Around -> area.top
        is PageView.Exactly -> null
    }

/** A height on a page, in points from its top. */
data class PagePoint(val page: Int, val y: Float)

/** A page the reader went to, and how far down it, if to a certain place on it. */
internal data class PlaceGoneTo(val page: Int, val y: Float?)

/** Below this many pixels per step, a fling has stopped moving. */
private const val STOPPED = 0.5f

/** A fling that keeps the horizontal scroll within [minX] and [maxX]. */
private suspend fun DocumentCanvasState.flingWithin(velocity: Velocity, decay: DecayAnimationSpec<Offset>, minX: Double, maxX: Double) {
    var previous = Offset.Zero
    AnimationState(Offset.VectorConverter, Offset.Zero, Offset(velocity.x, velocity.y)).animateDecay(decay) {
        val delta = value - previous
        previous = value
        val room = (if (delta.x > 0) maxX - camera.scrollX else minX - camera.scrollX).toFloat()
        val dx = if (delta.x > 0) min(delta.x, max(0f, room)) else max(delta.x, min(0f, room))
        val moved = scrollBy(dx, delta.y)
        // Stopped at the ends of the document, or of the row, in every direction it was moving.
        if (abs(moved.x) < STOPPED && abs(moved.y) < STOPPED && delta.getDistance() >= STOPPED) cancelAnimation()
    }
}

/** The page [DocumentCanvasState.currentPage] would be with the camera at [progress] (0 to 1) of the way through the document. */
fun DocumentCanvasState.pageAtProgress(progress: Float): Int {
    // Where the camera is, the reader is on the page they went to, even if another is across the middle.
    val layout = layout?.takeIf { progress != this@pageAtProgress.progress } ?: return currentPage
    val (start, end) = layout.scrollEnds(camera, viewport)
    val fraction = progress.coerceIn(0f, 1f).let { if (layout.runsBackwards) 1f - it else it }
    return layout.pageShownBy(camera.along(layout, start + (end - start) * fraction), viewport)
}

/**
 * The page to go to when an adjustable control asks for [page], as TalkBack does for the one after or before the current
 * page: the first page of its row, or of the next row in that direction if the current page is in the same one, where the
 * document would not move. The current page if there is none left.
 */
internal fun DocumentCanvasState.pageToTurnTo(page: Int): Int {
    val layout = layout ?: return page
    val current = currentPage
    if (page == current) return current
    val asked = layout.rowOf(page.coerceIn(0, layout.pageCount - 1))
    val row = if (asked != layout.rowOf(current)) asked else asked + if (page > current) 1 else -1
    return if (row in 0 until layout.rowCount) layout.pagesOf(row).first else current
}

/** The place just below the top bars' room: lower than where [atRow] and [atPoint] put the place gone to. */
private fun DocumentLayout.topOfScreen(camera: Camera, viewport: Viewport): PagePoint {
    val y = (camera.scrollY + viewport.topPadding) / camera.zoom + gap
    val page = pageAt((camera.visibleLeft() + camera.visibleRight(viewport)) / 2, y)
    return PagePoint(page, max(0.0, (y - top(page)) / fitZoom(page)).toFloat())
}

/** How far the document is scrolled along its flow, in screen pixels: down, or across in paged flow. */
internal val DocumentCanvasState.scrollOffset: Double
    get() = layout?.let { camera.along(it) } ?: 0.0

/** Where [Camera] is along the layout's axis: its vertical scroll in continuous flow, horizontal in paged flow. */
private fun Camera.along(layout: DocumentLayout): Double =
    if (layout.axis == DocumentLayout.Axis.Vertical) scrollY else scrollX

private fun Camera.along(layout: DocumentLayout, value: Double): Camera =
    if (layout.axis == DocumentLayout.Axis.Vertical) copy(scrollY = value) else copy(scrollX = value)

/** The scroll offsets along the axis at the start and the end of the document with [camera]'s zoom. */
private fun DocumentLayout.scrollEnds(camera: Camera, viewport: Viewport): Pair<Double, Double> =
    camera.along(this, -Double.MAX_VALUE).clamped(this, viewport).along(this) to
        camera.along(this, Double.MAX_VALUE).clamped(this, viewport).along(this)

/** In paged flow right to left the first page is at the far end, so progress runs against the scroll offset. */
private val DocumentLayout.runsBackwards: Boolean
    get() = axis == DocumentLayout.Axis.Horizontal && mode.rightToLeft

/**
 * The page the reader is on with [camera]: the one across the middle of the screen; at the very start the first page
 * on screen, and at the very end the last one.
 */
private fun DocumentLayout.pageShownBy(camera: Camera, viewport: Viewport): Int {
    val visible = pagesIn(camera.visibleLeft(), camera.visibleTop(), camera.visibleRight(viewport), camera.visibleBottom(viewport))
    val (start, end) = scrollEnds(camera, viewport)
    val along = camera.along(this)
    val atFirst = if (runsBackwards) along >= end else along <= start
    val atLast = if (runsBackwards) along <= start else along >= end
    return when {
        atFirst && visible.isNotEmpty() -> visible.first()
        atLast && visible.isNotEmpty() -> visible.last()
        else -> pageAt(
            (camera.visibleLeft() + camera.visibleRight(viewport)) / 2,
            (camera.visibleTop() + camera.visibleBottom(viewport)) / 2
        )
    }
}

/**
 * A canvas state that keeps its position across configuration changes, as [saver] does; a new [key] (another document)
 * starts at [start], and so does one that [saver] does not restore.
 */
@Composable
fun rememberDocumentCanvasState(
    key: Any,
    saver: Saver<DocumentCanvasState, List<Any>> = DocumentCanvasState.Saver,
    start: () -> CameraAnchor,
): DocumentCanvasState = rememberSaveable(key, saver = saver) { DocumentCanvasState(start()) }
