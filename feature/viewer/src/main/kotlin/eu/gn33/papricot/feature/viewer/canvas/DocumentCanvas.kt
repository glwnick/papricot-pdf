// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.feature.viewer.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Test tag of the canvas, also its resource id for UI Automator (benchmarks fling it). */
const val DOCUMENT_CANVAS_TAG: String = "document_canvas"

/**
 * The document as one continuous, zoomable column of pages (ADR 0009).
 *
 * Only the pages on screen are composed. Each draws its base image, scaled while the zoom changes, and the sharp tiles
 * the [renderer] has for it on top; a page with nothing rendered yet is blank paper of the right size. The canvas
 * plans renders on every change of the view and hands the plan to [renderer].
 *
 * Gestures: drag and fling to scroll, pinch to zoom, double tap to zoom in and back, mouse wheel to scroll (with Ctrl,
 * to zoom); keys come from [documentKeys] on the screen around it. [topInset] and [bottomInset] are the heights of the
 * bars the canvas draws under (see [Viewport]). [pageLabels] name pages for TalkBack. Without a [layoutMode] the canvas
 * chooses one for its own size.
 *
 * [tap] is what a single tap does (not one that stops a fling), also offered to TalkBack and to the Enter key when the
 * canvas has keyboard focus; [onMove] runs when a gesture or the mouse wheel starts moving the document. [links] make the
 * links on the pages work; without them, a tap on one is a tap on the page. [marks] are drawn over the pages, and
 * [selection] is the text the reader selects, with a long press and the handles at its ends (ADR 0023). While an
 * accessibility service is on, the [texts] of the pages on screen are in the accessibility tree, in reading order (ADR 0024).
 * [bottomCover] is what covers the document above its [bottomInset] for now (see [Viewport]). [focus] gives the canvas the
 * keyboard's focus, which it also takes when it appears. In a reading mode, pages are drawn in its [colors], with the
 * [pictures] on them in their own colors (ADR 0025). With [drawing], the pointers it takes draw strokes on the pages
 * instead (docs/adr/0038-annotate-mode.md). The [notes] on the pages open with a tap, a key or TalkBack
 * (docs/adr/0043-notes.md), and so do the form [fields] while the form is shown, whose text fields [filling] fills in
 * (docs/adr/0050-fill-mode.md).
 */
@Composable
fun DocumentCanvas(
    pageSizes: List<PageSize>,
    renderer: PageRenderer<ImageBitmap>,
    state: DocumentCanvasState,
    modifier: Modifier = Modifier,
    pageLabels: PageLabels = PageLabels.numbers(pageSizes.size),
    layoutMode: LayoutMode? = null,
    textBlocks: TextBlocksSource? = null,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    tap: CanvasTap? = null,
    onMove: () -> Unit = {},
    links: CanvasLinks? = null,
    marks: PageMarks? = null,
    selection: TextSelection? = null,
    texts: PageTextSource? = null,
    bottomCover: Dp = 0.dp,
    focus: FocusRequester = remember { FocusRequester() },
    colors: PageColors? = null,
    pictures: PagePicturesSource? = null,
    drawing: CanvasDrawing? = null,
    notes: CanvasNotes? = null,
    fields: CanvasFields? = null,
    filling: CanvasFilling? = null,
) {
    // The size is known while composing, so the first frame already lays out the pages and asks for their images.
    BoxWithConstraints(modifier) {
        val size = IntSize(constraints.maxWidth, constraints.maxHeight)
        val mode = layoutMode ?: with(LocalDensity.current) { defaultLayoutMode(size) }
        val viewport = with(LocalDensity.current) {
            Viewport(size.width, size.height, topInset.roundToPx(), bottomInset.roundToPx(), bottomCover.roundToPx())
        }
        LayOutPages(pageSizes, mode, viewport, state)
        val over = PageContents(links, marks, selection, texts, PageLook(colors, pictures), Tappable(notes, fields))
        CompositionLocalProvider(LocalPageColors provides colors) {
            // Annotate mode's own, which what covers the document knows; a layer of its own otherwise.
            val own = remember { InkLayer() }
            val ink = LocalInkLayer.current ?: own
            Pages(pageSizes, pageLabels, renderer, state, tap, onMove, textBlocks, over, focus, drawing, ink)
            // Over the pages while strokes can be drawn, and only then: the view costs memory and a surface of its own.
            if (drawing != null && drawing.tool == null) InkOverlay(ink)
            drawing?.typing?.let { typing ->
                TextBoxes(
                    state,
                    typing,
                    colors,
                    label = stringResource(R.string.viewer_text_box_field),
                    placeholder = stringResource(R.string.viewer_text_box_placeholder),
                )
            }
            filling?.let { FieldEditors(state, it, colors) }
            drawing?.selecting?.let { SelectionMenuPlace(state, it) }
            if (selection != null) SelectionHandles(selection, state)
        }
    }
}

/**
 * What a tap on the canvas does, and its [label] for TalkBack ("Show controls"). [before] tells which links it goes
 * before: what a tap on one of those does is this too.
 */
class CanvasTap(val label: String, val before: Links = Links.None, val action: () -> Unit) {
    /** [Large] ones cover most of the view and so leave the reader nowhere else to tap. */
    enum class Links { None, Large, All }
}

/** The colors of a reading mode the pages are drawn in, and the pictures on them, drawn in their own. */
private class PageLook(val colors: PageColors?, val pictures: PagePicturesSource?)

/** What opens with a tap on the pages: their notes, and their form's fields while it is filled in. */
private class Tappable(val notes: CanvasNotes?, val fields: CanvasFields?)

/** What is over the pages, besides their images, and how those look. */
private class PageContents(
    val links: CanvasLinks?,
    val marks: PageMarks?,
    val selection: TextSelection?,
    val texts: PageTextSource?,
    val look: PageLook,
    val tappable: Tappable,
) {
    val notes: CanvasNotes? get() = tappable.notes
    val fields: CanvasFields? get() = tappable.fields
    val colors: PageColors? get() = look.colors
    val pictures: PagePicturesSource? get() = look.pictures
}

/** The pages on screen, placed by the camera, and the gestures that move it. */
@Composable
private fun Pages(
    pageSizes: List<PageSize>,
    pageLabels: PageLabels,
    renderer: PageRenderer<ImageBitmap>,
    state: DocumentCanvasState,
    tap: CanvasTap?,
    onMove: () -> Unit,
    textBlocks: TextBlocksSource?,
    over: PageContents,
    focus: FocusRequester,
    drawing: CanvasDrawing?,
    ink: InkLayer,
) {
    PlanRenders(renderer, state)
    val visible = rememberVisiblePages(state)
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Offset>()
    val scrollFactor = android.view.ViewConfiguration.get(LocalContext.current).scaledVerticalScrollFactor
    val shadow = LocalDensity.current.let { density -> remember(density) { PaperShadow(density) } }
    val touches = remember { TouchRecord() }
    val pageLinks = rememberPageLinks(over.links, renderer, state, visible, tap, touches, focus)
    val passages = rememberPassages(over.texts, renderer, visible, rememberIsAccessibilityOn())
    val paint = rememberPagePaint(over.colors, over.pictures, visible)
    ReadPageNotes(over.notes, renderer, visible)
    ReadPageFields(over.fields, renderer, visible)
    val currentTap by rememberUpdatedState(tap)
    val currentOnMove by rememberUpdatedState(onMove)
    // Where the reader is, for TalkBack while the bars with the page number are hidden.
    val position = pageCaption(state.currentPage, pageLabels)

    Layout(
        content = {
            for (page in visible.value) {
                key(page) {
                    val drawing = PageDrawing(page, pageSizes.size, pageSizes[page], paint)
                    Page(drawing, renderer, state, shadow, over.marks, over.selection) { geometry ->
                        PagePassages(page, passages, over.selection, geometry)
                        PageLinks(page, pageLinks, pageLabels, geometry) { passages.traversalIndexOf(page, it) }
                        over.notes?.let { notes -> PageNotes(page, notes, touches, geometry) { passages.traversalIndexOf(page, it) } }
                        over.fields?.let { fields -> PageFields(page, fields, touches, geometry) { passages.traversalIndexOf(page, it) } }
                    }
                }
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .drawStrokes(state, drawing, ink, touches, pageSizes, over.colors)
            .selectText(state, over.selection, visible, touches, renderer)
            .pointerInput(state) { dragAndPinch(state, scope, decay, touches) { currentOnMove() } }
            .pointerInput(state) {
                detectTapGestures(
                    onDoubleTap = { state.doubleTap(scope, it, textBlocks) },
                    onTap = { if (!touches.stoppedMotion) currentTap?.action?.invoke() },
                )
            }
            .pointerInput(state) { mouseWheel(state, scrollFactor) { currentOnMove() } }
            .keyboardFocus(state, tap, focus)
            .testTag(DOCUMENT_CANVAS_TAG)
            .scrollSemantics(state, position, tap),
        measurePolicy = remember(state) { pagePlacement(state) },
    )
}

/** Lays the pages out for [viewport]: margins by window width (docs/design.md section 2.1), reading width at most. */
@Composable
private fun LayOutPages(
    pageSizes: List<PageSize>,
    mode: LayoutMode,
    viewport: Viewport,
    state: DocumentCanvasState,
) {
    val density = LocalDensity.current
    val margin = with(density) { (if (viewport.width < MEDIUM_WIDTH.roundToPx()) COMPACT_MARGIN else MEDIUM_MARGIN).roundToPx() }
    val gap = with(density) { PAGE_GAP.roundToPx() }
    val maxPageWidth = with(density) { MAX_PAGE_WIDTH.roundToPx() }
    // Two pages side by side get twice the reading width; fit page and paged flow need the height between the bars.
    val readingWidth = max(1, min(viewport.width - 2 * margin, if (mode.twoPages) 2 * maxPageWidth + gap else maxPageWidth))
    val usesHeight = mode.fit == ZoomFit.Page || mode.flow == Flow.Paged
    val fitHeight = if (usesHeight) max(0, viewport.height - viewport.topPadding - viewport.bottomPadding - 2 * margin) else 0
    val frame = LayoutFrame(readingWidth, margin, gap, fitHeight, slotWidth = if (mode.flow == Flow.Paged) viewport.width else 0)
    val layout = remember(pageSizes, mode, frame) {
        if (viewport.width <= 0) null else DocumentLayout.arrange(pageSizes, mode, frame)
    }
    SideEffect { if (layout != null) state.setLayout(layout, viewport) }
}

/** Hands the [renderer] a new plan whenever the view, the layout or the damaged pages change. */
@Composable
private fun PlanRenders(renderer: PageRenderer<ImageBitmap>, state: DocumentCanvasState) {
    LaunchedEffect(renderer, state) {
        snapshotFlow {
            state.layout?.let { layout ->
                Triple(layout, RenderView(state.camera, state.viewport, !state.isZooming, state.direction), renderer.damagedPages)
            }
        }.collect { inputs ->
            val (layout, view, damaged) = inputs ?: return@collect
            renderer.update(RenderPlanner.plan(layout, view, damaged::contains))
        }
    }
}

/** Lets TalkBack and other accessibility services scroll the document, know where it is, and tap it. */
private fun Modifier.scrollSemantics(state: DocumentCanvasState, position: String, tap: CanvasTap?): Modifier = semantics {
    stateDescription = position
    if (tap != null) {
        onClick(label = tap.label) {
            tap.action()
            true
        }
    }
    verticalScrollAxisRange = ScrollAxisRange(
        value = { (state.camera.scrollY - state.viewport.minScrollY).toFloat() },
        maxValue = { state.maxScroll().y },
    )
    horizontalScrollAxisRange = ScrollAxisRange(value = { max(0.0, state.camera.scrollX).toFloat() }, maxValue = { state.maxScroll().x })
    scrollBy { x, y ->
        val moved = state.scrollBy(x, y)
        moved.x != 0f || moved.y != 0f
    }
}

/** Which [page] of [pageCount] to draw, of [size], with the [paint] of a reading mode. */
private class PageDrawing(val page: Int, val pageCount: Int, val size: PageSize, val paint: PagePaint?)

/** One page on screen: paper with its shadow, the images rendered for it, what it says to TalkBack, and what is [over] it. */
@Composable
private fun Page(
    drawing: PageDrawing,
    renderer: PageRenderer<ImageBitmap>,
    state: DocumentCanvasState,
    shadow: PaperShadow,
    marks: PageMarks?,
    selection: TextSelection?,
    over: @Composable (geometry: () -> PageGeometry) -> Unit,
) {
    val page = drawing.page
    val pageCount = drawing.pageCount
    val geometry by remember(page, state) {
        derivedStateOf { state.layout?.let { PageGeometry.of(it, state.camera, state.viewport, page) } ?: PageGeometry.NONE }
    }
    // Read in composition, so the description changes when the page's first image arrives.
    renderer.generation
    val damaged = page in renderer.damagedPages
    val shown = renderer.cache.keysOf(page).any { it.isBase }
    val description = when {
        damaged -> stringResource(R.string.viewer_page_damaged, page + 1)
        shown -> stringResource(R.string.viewer_page_of, page + 1, pageCount)
        else -> stringResource(R.string.viewer_page_loading, page + 1)
    }
    // Paper: square corners, a soft shadow and nothing drawn over the page's own pixels (docs/design.md, section 3.3).
    // The node is larger than the page by the shadow's room on every side; the page itself is clipped inside it.
    val paper = Modifier
        .layoutId(page)
        .drawBehind { with(shadow) { drawAroundPage() } }
        .padding(PAPER_SHADOW_ROOM)
        .clipToBounds()
        .semantics {
            contentDescription = description
            // Its text and links are read in its own order, and pages one after the other.
            isTraversalGroup = true
            traversalIndex = page.toFloat()
        }
    if (damaged) {
        // At the top, so the message shows as soon as the page scrolls into view, as a page's first line would.
        Box(paper.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.TopCenter) {
            Text(
                text = description,
                modifier = Modifier
                    .widthIn(max = 400.dp)
                    .padding(32.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    } else {
        val marked = rememberMarks(page, marks)
        val selected = remember(page, selection) { derivedStateOf { selection?.areasOn(page).orEmpty() } }
        val selectionColor = onPaperColor().copy(alpha = SELECTION_ALPHA)
        Box(
            paper.drawBehind {
                drawPage(drawing, geometry, renderer)
                drawMarks(marked.value, geometry)
                drawSelection(selected.value, geometry, selectionColor)
            },
        ) { over { geometry } }
    }
}

/**
 * Draws what the [renderer] has for the page. Rendered images are opaque (the engine starts every render from white
 * paper), so the paper is filled only while no base image covers the page, and an image drawn pixel for pixel skips
 * filtering: every pixel the GPU does not have to fill keeps scrolling smooth on slow phones.
 *
 * In a reading mode the images go through its color filter, and are drawn again as they are where the page has pictures
 * (ADR 0025); until those are known, the page is paper.
 */
private fun DrawScope.drawPage(drawing: PageDrawing, geometry: PageGeometry, renderer: PageRenderer<ImageBitmap>) {
    // Subscribes the drawing to new images.
    renderer.generation
    val page = drawing.page
    val paint = drawing.paint
    val cache = renderer.cache
    val rendered = cache.keysOf(page)
    // The thumbnail stands in until the page's own image is there (ADR 0020).
    val whole = rendered.any { it.isBase }
    val keys = rendered.filterNot { whole && it.isThumbnail }.sortedWith(compareBy({ drawOrder(it, geometry.viewZoom) }, { it.zoom }))
    val pictures = paint?.keptOn(page, drawing.size)
    val waitsForPictures = paint != null && pictures == null
    if (waitsForPictures || keys.none { it.isBase || it.isThumbnail }) drawRect(paint?.let { Color(it.colors.paper) } ?: Color.White)
    if (waitsForPictures) return
    drawImages(keys, cache, geometry, paint?.filter)
    for (picture in pictures.orEmpty()) {
        val area = geometry.coverOf(picture)
        if (area.isEmpty) continue
        clipRect(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat()) {
            drawImages(keys, cache, geometry, filter = null)
        }
    }
}

/** Draws the images of [keys] from [cache] where they belong on the page, through [filter] if there is one. */
private fun DrawScope.drawImages(
    keys: List<PageImageKey>,
    cache: PageImageCache<ImageBitmap>,
    geometry: PageGeometry,
    filter: ColorFilter?
) {
    translate(geometry.contentLeft.toFloat(), geometry.contentTop.toFloat()) {
        for (key in keys) {
            val image = cache[key] ?: continue
            val (offset, size) = if (key.isBase || key.isThumbnail) {
                IntOffset.Zero to IntSize(geometry.pageWidth, geometry.pageHeight)
            } else {
                val scale = geometry.pointScale / key.zoom
                val left = (key.column * RenderPlanner.TILE_SIZE * scale).roundToInt()
                val top = (key.row * RenderPlanner.TILE_SIZE * scale).roundToInt()
                val right = ((key.column * RenderPlanner.TILE_SIZE + image.width) * scale).roundToInt()
                val bottom = ((key.row * RenderPlanner.TILE_SIZE + image.height) * scale).roundToInt()
                IntOffset(left, top) to IntSize(right - left, bottom - top)
            }
            val exact = size.width == image.width && size.height == image.height
            val quality = if (exact) FilterQuality.None else FilterQuality.Low
            drawImage(image, dstOffset = offset, dstSize = size, colorFilter = filter, filterQuality = quality)
            // What changed since, in the image's own pixels, so each falls exactly on the pixels it replaces (ADR 0048).
            val patches = cache.patchesOf(key)
            withTransform({
                translate(offset.x.toFloat(), offset.y.toFloat())
                scale(size.width / image.width.toFloat(), size.height / image.height.toFloat(), pivot = Offset.Zero)
            }) {
                for (patch in patches) {
                    val at = IntOffset(patch.region.left, patch.region.top)
                    drawImage(patch.image, dstOffset = at, colorFilter = filter, filterQuality = quality)
                }
            }
        }
    }
}

/** The thumbnail first, then base images, then tiles at other zooms, then the sharp tiles on top. */
private fun drawOrder(key: PageImageKey, viewZoom: Float): Int = when {
    key.isThumbnail -> -1
    key.isBase -> 0
    RenderPlanner.isSharp(key.zoom, viewZoom) -> 2
    else -> 1
}

private fun DocumentCanvasState.maxScroll(): Offset {
    val current = layout ?: return Offset.Zero
    val end = Camera(camera.zoom, Double.MAX_VALUE, Double.MAX_VALUE).clamped(current, viewport)
    return Offset(max(0.0, end.scrollX).toFloat(), (end.scrollY - viewport.minScrollY).toFloat())
}

private val COMPACT_MARGIN = 16.dp

private val MEDIUM_MARGIN = 24.dp
private val MEDIUM_WIDTH = 600.dp

/** Twice the shadow's room, so a page's shadow never reaches the next page (and a jump can hide it, see goTo). */
private val PAGE_GAP = PAPER_SHADOW_ROOM * 2

/** Pages are laid out at most this wide (reading width, docs/design.md section 2.2); zooming makes them larger. */
private val MAX_PAGE_WIDTH = 840.dp
