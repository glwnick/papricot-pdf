// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.feature.viewer.canvas.NextRender.WholeWhenIdle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

/** Turns rendered pixels into an image the canvas can draw. */
fun interface ImageFactory<I : Any> {
    fun create(pixels: RenderedPixels): I

    /** Frees the memory of [image], which is not drawn again. What was drawn with it stays as it is. */
    fun free(image: I): Unit = Unit
}

/**
 * Makes an image from [pixels] on [dispatcher], closes them, and hands it to [keep], which says whether it took it. One
 * that was not taken is freed, also when the caller is cancelled while it is being made.
 */
internal suspend fun <I : Any> ImageFactory<I>.createFrom(pixels: RenderedPixels, dispatcher: CoroutineDispatcher, keep: (I) -> Boolean) {
    // Not the result of withContext: that is lost when the caller is cancelled.
    var made: I? = null
    try {
        try {
            withContext(dispatcher) { made = create(pixels) }
        } finally {
            pixels.close()
        }
        if (made?.let(keep) == true) made = null
    } finally {
        made?.let(::free)
    }
}

/**
 * Renders what the view needs, into a [PageImageCache] (ADR 0009).
 *
 * [update] hands it the newest [RenderPlan]; it cancels renders the plan no longer has, starts the most important
 * missing images, at most [MAX_IN_FLIGHT] at a time, and stops planning ahead where the images would not fit the
 * cache's budget.
 * A page is rendered only once its size is known ([learnSizes]) and the plan has it right: the canvas lays pages out
 * with an estimate until then (`ShownDocument`), and the engine refuses to render outside a page.
 * Nothing planned ahead starts while a visible page is still waiting for its base image.
 * Thumbnails ([updateThumbnails], ADR 0020) come after all of that, and stop for a visible page that waits.
 * Images are made from the engine's pixels on [imageDispatcher].
 *
 * Once an edit moved pages, [movePages] takes the images with them (docs/adr/0065-following-pages.md); while one is on its
 * way, [session] holds back what it rendered, as it may show another page than its number said when it was asked for.
 *
 * After an edit, [redraw] renders again the images it changed (ADR 0035), drawing the old ones until then.
 *
 * Every function is called on the main thread, and [scope] must run its coroutines there. Compose reads [generation],
 * [damagedPages] and [isViewComplete], so a change redraws the canvas, and [thumbnailGeneration] for the thumbnails.
 */
class PageRenderer<I : Any>(
    private val session: DocumentSession,
    private val images: ImageFactory<I>,
    private val scope: CoroutineScope,
    budgetBytes: Long,
    private val imageDispatcher: CoroutineDispatcher,
    private val onEngineDied: () -> Unit,
) {
    val cache = PageImageCache<I>(budgetBytes, images::free)

    /** Changes whenever an image arrives or a page turns out to be damaged. */
    var generation: Int by mutableIntStateOf(0)
        private set

    /** Changes whenever a thumbnail arrives, so that the panel is drawn again and the document is not. */
    var thumbnailGeneration: Int by mutableIntStateOf(0)
        private set

    /** Changes whenever pages move ([movePages]), after which the renderer needs new plans, equal to the last ones or not. */
    var pageMoves: Int by mutableIntStateOf(0)
        private set

    /** Pages that could not be rendered because they are damaged. */
    var damagedPages: Set<Int> by mutableStateOf(emptySet())
        private set

    /** True once every visible page of the latest plan has its base image or is known to be damaged. */
    var isViewComplete: Boolean by mutableStateOf(false)
        private set

    /** How many images the view on screen needs: what trimming memory keeps while the app is shown, thumbnails aside. */
    val requiredCount: Int get() = plan.requiredCount

    private var plan = RenderPlan.EMPTY
    private var thumbnails = RenderPlan.EMPTY
    private val firstView = CompletableDeferred<Unit>()

    /** Who waits in [awaitViewReady]; let go by [schedule] as the view is complete, at once rather than at a frame. */
    private val viewWaiters = Waiters()
    private val sizesWanted = CompletableDeferred<Unit>()
    private var sizes = arrayOfNulls<PageSize>(session.pageCount)
    private val inFlight = RenderJobs(scope, MAX_IN_FLIGHT) { key ->
        if (key.isThumbnail) thumbnailGeneration++ else generation++
        schedule()
    }
    private var closed = false

    /** Whether nothing is rendered until [resume]. */
    private var paused = false

    /**
     * The view memory was last trimmed for: until the reader moves on from it, only what it shows is rendered, so the
     * memory given back is not taken right back by the pages ahead.
     */
    private var trimmedView: Set<PageImageKey>? = null

    /** Renders for [plan] from now on. */
    fun update(plan: RenderPlan) {
        if (closed) return
        this.plan = plan
        if (trimmedView != null && plan.required.mapTo(HashSet()) { it.key } != trimmedView) trimmedView = null
        schedule()
    }

    /** Renders these [thumbnails] too, whenever the document itself needs nothing; those required are on screen. */
    fun updateThumbnails(thumbnails: RenderPlan) {
        if (closed) return
        this.thumbnails = thumbnails
        schedule()
    }

    /** Returns once the first view has been complete, so work that can wait does not delay it. */
    suspend fun awaitFirstView() = firstView.await()

    /**
     * Returns once every visible page has its image as the document is now, which the next frame draws: as soon as the
     * last one arrives, where watching [isViewComplete] learns of it only at a frame. Returns at once after [close].
     */
    suspend fun awaitViewReady() {
        if (!isViewComplete && !closed) viewWaiters.await()
    }

    /**
     * Returns once the sizes not read yet are the next thing to do: the first view has been complete, or it waits for
     * the size of a page in it, because the reader went on to that page before.
     */
    suspend fun awaitSizesWanted() = sizesWanted.await()

    /**
     * The pages from [first] have these [sizes]; null for one too damaged to load, which is never rendered. Told before
     * the canvas lays the pages out with them.
     */
    fun learnSizes(first: Int, sizes: List<PageSize?>) {
        sizes.forEachIndexed { index, size -> this.sizes[first + index] = size }
        val damaged = sizes.indices.filter { sizes[it] == null }.map { first + it }
        if (!damagedPages.containsAll(damaged)) {
            damagedPages = damagedPages + damaged
            generation++
        }
        schedule()
    }

    /**
     * Gives memory back: everything except what is on screen when the app is only hidden, everything when it is in the
     * background. What is on screen is rendered again: at once, or with [pause], for an app that is hidden, after
     * [resume], since rendering it there would take the memory right back. Pages ahead wait until the reader moves on.
     */
    fun trimMemory(everything: Boolean, pause: Boolean = false) {
        paused = paused || pause
        trimmedView = plan.required.mapTo(HashSet()) { it.key }
        if (everything) cache.clear() else cache.retainOnly((plan.required + thumbnails.required).mapTo(HashSet()) { it.key })
        generation++
        thumbnailGeneration++
        schedule()
    }

    /** Renders again after [trimMemory] paused it: the document is on screen. */
    fun resume() {
        if (!paused) return
        paused = false
        schedule()
    }

    /**
     * Renders again the images that show what [changes] changed, the visible ones first, as for any image missing; until
     * each new one arrives, its old one is drawn. Where little of an image changed, only that part is rendered and drawn
     * over it ([PageImageCache.nextRender]). Renders of those pages already on their way began before the change and
     * are started again.
     */
    fun redraw(changes: List<PageChange>) {
        if (closed) return
        val pages = changes.mapTo(HashSet()) { it.page.value }
        for (change in changes) {
            for (area in change.areas) {
                val _ = cache.markStale(change.page.value, area)
            }
        }
        inFlight.cancel { it.page in pages }
        // The view is complete again only once its new images are drawn.
        schedule()
    }

    /**
     * The pages moved: each image goes to where [placeOf] says its page is now, or is let go of where that is null, and
     * [sizes] are the pages' sizes now, null for those not known. Renders on their way are given up.
     */
    fun movePages(sizes: List<PageSize?>, placeOf: (page: Int) -> Int?) {
        if (closed) return
        inFlight.cancel { true }
        cache.movePages(placeOf)
        this.sizes = sizes.toTypedArray()
        damagedPages = damagedPages.mapNotNullTo(HashSet(), placeOf)
        // What was planned for the pages as they were; the canvas and the thumbnails plan again as they lay out the new ones.
        plan = RenderPlan.EMPTY
        thumbnails = RenderPlan.EMPTY
        trimmedView = null
        pageMoves++
        generation++
        thumbnailGeneration++
        schedule()
    }

    /** Stops all work; the session can be closed afterwards. */
    fun close() {
        closed = true
        viewWaiters.release()
        inFlight.cancel { true }
        cache.clear()
    }

    /** Whether there is nothing left to render for this image: it is in the cache as the page is now, or its page is damaged. */
    private val PlannedImage.isDone: Boolean get() = cache.isFresh(key) || key.page in damagedPages

    private fun schedule() {
        if (closed) return
        val affordable = when {
            paused -> emptyList()
            trimmedView != null -> plan.required + thumbnails.required
            else -> affordable(plan, thumbnails, cache.budgetBytes)
        }
        val wanted = affordable.mapTo(HashSet()) { it.key }
        // Until the pages on screen are drawn, they have the engine to themselves: nothing planned ahead competes.
        val viewPending = plan.required.any { !it.isDone }
        inFlight.cancel { it !in wanted || viewPending && it.isThumbnail }
        // While paused, what was kept is all there is.
        if (!paused) cache.trim(wanted)
        startRenders(affordable, viewPending)
        isViewComplete = plan.hasView && plan.required.all { it.isDone }
        if (isViewComplete) {
            firstView.complete(Unit)
            viewWaiters.release()
        }
        if (isViewComplete || plan.required.any { !it.isDone && sizes[it.key.page] == null }) sizesWanted.complete(Unit)
    }

    /**
     * Starts rendering the [affordable] images missing, only those of the view while it is [viewPending]; once nothing
     * is missing, those with several patches are rendered whole again (ADR 0048). A page waits for its size.
     */
    private fun startRenders(affordable: List<PlannedImage>, viewPending: Boolean) {
        val required = plan.required.mapTo(HashSet()) { it.key }
        val missing = affordable.filter { it.key !in inFlight && !it.isDone }
        val next = when {
            viewPending -> missing.filter { it.key in required }
            missing.isEmpty() && !paused -> affordable.filter { it.key !in inFlight && cache.nextRender(it.key) == WholeWhenIdle }
            else -> missing
        }
        inFlight.start(next.filter { sizes[it.key.page] == it.pageSize }, ::render)
    }

    private suspend fun render(image: PlannedImage) {
        val key = image.key
        val job = currentCoroutineContext().job
        // A stale image changed in a small part has only that part rendered again (ADR 0048).
        val patch = (cache.nextRender(key) as? NextRender.Patch)?.region
        val request = if (patch == null) image.request else RenderRequest(image.request.page, image.request.zoom, patch)
        try {
            images.createFrom(session.render(request), imageDispatcher) { created ->
                inFlight.finish(key, job) {
                    if (patch == null) {
                        cache.put(key, created, image.bytes, image.request.region)
                    } else {
                        cache.patch(key, created, patch.pixelCount * BYTES_PER_PIXEL, patch)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (expected: DocumentDamagedException) {
            val _ = inFlight.finish(key, job) {
                damagedPages = damagedPages + key.page
                // Also when its thumbnail was the first to find out.
                generation++
            }
        } catch (expected: EngineDiedException) {
            if (!closed) onEngineDied()
        } catch (e: IllegalStateException) {
            // The session was closed under a render that was already on its way; anything else is a bug.
            if (!closed) throw e
        }
    }

    companion object {
        /** Renders running at once: enough to keep the engine's cores busy, few enough to cancel quickly on a fling. */
        const val MAX_IN_FLIGHT: Int = 4
    }
}

/** The first images that fit [budget] together, and the first [always] in any case. */
private fun List<PlannedImage>.within(budget: Long, always: Int = 0): List<PlannedImage> {
    var bytes = 0L
    return filterIndexed { index, image ->
        bytes += image.bytes
        index < always || bytes <= budget
    }
}

/** Returns once the pages on screen are drawn, for work that goes on for long to let them go first. */
internal suspend fun PageRenderer<*>.awaitView() {
    if (!isViewComplete) snapshotFlow { isViewComplete }.first { it }
}

/** The thumbnails wanted now may take this fraction of the memory budget: one in four bytes. */
private const val THUMBNAIL_SHARE = 4

/**
 * What fits a cache of [budget] bytes: the visible pages' base images of [plan] always, then the [thumbnails]' share, then
 * the rest of the plan. In the order to render them, which puts the thumbnails last.
 */
private fun affordable(plan: RenderPlan, thumbnails: RenderPlan, budget: Long): List<PlannedImage> {
    val shown = thumbnails.images.within(budget / THUMBNAIL_SHARE)
    return plan.images.within(budget - shown.sumOf { it.bytes }, plan.requiredCount) + shown
}
