// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.text.Normalizer

/**
 * In-memory [DocumentEngine] for fast JVM tests. It passes the same `DocumentEngineContract` as the real engine.
 *
 * It opens only sources made by [FakeDocument.asSource]; any other source fails with [OpenFailure.Unreadable].
 * Tests can observe and steer it:
 * - [renderRequests] lists every render request in order.
 * - [beforeRender] runs inside each render before pixels are produced, so a test can hold renders back to test
 *   cancellation or ordering.
 * - [beforeTextBlocks] does the same for text blocks, which the real engine reads without interruption.
 * - [beforeTextLayout] does the same for text layouts.
 * - [beforeSearch] does the same for the search of a page.
 * - [simulateEngineDeath] makes every open session fail like a crashed engine process.
 * - [assertNoLeaks] fails if a session or rendered pixels were not closed.
 */
class FakeDocumentEngine : DocumentEngine {
    private val lock = Any()
    private var generation = 0
    private val openSessions = mutableListOf<FakeSession>()
    private val openPixels = mutableListOf<FakeRenderedPixels>()
    private val requests = mutableListOf<RenderRequest>()

    /** Runs inside every render, after argument checks and before pixels are produced. */
    @Volatile
    var beforeRender: suspend (RenderRequest) -> Unit = {}

    /** Runs inside every reading of text blocks. */
    @Volatile
    var beforeTextBlocks: suspend (PageIndex) -> Unit = {}

    /** Runs inside every reading of a text layout. */
    @Volatile
    var beforeTextLayout: suspend (PageIndex) -> Unit = {}

    /** Runs inside every search of a page. */
    @Volatile
    var beforeSearch: suspend (PageIndex) -> Unit = {}

    /** Every render request received so far, in order, including failed and cancelled ones. */
    val renderRequests: List<RenderRequest> get() = synchronized(lock) { requests.toList() }

    val openSessionCount: Int get() = synchronized(lock) { openSessions.size }

    val openRenderedPixelsCount: Int get() = synchronized(lock) { openPixels.size }

    override suspend fun open(source: DocumentSource, password: DocumentPassword?): OpenResult {
        currentCoroutineContext().ensureActive()
        val fakeSource = source as? FakeDocumentSource
        val document = fakeSource?.document
        val required = document?.password
        // Like a real engine, a document opened with its owner's password may do everything.
        val owner = required != null && password != null && password.value == document.ownerPassword
        return when {
            fakeSource == null || document == null -> OpenResult.Failed(OpenFailure.Unreadable)
            fakeSource.isClosed -> OpenResult.Failed(OpenFailure.ReadError)
            required != null && password == null -> OpenResult.PasswordRequired
            required != null && password?.value != required && !owner -> OpenResult.IncorrectPassword
            else -> {
                val opened = if (owner) document.copy(security = document.security.copy(denied = emptySet())) else document
                OpenResult.Opened(synchronized(lock) { FakeSession(opened, generation).also(openSessions::add) })
            }
        }
    }

    /**
     * Acts as if the engine process crashed: every session open now throws [EngineDiedException].
     * Like the real engine, the next [open] works again.
     */
    fun simulateEngineDeath() {
        synchronized(lock) { generation++ }
    }

    /** Throws [AssertionError] if any session or rendered pixels are still open. */
    fun assertNoLeaks() {
        val (sessions, pixels) = synchronized(lock) { openSessions.size to openPixels.size }
        if (sessions != 0 || pixels != 0) {
            throw AssertionError("Leaked $sessions open session(s) and $pixels unclosed RenderedPixels")
        }
    }

    private inner class FakeSession(private val document: FakeDocument, private val generation: Int) : DocumentSession {
        @Volatile
        private var closed = false

        override val info: DocumentInfo =
            DocumentInfo(document.pages.size, document.metadata, document.repaired, document.version, document.security)

        override suspend fun pageSize(page: PageIndex): PageSize {
            val fake = pageOf(page)
            if (fake.unloadable) throw DocumentDamagedException(page)
            return fake.size
        }

        override suspend fun pageSizes(first: PageIndex, count: Int): List<PageSize?> {
            currentCoroutineContext().ensureActive()
            checkUsable()
            DocumentSession.requirePageRange(first, count, document.pages.size)
            return document.pages.subList(first.value, first.value + count).map { if (it.unloadable) null else it.size }
        }

        override suspend fun render(request: RenderRequest): RenderedPixels {
            val page = contentOf(request.page)
            require(request.fitsInside(page.size)) { "Region ${request.region} is outside the page at zoom ${request.zoom}" }
            synchronized(lock) { requests += request }
            beforeRender(request)
            currentCoroutineContext().ensureActive()
            checkUsable()
            val pixels = FakeRenderedPixels(request.region.width, request.region.height, paint(page, request))
            synchronized(lock) { openPixels += pixels }
            return pixels
        }

        override suspend fun text(page: PageIndex): String = contentOf(page).text.joinToString("\n") { it.text }

        /**
         * One text block per text run, as a simple page of separate lines would have; the boxes that are pictures, in the
         * order they are painted.
         */
        override suspend fun areas(page: PageIndex, kind: PageAreaKind): List<Rect> {
            val content = contentOf(page)
            val areas = when (kind) {
                PageAreaKind.TextBlocks -> {
                    beforeTextBlocks(page)
                    content.text.map { it.bounds }
                }
                PageAreaKind.Pictures -> content.boxes.filter { it.isPicture }.map { it.bounds }
            }
            return areas.take(kind.max)
        }

        override suspend fun textLayout(page: PageIndex): TextLayout {
            val content = contentOf(page)
            beforeTextLayout(page)
            return layoutOf(content.text)
        }

        override suspend fun search(page: PageIndex, query: SearchQuery): List<SearchHit> {
            val content = contentOf(page)
            beforeSearch(page)
            return content.text.flatMap { run -> hitsIn(run, query) }.take(SearchHit.MAX_ON_PAGE)
        }

        override suspend fun links(page: PageIndex): List<Link> = contentOf(page).links

        override suspend fun outline(): List<OutlineItem> {
            checkUsable()
            return document.outline
        }

        override suspend fun pageLabels(): PageLabels {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return PageLabels.of(document.pageLabels, document.pages.size)
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                openSessions -= this
            }
        }

        private suspend fun pageOf(index: PageIndex): FakePage {
            currentCoroutineContext().ensureActive()
            checkUsable()
            require(index.value < document.pages.size) { "$index is outside the document (${document.pages.size} pages)" }
            return document.pages[index.value]
        }

        private suspend fun contentOf(index: PageIndex): FakePage {
            val page = pageOf(index)
            if (page.damaged || page.unloadable) throw DocumentDamagedException(index)
            return page
        }

        private fun checkUsable() {
            check(!closed) { "The session is closed" }
            if (generation != this@FakeDocumentEngine.currentGeneration()) throw EngineDiedException()
        }
    }

    private fun currentGeneration(): Int = synchronized(lock) { generation }

    private inner class FakeRenderedPixels(
        override val width: Int,
        override val height: Int,
        private val buffer: ByteBuffer,
    ) : RenderedPixels {
        override val rowBytes: Int = width * BYTES_PER_PIXEL

        @Volatile
        private var closed = false

        override val pixels: ByteBuffer
            get() {
                check(!closed) { "RenderedPixels is closed" }
                return buffer.asReadOnlyBuffer()
            }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                openPixels -= this
            }
        }
    }

    private companion object {
        const val BYTES_PER_PIXEL = 4

        /**
         * Paints the requested region: paper first, then boxes, sampling each pixel at its center.
         * Uses absolute writes so the buffer stays at position 0.
         */
        fun paint(page: FakePage, request: RenderRequest): ByteBuffer {
            val region = request.region
            val buffer = ByteBuffer.allocate(region.width * region.height * BYTES_PER_PIXEL)
            var index = 0
            for (y in 0 until region.height) {
                val pageY = (region.top + y + 0.5f) / request.zoom
                for (x in 0 until region.width) {
                    val point = Point((region.left + x + 0.5f) / request.zoom, pageY)
                    val color = page.boxes.lastOrNull { point in it.bounds }?.color ?: page.paperColor
                    putPremultipliedRgba(buffer, index, color)
                    index += BYTES_PER_PIXEL
                }
            }
            return buffer
        }

        fun putPremultipliedRgba(buffer: ByteBuffer, index: Int, argb: Int) {
            val alpha = argb ushr 24
            fun premultiply(channel: Int): Byte = ((channel * alpha + 127) / 255).toByte()
            buffer.put(index, premultiply(argb shr 16 and 0xFF))
            buffer.put(index + 1, premultiply(argb shr 8 and 0xFF))
            buffer.put(index + 2, premultiply(argb and 0xFF))
            buffer.put(index + 3, alpha.toByte())
        }

        /** Each run as a line, its characters equally wide; those of right-to-left runs follow each other to the left. */
        fun layoutOf(runs: List<FakeTextRun>): TextLayout {
            val builder = TextLayout.Builder()
            for (run in runs) {
                val bounds = run.bounds
                val width = bounds.width / run.text.length
                run.text.forEachIndexed { index, char ->
                    val left = if (run.rightToLeft) bounds.right - (index + 1) * width else bounds.left + index * width
                    val quad = Quad.of(Rect(left, bounds.top, left + width, bounds.bottom))
                    builder.append(char.code, if (run.rightToLeft) quad.reversed() else quad)
                }
                builder.endLine()
            }
            return builder.build()
        }

        fun hitsIn(run: FakeTextRun, query: SearchQuery): List<SearchHit> {
            val charWidth = run.bounds.width / run.text.length
            val text = if (query.matchCase) run.text else withoutAccents(run.text)
            val wanted = if (query.matchCase) query.text else withoutAccents(query.text)
            return generateSequence(text.indexOf(wanted, ignoreCase = !query.matchCase)) { start ->
                text.indexOf(wanted, startIndex = start + wanted.length, ignoreCase = !query.matchCase)
            }.takeWhile { it >= 0 }.filter { !query.wholeWords || isWhole(text, it, it + wanted.length) }.map { start ->
                val end = start + wanted.length
                val left = run.bounds.left + start * charWidth
                val rect = Rect(left, run.bounds.top, left + wanted.length * charWidth, run.bounds.bottom)
                SearchHit(listOf(Quad.of(rect)), SearchExcerpt.of(run.text, start, end))
            }.toList()
        }

        /** Each letter as its base letter, so positions stay the same. */
        fun withoutAccents(
            text: String
        ): String = text.map { Normalizer.normalize(it.toString(), Normalizer.Form.NFD).first() }.joinToString("")

        fun isWhole(text: String, start: Int, end: Int): Boolean {
            val goesOnBefore = start > 0 && text[start - 1].isLetterOrDigit() && text[start].isLetterOrDigit()
            val goesOnAfter = end < text.length && text[end].isLetterOrDigit() && text[end - 1].isLetterOrDigit()
            return !goesOnBefore && !goesOnAfter
        }
    }
}
