// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEditing
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentForms
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.DocumentSigning
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.NewDocument
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.engine.api.PagesPlan
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.engine.api.SignReport
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger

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
 *
 * Edits change a copy of the document's annotations held by the session, with an undo history of whole pages; an
 * annotation made from points gets the bounds of its points, widened by half its border. Flattened annotations are
 * painted as part of their page; outline entries are added as the real engine adds them, each going to the top of its
 * page.
 * - [formScripts] says what the scripts of a form do while a field is filled, as the real engine tells it; none by default.
 * - [assertNoLeaks] fails if a session or rendered pixels were not closed.
 */
class FakeDocumentEngine : DocumentEngine {
    private val lock = Any()
    private var generation = 0
    private val openSessions = mutableListOf<FakeSession>()
    private val openPixels = mutableListOf<FakeRenderedPixels>()
    private val requests = mutableListOf<RenderRequest>()
    private val savedDocuments = FakeSavedDocuments()

    /** What the form's scripts do while a field is filled, given the reader's answers to their questions. */
    @Volatile
    var formScripts: (edit: DocumentEdit.FieldEdit, answers: List<ScriptButton>) -> ScriptOutcome = { _, _ -> ScriptOutcome.Nothing }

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

    /** Runs inside every look for hidden data. */
    @Volatile
    var beforeHiddenData: suspend () -> Unit = {}

    /** Runs before each document added to a new one, given its title. */
    @Volatile
    var beforeAdding: suspend (title: String?) -> Unit = {}

    /** How large a document compressed at a level is, as the real engine estimates and writes it. */
    @Volatile
    var compressedSize: suspend (CompressionLevel) -> Long = { FakeCompression.sizeOf(it) }

    /** How many new documents are not closed. */
    private var newDocuments = 0

    /** How many compressions are not closed. */
    private val openCompressions = AtomicInteger()

    private val added = mutableListOf<String>()

    /** The fonts documents were told of, in order. */
    val addedFonts: List<String> get() = synchronized(lock) { added.toList() }

    /** Every render request received so far, in order, including failed and cancelled ones. */
    val renderRequests: List<RenderRequest> get() = synchronized(lock) { requests.toList() }

    val openSessionCount: Int get() = synchronized(lock) { openSessions.size }

    val openRenderedPixelsCount: Int get() = synchronized(lock) { openPixels.size }

    override suspend fun open(source: DocumentSource, password: DocumentPassword?): OpenResult {
        currentCoroutineContext().ensureActive()
        if (source !is FakeDocumentSource) return openSaved(source, password)
        val fakeSource: FakeDocumentSource? = source
        val document = fakeSource?.document
        val required = document?.password
        // Like a real engine, a document opened with its owner's password may do everything.
        val owner = required != null && password != null && password.composed == document.ownerPassword
        return when {
            fakeSource == null || document == null -> OpenResult.Failed(OpenFailure.Unreadable)
            fakeSource.isClosed -> OpenResult.Failed(OpenFailure.ReadError)
            required != null && password == null -> OpenResult.PasswordRequired
            required != null && password?.composed != required && !owner -> OpenResult.IncorrectPassword
            else -> {
                val opened = if (owner) document.copy(security = document.security.copy(denied = emptySet())) else document
                OpenResult.Opened(synchronized(lock) { FakeSession(opened, generation).also(openSessions::add) })
            }
        }
    }

    override suspend fun create(target: WritableDocumentFile): NewDocument {
        currentCoroutineContext().ensureActive()
        val began = synchronized(lock) { generation }
        val made = FakeNewDocument(target, savedDocuments)
        synchronized(lock) { newDocuments++ }
        return object : NewDocument {
            private var closed = false

            override suspend fun add(source: DocumentSession, title: String?) {
                checkAlive()
                beforeAdding(title)
                made.add((source as FakeSession).pagesToCopy(), title)
            }

            override suspend fun finish() {
                checkAlive()
                made.finish()
            }

            private suspend fun checkAlive() {
                currentCoroutineContext().ensureActive()
                if (synchronized(lock) { generation } != began) throw EngineDiedException(null)
            }

            override fun close() {
                made.close()
                if (!closed) synchronized(lock) { newDocuments-- }
                closed = true
            }
        }
    }

    /** Opens a file a fake session saved, as a [FakeDocumentSource] of what it saved. */
    private suspend fun openSaved(source: DocumentSource, password: DocumentPassword?): OpenResult {
        val saved = try {
            savedDocuments.read(source)
        } catch (expected: IOException) {
            return OpenResult.Failed(OpenFailure.ReadError)
        } ?: return OpenResult.Failed(OpenFailure.Unreadable)
        return open(saved.asSource(source.name), password)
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
        val made = synchronized(lock) { newDocuments }
        if (made != 0) throw AssertionError("Leaked $made new document(s)")
        val compressions = openCompressions.get()
        if (sessions != 0 || pixels != 0 || compressions != 0) {
            throw AssertionError("Leaked $sessions open session(s) and $pixels unclosed RenderedPixels, $compressions compression(s)")
        }
    }

    private fun outcomeOf(edit: DocumentEdit.FieldEdit, scripts: FormScripts): ScriptOutcome =
        (scripts as? FormScripts.On)?.let { formScripts(edit, it.answers) } ?: ScriptOutcome.Nothing

    private inner class FakeSession(private val document: FakeDocument, private val generation: Int) : DocumentSession {
        @Volatile
        private var closed = false

        /** The pages as edits of the pages themselves left them; what else edits change is in the lists below. */
        @Volatile
        private var pages: List<FakePage> = document.pages

        override val pageCount: Int get() = pages.size

        override val info: DocumentInfo =
            DocumentInfo(
                document.pages.size,
                document.metadata,
                document.repaired,
                document.version,
                document.security,
                document.signatureCount,
                savedInFull = document.repaired || document.bytesBeforeHeader,
                fillableWidgetCount = document.pages.sumOf { page -> page.widgets.count { it.isFillable } },
                signableWidgetCount = document.pages.sumOf { page -> page.widgets.count { it.isSignable } },
                xfa = document.xfa,
                signedCount = document.signedCount,
                certification = document.certification,
            )

        /** Whether a save may append to the file, as MuPdfSession decides. */
        @Volatile
        private var appendable = !info.savedInFull

        /** What the file holds: the document as it was opened or last saved. */
        @Volatile
        private var onFile = document

        override suspend fun pageSize(page: PageIndex): PageSize {
            val fake = pageOf(page)
            if (fake.unloadable) throw DocumentDamagedException(page)
            return fake.size
        }

        override suspend fun pageSizes(first: PageIndex, count: Int): List<PageSize?> {
            currentCoroutineContext().ensureActive()
            checkUsable()
            DocumentSession.requirePageRange(first, count, pageCount)
            return pages.subList(first.value, first.value + count).map { if (it.unloadable) null else it.size }
        }

        override suspend fun render(request: RenderRequest): RenderedPixels {
            val page = contentOf(request.page)
            require(request.fitsInside(page.size)) { "Region ${request.region} is outside the page at zoom ${request.zoom}" }
            synchronized(lock) { requests += request }
            beforeRender(request)
            currentCoroutineContext().ensureActive()
            checkUsable()
            val drawn = page.copy(boxes = page.boxes + synchronized(edits) { flattenedByPage[request.page.value] })
            val pixels = FakeRenderedPixels(request.region.width, request.region.height, paint(drawn, annotationsOn(request.page), request))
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
            return synchronized(edits) { outline }
        }

        override suspend fun metadata(): DocumentMetadata {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return synchronized(edits) { metadata }
        }

        override suspend fun pageLabels(): PageLabels {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return synchronized(edits) { PageLabels.of(labels, pages.size) }
        }

        /** The annotations of each page as edits left them; guarded by [edits], as are the histories. */
        private val annotationsByPage: MutableList<List<Annotation>> = document.pages.mapTo(mutableListOf()) { it.annotations }

        /** The form widgets of each page as edits left them; guarded by [edits]. */
        private val widgetsByPage: MutableList<List<FormWidget>> = document.pages.mapTo(mutableListOf()) { it.widgets }

        /** What flattening drew on each page: the boxes of the annotations it flattened, painted after the page's own. */
        private val flattenedByPage: MutableList<List<FakeBox>> = document.pages.mapTo(mutableListOf()) { emptyList() }

        /** The outline as edits left it. */
        private var outline: List<OutlineItem> = document.outline

        /** What the document says of itself as edits left it. */
        private var metadata: DocumentMetadata = document.metadata

        /** What the document holds that its pages do not show, as edits and saves left it. */
        private var hiddenData: Map<HiddenData, Int> = document.hiddenData

        /** The page labels as edits of the pages left them. */
        private var labels: List<PageLabelRange> = document.pageLabels
        private val undoSteps = ArrayDeque<Step>()
        private val redoSteps = ArrayDeque<Step>()
        private var changed = false

        /** Whether the form was flattened when the document was last saved. */
        private var flattenedBefore = false
        private val savedFiles = mutableListOf<WritableDocumentFile>()
        private var nextId = maxOf(FIRST_NEW_ID, (document.pages.flatMap { it.annotations }.maxOfOrNull { it.id.value } ?: 0) + 1)
        private val edits = Any()

        override suspend fun annotations(page: PageIndex): List<Annotation> {
            contentOf(page)
            return annotationsOn(page).take(DocumentEditing.MAX_ANNOTATIONS)
        }

        fun annotationsOn(page: PageIndex): List<Annotation> = synchronized(edits) { annotationsByPage[page.value] }

        override suspend fun formWidgets(page: PageIndex): List<FormWidget> {
            contentOf(page)
            return synchronized(edits) { widgetsByPage[page.value] }.take(DocumentForms.MAX_WIDGETS)
        }

        override suspend fun countMissingFields(): Int {
            checkUsable()
            return synchronized(edits) { FakeForms.missing(widgetsByPage.flatten()) }
        }

        override suspend fun edit(edit: DocumentEdit, scripts: FormScripts): EditResult {
            if (edit !is DocumentEdit.PageEdit) return editDocument(edit)
            contentOf(edit.page)
            if (edit is DocumentEdit.FieldEdit) return editDocument(edit, outcomeOf(edit, scripts))
            val page = edit.page.value
            return synchronized(edits) {
                val before = annotationsByPage[page]
                val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
                var added: AnnotationId? = null
                val (after, areas) = when (edit) {
                    is DocumentEdit.AddAnnotation -> {
                        val id = AnnotationId(nextId++).also { added = it }
                        val content = shaped(edit.content)
                        (before + Annotation(id, content, created = now, modified = now)) to listOf(coverOf(content))
                    }
                    is DocumentEdit.AddStamp -> {
                        val id = AnnotationId(nextId++).also { added = it }
                        val content = FakeStamps.contentOf(edit)
                        (before + Annotation(id, content, created = now, modified = now)) to listOf(coverOf(content))
                    }
                    is DocumentEdit.ChangeAnnotation -> {
                        val index = indexIn(before, edit.page, edit.id)
                        val old = before[index]
                        require(edit.content.kind == old.content.kind) { "An annotation's kind cannot change" }
                        val content = shaped(edit.content)
                        before.toMutableList().apply { set(index, old.copy(content = content, modified = now)) } to
                            listOf(coverOf(old.content), coverOf(content))
                    }
                    else -> changed(before, FakeAnnotationChanges.of(edit, before), now) { content -> isShapedAgain(edit, content) }
                }
                // As the real engine: an eraser that reaches no ink, or a flattening of nothing, changes nothing, and leaves
                // no step to undo.
                val canChangeNothing = edit is DocumentEdit.EraseInk || edit is DocumentEdit.FlattenAnnotations
                if (canChangeNothing && after == before) return@synchronized EditResult(emptyList(), state())
                val flattened = if (edit is DocumentEdit.FlattenAnnotations) flattenedBoxes(before, after) else emptyList()
                val step = Step(
                    listOf(PageChange(edit.page, areas)),
                    Snapshot(mapOf(page to before), mapOf(page to flattenedByPage[page])),
                    Snapshot(mapOf(page to after), mapOf(page to flattenedByPage[page] + flattened)),
                )
                take(step)
                EditResult(step.changes, state(), added)
            }
        }

        /** Makes [edit], unless the form's scripts refuse it or ask something first, as their [outcome] says. */
        private suspend fun editDocument(edit: DocumentEdit, outcome: ScriptOutcome = ScriptOutcome.Nothing): EditResult {
            currentCoroutineContext().ensureActive()
            checkUsable()
            if (edit is DocumentEdit.PagesEdit) return synchronized(edits) { editPages(edit) }
            if (outcome.refused || outcome.question != null) return EditResult(emptyList(), editState(), scripts = outcome)
            return synchronized(edits) {
                val step = when (edit) {
                    is DocumentEdit.RemoveHiddenData, is DocumentEdit.ApplyRedactions ->
                        Step.takingOut(edit, holds, redactions, pagesWithFlattened)
                    DocumentEdit.FlattenAllAnnotations -> flattenAll()
                    is DocumentEdit.MarkForRedaction -> Step.ofMarks(edit, pages, annotationsByPage) { nextId++ }
                    is DocumentEdit.AddOutlineEntries -> {
                        require(edit.entries.all { it.page.value < pageCount }) { "An outline entry goes outside the document" }
                        outline.withEntries(edit)?.let { Step(emptyList(), Snapshot(outline = outline), Snapshot(outline = it)) }
                    }
                    is DocumentEdit.SetDetails -> Step.ofDetails(metadata, metadata.with(edit))
                    // As the real engine fills, resets and flattens forms ([FakeForms]); an edit that changes nothing is no step.
                    is DocumentEdit.FieldEdit, DocumentEdit.ResetForm, DocumentEdit.FlattenForm ->
                        FakeForms.make(edit, widgetsByPage, document.fieldDefaults)?.let { made ->
                            Step.ofWidgets(widgetsByPage, made, flattensForm = edit == DocumentEdit.FlattenForm)
                        }
                    is DocumentEdit.PageEdit, is DocumentEdit.PagesEdit -> error("An edit of pages: $edit")
                } ?: return@synchronized EditResult(emptyList(), state())
                take(step)
                EditResult(
                    step.changes,
                    state(),
                    outlineChanged = step.after.outline != null,
                    scripts = outcome,
                    detailsChanged = step.changesDetails,
                    hiddenDataRemoved = step.removesHiddenData,
                )
            }
        }

        private val redactions: FakeRedactions get() = FakeRedactions(pagesWithFlattened, metadata)

        override suspend fun pendingRedactions(withTitles: Boolean): PendingRedactions {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return synchronized(edits) { redactions.pending(withTitles) }
        }

        private val holds: FakeHiddenData
            get() {
                val leavesBehind = undoSteps.isNotEmpty() && !savesWithoutRemains
                return FakeHiddenData(pagesWithFlattened.pages, metadata, hiddenData, leavesBehind)
            }

        override suspend fun hiddenData(): Map<HiddenData, Int> {
            currentCoroutineContext().ensureActive()
            checkUsable()
            beforeHiddenData()
            return synchronized(edits) { holds.found() }
        }

        /** The pages with all that is on them, and what leads to them. */
        private val pagesNow: FakePages get() = FakePages(
            pages.mapIndexed { i, page -> page.copy(annotations = annotationsByPage[i], widgets = widgetsByPage[i]) },
            outline,
            labels,
        )

        /** As [pagesNow], with what was flattened part of the pages, so it goes and turns with them. */
        private val pagesWithFlattened: FakePages
            get() = pagesNow.let { now ->
                now.copy(pages = now.pages.mapIndexed { i, page -> page.copy(boxes = page.boxes + flattenedByPage[i]) })
            }

        private fun editPages(edit: DocumentEdit.PagesEdit): EditResult {
            val plan = PagesPlan.of(edit, pageCount)
            if (plan == null && edit !is DocumentEdit.RotatePages) return EditResult(emptyList(), state())
            val before = pagesWithFlattened
            val copied = mutableListOf<Int>()
            val foreign = if (edit is DocumentEdit.InsertPages) savedDocuments.pagesOf(edit) else null
            val after = before.after(edit, plan, foreign) { nextId++.also(copied::add) }
            val change = PagesChange(
                plan?.order ?: PageOrder.unchanged(pageCount),
                if (plan == null) edit.pages.sorted() else emptyList(),
                copied
            )
            val step = Step(
                emptyList(),
                Snapshot(pages = before),
                Snapshot(pages = after),
                pages = change,
                removesPages = edit is DocumentEdit.DeletePages,
            )
            take(step)
            return EditResult(emptyList(), state(), outlineChanged = plan != null, pages = change)
        }

        override suspend fun protect(protection: Protection, target: WritableDocumentFile, owner: DocumentPassword?): Boolean {
            currentCoroutineContext().ensureActive()
            checkUsable()
            val isOwner = owner != null && owner.composed == document.ownerPassword
            if (document.security.denied.isNotEmpty() && !isOwner) return false
            try {
                savedDocuments.write(written.with(protection), target)
            } catch (e: IOException) {
                throw DocumentDamagedException(null, e)
            }
            return true
        }

        override suspend fun hasMoreThanPages(): Boolean {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return written.pages.any { it.annotations.isNotEmpty() || it.widgets.isNotEmpty() }
        }

        override suspend fun writeForPrint(work: WritableDocumentFile, target: WritableDocumentFile, annotations: Boolean) {
            currentCoroutineContext().ensureActive()
            checkUsable()
            // Only pages with something over them are read.
            val now = written
            val damaged = now.pages.indexOfFirst { it.damaged && (it.annotations.isNotEmpty() || it.widgets.isNotEmpty()) }
            if (damaged >= 0) throw DocumentDamagedException(PageIndex(damaged))
            savedDocuments.write(now.forPrint(annotations), target)
        }

        override suspend fun startCompressing(work: WritableDocumentFile): Compression {
            currentCoroutineContext().ensureActive()
            checkUsable()
            openCompressions.incrementAndGet()
            val sizeUnlessDied: suspend (CompressionLevel) -> Long = { level -> compressedSize(level).also { checkNotDied(generation) } }
            return FakeCompression(written, savedDocuments, sizeUnlessDied) { val _ = openCompressions.decrementAndGet() }
        }

        override suspend fun extractPages(pages: List<PageIndex>, target: WritableDocumentFile) {
            currentCoroutineContext().ensureActive()
            checkUsable()
            DocumentSession.requireExtractable(pages, pageCount)
            var id = FIRST_NEW_ID
            val extracted = FakeForeignPages(pagesToCopy()) { id++ }.extracted(pages)
            savedDocuments.write(FakeDocument(extracted.pages, outline = extracted.outline), target)
        }

        /** The pages and outline as they are now. */
        fun pagesToCopy(): FakePages {
            checkUsable()
            return written.let { FakePages(it.pages, it.outline, emptyList()) }
        }

        private fun show(now: FakePages) {
            pages = now.pages
            annotationsByPage.replaceWith(now.pages.map { it.annotations })
            widgetsByPage.replaceWith(now.pages.map { it.widgets })
            flattenedByPage.replaceWith(now.pages.map { emptyList() })
            outline = now.outline
            labels = now.labels
        }

        /** Flattens every annotation, as the real engine: what each covered changes; null if there are none. */
        private fun flattenAll(): Step? {
            // Marks for redaction wait to be applied.
            val parts = annotationsByPage.map { all -> all.partition { it.content.kind == AnnotationKind.Redact } }
            val pages = parts.indices.filter { parts[it].second.isNotEmpty() }
            if (pages.isEmpty()) return null
            return Step(
                pages.map { page -> PageChange(PageIndex(page), parts[page].second.map { coverOf(it.content) }) },
                Snapshot(pages.associateWith { annotationsByPage[it] }, pages.associateWith { flattenedByPage[it] }),
                Snapshot(
                    pages.associateWith { parts[it].first },
                    pages.associateWith { flattenedByPage[it] + flattenedBoxes(parts[it].second, emptyList()) },
                ),
            )
        }

        private fun take(step: Step) {
            apply(step.after)
            undoSteps.addLast(step)
            redoSteps.clear()
            changed = true
        }

        private fun apply(snapshot: Snapshot) {
            snapshot.annotations.forEach { (page, list) -> annotationsByPage[page] = list }
            snapshot.flattened.forEach { (page, boxes) -> flattenedByPage[page] = boxes }
            snapshot.widgets.forEach { (page, list) -> widgetsByPage[page] = list }
            snapshot.outline?.let { outline = it }
            snapshot.besides?.let { besides ->
                metadata = besides.metadata
                besides.hiddenData?.let { hiddenData = it }
            }
            snapshot.pages?.let(::show)
        }

        override suspend fun undo(): EditResult {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return synchronized(edits) {
                val step = checkNotNull(undoSteps.removeLastOrNull()) { "There is nothing to undo" }
                apply(step.before)
                redoSteps.addLast(step)
                EditResult(
                    step.changes,
                    state(),
                    outlineChanged = step.changesOutline,
                    pages = step.pages?.let { it.copy(order = it.order.inverse()) },
                    detailsChanged = step.changesDetails,
                    hiddenDataRemoved = step.removesHiddenData,
                )
            }
        }

        override suspend fun redo(): EditResult {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return synchronized(edits) {
                val step = checkNotNull(redoSteps.removeLastOrNull()) { "There is nothing to redo" }
                apply(step.after)
                undoSteps.addLast(step)
                EditResult(
                    step.changes,
                    state(),
                    outlineChanged = step.changesOutline,
                    pages = step.pages,
                    detailsChanged = step.changesDetails,
                    hiddenDataRemoved = step.removesHiddenData,
                )
            }
        }

        override suspend fun editState(): EditState {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return synchronized(edits) { state() }
        }

        /** Writes what this session holds as a file that [open] reads again; a repaired document is not repaired then. */
        override suspend fun save(target: WritableDocumentFile): SaveReport {
            currentCoroutineContext().ensureActive()
            checkUsable()
            val saved = written
            try {
                savedDocuments.write(saved, target)
            } catch (e: IOException) {
                throw DocumentDamagedException(null, e)
            }
            onFile = saved
            // The text added to pages is part of them from now on.
            val settled = synchronized(edits) {
                pages = pages.mapIndexed { index, page -> page.copy(text = saved.pages[index].text) }
                annotationsByPage.settleAs(saved)
            }
            hiddenData = saved.hiddenData
            val incremental = !synchronized(edits) { state() }.savesInFull
            synchronized(edits) {
                flattenedBefore = state().formFlattened
                undoSteps.clear()
                redoSteps.clear()
                changed = false
            }
            // As the real engine, the file read before is let go: the document is read from target now.
            val earlier = synchronized(lock) {
                val before = savedFiles.toList()
                savedFiles.clear()
                savedFiles += target
                before
            }
            earlier.forEach { it.close() }
            appendable = true
            return SaveReport(incremental = incremental, size = target.size, settled = settled)
        }

        override suspend fun addFont(id: String, file: DocumentSource) {
            currentCoroutineContext().ensureActive()
            checkUsable()
            if (file.read(0, ByteArray(1), 0, 1) != 1) throw IOException("The font cannot be read")
            synchronized(lock) { added += id }
        }

        /** A file a save appends to has the document as it was too; one it writes in full has it only as it is. */
        private val hiddenDataOnceWritten: Map<HiddenData, Int>
            get() = hiddenData - HiddenData.EarlierVersions + when {
                state().savesInFull -> emptyMap()
                else -> mapOf(HiddenData.EarlierVersions to (hiddenData[HiddenData.EarlierVersions] ?: 0) + 1)
            }

        /** The document as a save writes it. */
        private val written: FakeDocument get() = synchronized(edits) {
            val now = document.copy(
                repaired = false,
                bytesBeforeHeader = false,
                metadata = metadata,
                hiddenData = hiddenDataOnceWritten,
                outline = outline,
                pageLabels = labels,
                pages = pages.mapIndexed { i, page ->
                    FakePageTexts.settled(
                        page.copy(annotations = annotationsByPage[i], boxes = page.boxes + flattenedByPage[i], widgets = widgetsByPage[i])
                    )
                },
            )
            // That the file has an earlier version now says nothing of what changed.
            val before = document.copy(repaired = false, bytesBeforeHeader = false, hiddenData = now.hiddenData)
            val changes = FakeSigning.changesBetween(before, now)
            now.copy(signatures = now.signatures.map { it.after(changes) })
        }

        override suspend fun sign(signature: NewSignature, signer: DocumentSigner, target: WritableDocumentFile): SignReport {
            currentCoroutineContext().ensureActive()
            checkUsable()
            require(signature.place.page.value < pageCount) { "${signature.place.page} is outside the document" }
            val (signed, name) = FakeSigning.sign(written, signature)
            val digest = FakeSigning.digestOf(signed)
            val made = signer.sign(digest)
            require(made.size in 1..signer.maxBytes) { "A signature of ${made.size} bytes" }
            try {
                savedDocuments.write(FakeSigning.withSignature(signed, name, signature, made, digest), target)
            } catch (e: IOException) {
                throw DocumentDamagedException(null, e)
            }
            return SignReport(name, target.size)
        }

        /** White, with a black line across the middle for each line of text and for the picture. */
        override suspend fun previewSignature(look: SignatureAppearance, width: Float, height: Float, zoom: Float): RenderedPixels {
            val region = DocumentSigning.previewRegion(width, height, zoom)
            checkUsable()
            look.picture?.let(FakeStamps::requirePicture)
            val pixels = FakeRenderedPixels(region.width, region.height, FakeSigning.preview(look, region))
            synchronized(lock) { openPixels += pixels }
            return pixels
        }

        /** As in the file, so without the unsaved edits. */
        override suspend fun signatures(): List<DocumentSignature> {
            currentCoroutineContext().ensureActive()
            checkUsable()
            return onFile.signatures.map { it.read }
        }

        override suspend fun digestOf(covered: SignedBytes, algorithm: DigestAlgorithm): ByteArray {
            currentCoroutineContext().ensureActive()
            checkUsable()
            val signature = requireNotNull(onFile.signatures.firstOrNull { it.read.covered == covered }) { "The file has no $covered" }
            return if (algorithm == DigestAlgorithm.Sha256) {
                signature.digest
            } else {
                MessageDigest.getInstance(algorithm.javaName).digest(signature.digest)
            }
        }

        /** Whether the next save leaves nothing of what was taken out, as the real engine decides. */
        private val savesWithoutRemains: Boolean
            get() = undoSteps.any { it.removesHiddenData } || document.signedCount == 0 && undoSteps.any { it.removesPages }

        private fun state() =
            EditState(
                canUndo = undoSteps.isNotEmpty(),
                canRedo = redoSteps.isNotEmpty(),
                hasUnsavedChanges = changed,
                savesInFull = !appendable || savesWithoutRemains,
                formFlattened = flattenedBefore || undoSteps.any { it.flattensForm },
            )

        /**
         * [before] with [changes] made, and the areas they cover before and after; those that [reshape] says are shaped as
         * when they were made, the rest keep the bounds they were given.
         */
        private fun changed(
            before: List<Annotation>,
            changes: Map<AnnotationId, AnnotationContent?>,
            now: Instant,
            reshape: (AnnotationContent) -> Boolean,
        ): Pair<List<Annotation>, List<Rect>> {
            val areas = mutableListOf<Rect>()
            val after = before.mapNotNull { annotation ->
                if (annotation.id !in changes) return@mapNotNull annotation
                areas += coverOf(annotation.content)
                val content = changes[annotation.id] ?: return@mapNotNull null
                val shaped = when {
                    content.kind == AnnotationKind.PageText -> FakePageTexts.fitted(content, narrowed = false)
                    reshape(content) -> shaped(content)
                    else -> content.normalized()
                }
                areas += coverOf(shaped)
                annotation.copy(content = shaped, modified = now)
            }
            return after to areas
        }

        private fun indexIn(annotations: List<Annotation>, page: PageIndex, id: AnnotationId): Int =
            annotations.indexOfFirst { it.id == id }.also { require(it >= 0) { "No annotation $id on page ${page.number}" } }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                openSessions -= this
            }
            savedFiles.forEach { it.close() }
        }

        private suspend fun pageOf(index: PageIndex): FakePage {
            currentCoroutineContext().ensureActive()
            checkUsable()
            val now = pages
            require(index.value < now.size) { "$index is outside the document (${now.size} pages)" }
            return now[index.value]
        }

        private suspend fun contentOf(index: PageIndex): FakePage {
            val page = pageOf(index)
            if (page.damaged || page.unloadable) throw DocumentDamagedException(index)
            return page
        }

        private fun checkUsable() {
            check(!closed) { "The session is closed" }
            checkNotDied(generation)
        }
    }

    /** Fails for what was opened in the generation [opened] if the engine died since. */
    private fun checkNotDied(opened: Int) {
        if (synchronized(lock) { generation } != opened) throw EngineDiedException()
    }

    /** One edit: what it changed on screen, and how the document was before and after it. */
    private class Step(
        val changes: List<PageChange>,
        val before: Snapshot,
        val after: Snapshot,
        /** Whether it flattened the form. */
        val flattensForm: Boolean = false,
        /** What it did to the pages themselves, and whether it took some out. */
        val pages: PagesChange? = null,
        val removesPages: Boolean = false,
    ) {
        val changesDetails: Boolean get() = after.besides?.metadata != before.besides?.metadata
        val removesHiddenData: Boolean get() = after.besides?.hiddenData != null
        val changesOutline: Boolean get() = after.outline != null || pages?.order?.isUnchanged == false

        companion object {
            /** The step that takes out what [edit] says; null if the document has none of it. */
            fun takingOut(edit: DocumentEdit, holds: FakeHiddenData, redactions: FakeRedactions, pages: FakePages): Step? = when (edit) {
                is DocumentEdit.RemoveHiddenData -> ofRemoval(holds, edit.kinds, pages)
                is DocumentEdit.ApplyRedactions -> redactions.applied(edit)?.let { ofRedactions(redactions, it, holds.listed) }
                else -> error("Takes nothing out: $edit")
            }

            /** The step from the details [before] to those [after]; null if they are the same. */
            fun ofDetails(before: DocumentMetadata, after: DocumentMetadata): Step? = if (after == before) {
                null
            } else {
                Step(emptyList(), Snapshot(besides = Besides(before)), Snapshot(besides = Besides(after)))
            }

            /** The step that puts the marks of [edit] on [pages], which have the annotations [before]. */
            fun ofMarks(
                edit: DocumentEdit.MarkForRedaction,
                pages: List<FakePage>,
                before: List<List<Annotation>>,
                newId: () -> Int
            ): Step {
                require(edit.areas.all { it.page.value < pages.size }) { "An area on a page that is not there" }
                val now = Instant.now().truncatedTo(ChronoUnit.SECONDS)
                val marks = edit.areas.groupBy({ it.page.value }) { area ->
                    Annotation(AnnotationId(newId()), FakeRedactions.markOf(area, pages[area.page.value]), created = now, modified = now)
                }
                return Step(
                    marks.map { (page, onPage) -> PageChange(PageIndex(page), onPage.map { it.content.bounds }) },
                    Snapshot(marks.keys.associateWith(before::get)),
                    Snapshot(marks.mapValues { (page, onPage) -> before[page] + onPage }),
                )
            }

            /** The step that takes [kinds] out of what the document [holds] on [pages] and besides them; null if it has none. */
            private fun ofRemoval(holds: FakeHiddenData, kinds: Set<HiddenData>, pages: FakePages): Step? {
                if (holds.found().keys.none(kinds::contains)) return null
                val left = holds.without(kinds)
                fun snapshot(data: FakeHiddenData) =
                    Snapshot(besides = Besides(data.metadata, data.listed), pages = pages.copy(pages = data.pages))
                return Step(left.changesFrom(holds), snapshot(holds), snapshot(left))
            }

            /** The step from what a document holds [before] its marks are applied, with [listed] besides, to what is left [after]. */
            private fun ofRedactions(before: FakeRedactions, after: FakeRedactions.Made, listed: Map<HiddenData, Int>): Step {
                val changesOutline = after.pages.outline != before.pages.outline
                fun snapshot(pages: FakePages, metadata: DocumentMetadata, listed: Map<HiddenData, Int>) =
                    Snapshot(outline = pages.outline.takeIf { changesOutline }, besides = Besides(metadata, listed), pages = pages)
                val left = FakeHiddenData(after.pages.pages, after.metadata, listed).without(after.hidden)
                return Step(
                    left.changesFrom(FakeHiddenData(before.pages.pages, before.metadata, listed)),
                    snapshot(before.pages, before.metadata, listed),
                    snapshot(after.pages.copy(pages = left.pages), left.metadata, left.listed),
                )
            }

            /** The step from the widgets of every page, [before], to those [made] gives, with the changes it gives. */
            fun ofWidgets(before: List<List<FormWidget>>, made: FakeForms.Made, flattensForm: Boolean): Step {
                val pages = made.changes.map { it.page.value }
                return Step(
                    made.changes,
                    Snapshot(widgets = pages.associateWith(before::get)),
                    Snapshot(widgets = pages.associateWith(made.widgets::get)),
                    flattensForm,
                )
            }
        }
    }

    /** What the document says of itself, and what it holds besides its pages, if a step takes some of that out. */
    private class Besides(val metadata: DocumentMetadata, val hiddenData: Map<HiddenData, Int>? = null)

    /** What a step changes: the annotations, flattened boxes and form widgets of some pages, and the outline if not null. */
    private class Snapshot(
        val annotations: Map<Int, List<Annotation>> = emptyMap(),
        val flattened: Map<Int, List<FakeBox>> = emptyMap(),
        val widgets: Map<Int, List<FormWidget>> = emptyMap(),
        val outline: List<OutlineItem>? = null,
        val besides: Besides? = null,
        /** Every page, for a step that changes the pages themselves. */
        val pages: FakePages? = null,
    )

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

        /** Ids of annotations made in a session start here, above those of the fake documents' own. */
        const val FIRST_NEW_ID = 1_000

        /**
         * [content] as kept: only what its kind has, and for a kind drawn through points, the bounds of its points
         * widened by half its border, as a real engine works them out; for ink with an outline, the outline's bounds.
         * Line endings and clouds are not drawn, only reported, but what they cover is: see [coverOf].
         */
        fun shaped(content: AnnotationContent): AnnotationContent {
            val kept = content.normalized()
            val outline = content.outline.flatten().takeIf { kept.kind == AnnotationKind.Ink }.orEmpty()
            val points = kept.quads.flatMap { listOf(it.upperLeft, it.upperRight, it.lowerLeft, it.lowerRight) } + kept.ink.flatten() +
                kept.vertices + listOfNotNull(kept.line?.start, kept.line?.end)
            val bounds = when {
                kept.kind == AnnotationKind.FreeText -> FakeTextBoxes.fitted(kept)
                kept.kind == AnnotationKind.PageText -> FakePageTexts.fitted(kept).bounds
                outline.isNotEmpty() -> boundsOf(outline, margin = 0f)
                points.isEmpty() || kept.kind == AnnotationKind.Text -> kept.bounds
                else -> boundsOf(points, margin = kept.borderWidth / 2)
            }
            return kept.copy(bounds = bounds)
        }

        private fun boundsOf(points: List<Point>, margin: Float) = Rect(
            points.minOf { it.x } - margin,
            points.minOf { it.y } - margin,
            points.maxOf { it.x } + margin,
            points.maxOf { it.y } + margin,
        )

        /** What [content] covers drawn: its bounds, and as far as a real engine draws its line's endings and its cloud. */
        fun coverOf(content: AnnotationContent): Rect {
            val ends = content.lineStart != LineEnding.None || content.lineEnd != LineEnding.None
            val endsReach = if (ends) ENDING_REACH * maxOf(1f, content.borderWidth) else 0f
            val cloudReach = if (content.cloudiness > 0f) content.cloudiness * CLOUD_REACH + content.borderWidth else 0f
            val reach = maxOf(endsReach, cloudReach)
            val callout = content.callout
            val box = if (callout == null) {
                content.bounds
            } else {
                content.bounds.run {
                    Rect(minOf(left, callout.x), minOf(top, callout.y), maxOf(right, callout.x), maxOf(bottom, callout.y))
                }
            }
            return Rect(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach)
        }

        /** How far line endings reach beyond a line's points, for each point of its border width, and a cloud's arcs. */
        const val ENDING_REACH = 10f
        const val CLOUD_REACH = 4f

        /**
         * Paints the requested region: paper first, then boxes, sampling each pixel at its center.
         * Uses absolute writes so the buffer stays at position 0.
         */
        fun paint(page: FakePage, annotations: List<Annotation>, request: RenderRequest): ByteBuffer {
            val region = request.region
            val boxes = page.boxes + annotations.mapNotNull { annotation ->
                annotation.content.interiorColor?.let { FakeBox(annotation.content.bounds, OPAQUE or it) }
            }
            val buffer = ByteBuffer.allocate(region.width * region.height * BYTES_PER_PIXEL)
            var index = 0
            for (y in 0 until region.height) {
                val pageY = (region.top + y + 0.5f) / request.zoom
                for (x in 0 until region.width) {
                    val point = Point((region.left + x + 0.5f) / request.zoom, pageY)
                    val color = boxes.lastOrNull { point in it.bounds }?.color ?: page.paperColor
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

/** Gives the pages with text added to them the annotations they have in [saved], without it; returns those pages. */
private fun MutableList<List<Annotation>>.settleAs(saved: FakeDocument): List<PageIndex> {
    val settled = indices.filter { this[it].any(FakePageTexts::isPageText) }
    for (index in settled) this[index] = saved.pages[index].annotations
    return settled.map(::PageIndex)
}

private fun <T> MutableList<T>.replaceWith(items: List<T>) {
    clear()
    addAll(items)
}

/** The boxes of the annotations in [before] and not in [after], as rendering painted them. */
/** This as the real engine writes it for a printer, without anything over its pages but marks for redaction. */
private fun FakeDocument.forPrint(annotations: Boolean): FakeDocument = with(Protection.None).copy(
    pages = pages.map { page ->
        val left = page.annotations.filter { it.content.kind == AnnotationKind.Redact }
        val drawn = if (annotations) flattenedBoxes(page.annotations, left) else emptyList()
        page.copy(annotations = left, widgets = emptyList(), boxes = page.boxes + drawn)
    },
)

private fun flattenedBoxes(before: List<Annotation>, after: List<Annotation>): List<FakeBox> {
    val kept = after.map { it.id }.toSet()
    return before.filter { it.id !in kept }.mapNotNull { annotation ->
        annotation.content.interiorColor?.let { FakeBox(annotation.content.bounds, OPAQUE or it) }
    }
}

/** As the real engine: moved ink keeps its outline, and a resized text box the box it is given. */
private fun isShapedAgain(edit: DocumentEdit.PageEdit, content: AnnotationContent): Boolean = when (edit) {
    is DocumentEdit.EraseInk -> true
    is DocumentEdit.MoveAnnotations ->
        edit.placement.resizes && content.kind != AnnotationKind.Ink && content.kind != AnnotationKind.FreeText
    else -> false
}

private const val OPAQUE = 0xFF shl 24
