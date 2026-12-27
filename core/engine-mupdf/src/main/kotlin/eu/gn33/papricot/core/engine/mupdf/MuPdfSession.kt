// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.StructuredTextWalker
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEditing
import eu.gn33.papricot.core.engine.api.DocumentForms
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.DocumentSigning
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.engine.api.SignReport
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Quad as FitzQuad
import com.artifex.mupdf.fitz.Rect as FitzRect

/** Runs the edit it is given, whose scripts may never end, within a time of its own. */
typealias ScriptLimit = (edit: () -> EditResult) -> EditResult

/**
 * One MuPDF document (ADR 0008).
 *
 * A document may be used by one thread at a time (ADR 0002), so every call that touches it takes [mutex], on
 * [dispatcher]. Recently used pages stay loaded ([pages], only touched under [mutex]). Rendering interprets a page once
 * into a display list ([displayLists]) under [mutex], then replays the list on [renderDispatcher] outside it, so tiles
 * render in parallel on all cores and a replay only draws what falls inside its tile.
 *
 * Edits go through MuPDF's journal ([DocumentJournal], ADR 0035).
 */
class MuPdfSession internal constructor(
    document: Document,
    override val info: DocumentInfo,
    /** What the document was opened from, which whoever opened it closes. */
    private val source: DocumentSource,
    private val setup: SessionSetup,
    /** Opens what a save wrote (ADR 0036); held in memory only, for as long as the session is open. */
    private val password: DocumentPassword? = null,
) : DocumentSession {
    private val dispatcher = setup.dispatcher

    /** The document, which a save replaces by the file it wrote (ADR 0036). Only touched under [mutex]. */
    private var document: Document = document
    private val mutex = Mutex()
    private val renderDispatcher: CoroutineDispatcher = Dispatchers.Default
    private val closed = AtomicBoolean(false)

    @Volatile
    private var destroyed = false

    /** Closed once the document is destroyed ([closeAndRelease]). */
    private val releasedAfterDestroy = AtomicReference<AutoCloseable?>(null)
    private val pages = object : LinkedHashMap<Int, Page>(PAGE_CACHE_SIZE, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Page>): Boolean =
            (size > PAGE_CACHE_SIZE).also { evict -> if (evict) eldest.value.destroy() }
    }
    private val displayLists = DisplayListCache(DISPLAY_LIST_CACHE_SIZE)

    /** How many calls read the document's file by themselves, outside the lock ([readingFile]). */
    private val fileReaders = AtomicInteger()

    /** Whether something outside the lock still needs the document, or the file it is read from. */
    private val inUse: Boolean get() = displayLists.inUse || fileReaders.get() > 0

    /** Changed under [mutex] only, by an edit of the pages; then what was drawn or known of any page may be another's. */
    @Volatile
    private var currentPageCount = info.pageCount
        set(value) {
            field = value
            displayLists.retireAll()
            targets = LinkTargets(document, value)
        }

    override val pageCount: Int get() = currentPageCount
    private var targets = LinkTargets(document, info.pageCount)

    /** Writes the document with the text added to its pages part of them. Only used under [mutex]. */
    private val settled: SettledDocument
        get() = SettledDocument(checkNotNull(document as? PDFDocument) { NOT_EDITABLE }, editableJournal, saves, pages)

    /** The fonts text is written on pages in. Only touched under [mutex]. */
    private val fonts = PageFonts(setup.bundledFonts)

    /** The edits of a PDF document (ADR 0035); only used under [mutex]. Other documents cannot be edited. */
    private var journal = (document as? PDFDocument)?.let {
        DocumentJournal(it, appendable = !info.savedInFull, isSigned = info.signedCount > 0, fonts = fonts)
    }

    /** Pages edited since the last save, and what earlier saves left. Only touched under [mutex]. */
    private val saves = SessionSaves()

    private val editableJournal: DocumentJournal get() = checkNotNull(journal) { NOT_EDITABLE }

    /** Whether pages can be read with their structure ([StructureNames]); null until known. Only touched under [mutex]. */
    private var isStructureReadable: Boolean? = null

    // Counted last, once nothing in making the session can fail: a session that never was is never destroyed.
    init {
        opened()
    }

    override suspend fun pageSize(page: PageIndex): PageSize = onPage(page, damagedIsFatal = false) { loaded, _ ->
        sizeOf(loaded) ?: throw DocumentDamagedException(page)
    }

    /**
     * One pass under the document lock. Pages already loaded are used as they are; the others are loaded only for their
     * size and dropped again, so a long document does not push the visible pages out of [pages].
     */
    override suspend fun pageSizes(first: PageIndex, count: Int): List<PageSize?> {
        return access(cancellable = true) { abort ->
            DocumentSession.requirePageRange(first, count, pageCount)
            val sizes = ArrayList<PageSize?>(count)
            for (index in first.value until first.value + count) {
                // An abandoned call stops early; runAbortable then throws the cancellation instead of returning.
                if (abort.requested) break
                sizes += pages[index]?.let(::sizeOf) ?: loadedOnlyForSize(document, index)
            }
            sizes
        }
    }

    override suspend fun render(request: RenderRequest): RenderedPixels {
        val region = request.region
        val buffer = ByteBuffer.allocateDirect(region.width * region.height * BYTES_PER_PIXEL)
        renderInto(request, buffer)
        return HeapRenderedPixels(region.width, region.height, buffer)
    }

    /**
     * Renders [request] into [target] as tightly packed RGBA_8888 premultiplied rows, starting at index 0.
     * [target] needs `width * height * 4` bytes; its position is not changed.
     * Used by the engine process to render straight into shared memory.
     */
    suspend fun renderInto(request: RenderRequest, target: ByteBuffer) {
        val region = request.region
        val bytes = region.width * region.height * BYTES_PER_PIXEL
        require(target.capacity() >= bytes) { "Target holds ${target.capacity()} bytes, the region needs $bytes" }
        val entry = displayListOf(request.page)
        try {
            require(request.fitsInside(entry.size)) { "Region $region is outside the page at zoom ${request.zoom}" }
            replay(entry, request, target)
        } finally {
            displayLists.release(entry)
            if (closed.get() || saves.replacedLeft) tryDestroy()
        }
    }

    /** Draws [entry] for [request] on [renderDispatcher], outside the document lock; cancelling aborts MuPDF. */
    private suspend fun replay(entry: DisplayListCache.Entry, request: RenderRequest, target: ByteBuffer) = withContext(renderDispatcher) {
        val abort = Abort(Cookie())
        val zoom = request.zoom
        val transform = Matrix(zoom, 0f, 0f, zoom, -entry.origin.x * zoom, -entry.origin.y * zoom)
        try {
            runAbortable(abort) {
                try {
                    bitmaps.draw(entry.list, transform, request.region, target, it.cookie)
                } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                    // A page whose drawing fails is damaged; a cancellation still wins (runAbortable checks first).
                    throw DocumentDamagedException(request.page, e)
                }
            }
        } finally {
            abort.cookie.destroy()
        }
    }

    /** The display list of [page], counted as in use until [DisplayListCache.release]; built under the document lock. */
    private suspend fun displayListOf(page: PageIndex): DisplayListCache.Entry {
        requireInside(page, pageCount)
        check(!closed.get()) { "The session is closed" }
        displayLists.acquire(page.value)?.let { return it }
        // Kept here as well as returned: a call cancelled once its work is done, but before it hears of it, loses the result.
        var taken: DisplayListCache.Entry? = null
        var handedOut = false
        try {
            onPage(page, damagedIsFatal = true) { loaded, abort ->
                taken = displayLists.acquire(page.value) ?: buildDisplayList(loaded, abort)?.let { displayLists.add(page.value, it) }
            }
            // Null only if the build was aborted, in which case onPage has already thrown the cancellation.
            return checkNotNull(taken) { "Display list of $page was not built" }.also { handedOut = true }
        } finally {
            if (!handedOut) {
                taken?.let(displayLists::release)
                // The session may have closed meanwhile, and left the document to this use of it.
                if (closed.get() || saves.replacedLeft) tryDestroy()
            }
        }
    }

    override suspend fun text(page: PageIndex): String = onPage(page, damagedIsFatal = true) { loaded, _ ->
        val text = loaded.toStructuredText()
        try {
            text.asText()
        } finally {
            text.destroy()
        }
    }

    override suspend fun areas(page: PageIndex, kind: PageAreaKind): List<Rect> = when (kind) {
        PageAreaKind.TextBlocks -> textBlocks(page)
        PageAreaKind.Pictures -> pictures(page)
    }.take(kind.max)

    private suspend fun textBlocks(page: PageIndex): List<Rect> = onPage(page, damagedIsFatal = true) { loaded, _ ->
        val origin = loaded.bounds
        // Without segmenting, MuPDF joins lines at the same height across columns into one block.
        val text = loaded.toStructuredText(TEXT_BLOCK_OPTIONS)
        try {
            val walker = BlockBoxes()
            text.walk(walker)
            walker.boxes.mapNotNull { it.toModelOrNull(origin) }
        } finally {
            text.destroy()
        }
    }

    /**
     * Reads the images from the page's display list, outside the document lock as a render does, so finding the pictures
     * of a page that was just rendered costs no second interpretation of its content.
     */
    private suspend fun pictures(page: PageIndex): List<Rect> {
        val entry = displayListOf(page)
        try {
            return withContext(renderDispatcher) {
                val text = try {
                    entry.list.toStructuredText(PICTURE_OPTIONS)
                } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                    throw DocumentDamagedException(page, e)
                }
                try {
                    val walker = Pictures()
                    text.walk(walker)
                    val origin = FitzRect(entry.origin.x, entry.origin.y, entry.origin.x, entry.origin.y)
                    walker.boxes.asSequence()
                        .mapNotNull { it.toModelOrNull(origin) }
                        .filter { it.right > it.left && it.bottom > it.top }
                        .take(PageAreaKind.Pictures.max)
                        .toList()
                } finally {
                    text.destroy()
                }
            }
        } finally {
            displayLists.release(entry)
            if (closed.get() || saves.replacedLeft) tryDestroy()
        }
    }

    override suspend fun textLayout(page: PageIndex): TextLayout = onPage(page, damagedIsFatal = true) { loaded, abort ->
        val origin = loaded.bounds
        val structured = isStructureReadable ?: StructureNames.areReadable(document) { abort.requested }?.also { isStructureReadable = it }
        TextLayoutReader(structured == true, { abort.requested }, Point(origin.x0, origin.y0)).read(loaded)
    }

    override suspend fun search(page: PageIndex, query: SearchQuery): List<SearchHit> =
        onPage(page, damagedIsFatal = true, keep = false) { loaded, abort ->
            val origin = loaded.bounds
            PageSearch(query).hitsOn(loaded) { abort.requested }.map { (quads, excerpt) ->
                SearchHit(quads.map { it.toModel(origin) }, excerpt)
            }
        }

    override suspend fun links(page: PageIndex): List<Link> = onPage(page, damagedIsFatal = true) { loaded, _ ->
        val origin = loaded.bounds
        loaded.links.orEmpty().mapNotNull { link ->
            try {
                val bounds = link.bounds.toModelOrNull(origin)
                val target = targets.of(link.uri)
                if (bounds != null && target != null) Link(bounds, target) else null
            } finally {
                link.destroy()
            }
        }
    }

    override suspend fun outline(): List<OutlineItem> = access(cancellable = true) { abort ->
        OutlineReader(targets) { abort.requested }.read(document)
    }

    override suspend fun metadata(): DocumentMetadata = access(cancellable = true) { DocumentDetails.of(document) }

    override suspend fun hiddenData(): Map<HiddenData, Int> = access(cancellable = true) {
        val pdf = document as? PDFDocument ?: return@access emptyMap()
        readingAll { HiddenDataRemoval(pdf, pageCount, editableJournal.earlierVersions) { pages.toEdit(pdf, it) }.find() }
    }

    override suspend fun pendingRedactions(withTitles: Boolean): PendingRedactions = access(cancellable = true) {
        val pdf = document as? PDFDocument ?: return@access PendingRedactions.None
        readingAll { Redactions(pdf, pageCount) { pages.toEdit(pdf, it) }.pending(withTitles) }
    }

    override suspend fun pageLabels(): PageLabels = access(cancellable = true) { abort ->
        PageLabels.of(PageLabelTree.read(document) { abort.requested }, pageCount)
    }

    override suspend fun annotations(page: PageIndex): List<Annotation> = onPage(page, damagedIsFatal = true) { loaded, _ ->
        (loaded as? PDFPage)?.let { PageAnnotations(it).read(DocumentEditing.MAX_ANNOTATIONS) }.orEmpty()
    }

    override suspend fun formWidgets(page: PageIndex): List<FormWidget> = onPage(page, damagedIsFatal = true) { loaded, _ ->
        (loaded as? PDFPage)?.let { PageForm(it).read(DocumentForms.MAX_WIDGETS) }.orEmpty()
    }

    override suspend fun countMissingFields(): Int = access(cancellable = true) { abort ->
        (document as? PDFDocument)?.let { MissingFields(it).count(pageCount) { abort.requested } } ?: 0
    }

    /**
     * Not cancellable once it holds the document: an edit is made whole or not at all. Its page is kept loaded, as
     * [onPage] keeps pages.
     */
    override suspend fun edit(edit: DocumentEdit, scripts: FormScripts): EditResult {
        return access(cancellable = false) {
            if (edit is DocumentEdit.PageEdit) requireInside(edit.page, pageCount)
            if (edit is DocumentEdit.AddOutlineEntries) {
                require(edit.entries.all { it.page.value < pageCount }) { "An outline entry goes outside the document" }
            }
            val journal = editableJournal
            if (edit is DocumentEdit.PagesEdit) pages.letGo()
            val make = { journal.edit(edit, scripts, pageCount) { pages.toEdit(document, it) } }
            // Limited only now that the edit has the document to itself: what it waited for is not the scripts' time.
            (if (scripts == FormScripts.Off) make() else setup.scriptLimit(make)).also { result ->
                result.changes.forEach { displayLists.retire(it.page.value) }
                // The pages loaded still list the fields, or the annotations, that went.
                if (edit is DocumentEdit.FlattenForm || result.hiddenDataRemoved) pages.letGo()
                saves.edited(result)?.let { count -> currentPageCount = count }
            }
        }
    }

    override suspend fun addFont(id: String, file: DocumentSource) = access(cancellable = false) { fonts.add(id, file) }

    /** MuPDF applies an undo or redo to the whole document, so every display list is built again. */
    override suspend fun undo(): EditResult = access(cancellable = false) {
        pages.stepped(document, editableJournal, redo = false).also {
            displayLists.retireAll()
            saves.edited(it)?.let { count -> currentPageCount = count }
        }
    }

    override suspend fun redo(): EditResult = access(cancellable = false) {
        pages.stepped(document, editableJournal, redo = true).also {
            displayLists.retireAll()
            saves.edited(it)?.let { count -> currentPageCount = count }
        }
    }

    /**
     * Writes the document into [target], checks it there, and goes on reading it from there (ADR 0036). Not cancellable
     * once it holds the document.
     */
    override suspend fun save(target: WritableDocumentFile): SaveReport = access(cancellable = false) {
        val current = checkNotNull(document as? PDFDocument) { NOT_EDITABLE }
        val formFlattened = editableJournal.state().formFlattened
        val (saved, report) = try {
            settled.writeChecked(target, password)
        } catch (e: IOException) {
            throw DocumentDamagedException(null, e)
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw DocumentDamagedException(null, e)
        }
        // From now on the document is read from what target holds.
        pages.letGo()
        displayLists.retireAll()
        saves.replaced(document, target)
        document = saved
        targets = LinkTargets(saved, pageCount)
        // MuPDF wrote it from its header on, or appended to a file it could append to.
        journal = DocumentJournal(saved, appendable = true, editableJournal.scriptsGivenUp, formFlattened, info.signedCount > 0, fonts)
        saves.destroyReplaced(inUse, ::closeQuietly)
        report
    }

    override suspend fun protect(protection: Protection, target: WritableDocumentFile, owner: DocumentPassword?): Boolean =
        access(cancellable = false) {
            val current = checkNotNull(document as? PDFDocument) { NOT_EDITABLE }
            try {
                DocumentProtector.mayProtect(current, password, owner).also { allowed ->
                    if (allowed) settled.protect(target, protection)
                }
            } catch (e: IOException) {
                throw DocumentDamagedException(null, e)
            } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                throw DocumentDamagedException(null, e)
            }
        }

    override suspend fun hasMoreThanPages(): Boolean = access(cancellable = true) {
        val pdf = document as? PDFDocument ?: return@access false
        readingAll { (0 until pageCount).any { PrintedDocument.hasMoreThanPage(pdf, it) } }
    }

    override suspend fun writeForPrint(work: WritableDocumentFile, target: WritableDocumentFile, annotations: Boolean) {
        access(cancellable = false) {
            check(document is PDFDocument) { NOT_EDITABLE }
            writing {
                val (copy, _) = settled.writeChecked(work, password)
                try {
                    PrintedDocument(copy).write(target, annotations)
                } finally {
                    copy.destroy()
                }
            }
        }
    }

    override suspend fun startCompressing(work: WritableDocumentFile): Compression {
        // Kept outside, as a caller cancelled meanwhile would lose what the call returns.
        var started: Compression? = null
        try {
            access(cancellable = false) {
                val current = checkNotNull(document as? PDFDocument) { NOT_EDITABLE }
                writing {
                    val (copy, _) = settled.writeChecked(work, password)
                    started = MuPdfCompression(copy, work, password, dispatcher)
                }
            }
            return checkNotNull(started)
        } catch (e: IOException) {
            throw DocumentDamagedException(null, e)
        } catch (e: CancellationException) {
            started?.close()
            throw e
        }
    }

    override suspend fun extractPages(pages: List<PageIndex>, target: WritableDocumentFile) {
        access(cancellable = true) { abort ->
            DocumentSession.requireExtractable(pages, pageCount)
            val current = checkNotNull(document as? PDFDocument) { NOT_EDITABLE }
            writing { settled.reading { PagesFile.extract(current, pages.map { it.value }, target) { abort.requested } } }
        }
    }

    /** Runs [block] with the PDF, to copy from, until the function given with it says to stop. Throws as [writing] does. */
    internal suspend fun <T> read(block: (document: PDFDocument, stop: () -> Boolean) -> T): T = access(cancellable = true) { abort ->
        val current = checkNotNull(document as? PDFDocument) { NOT_EDITABLE }
        writing { settled.reading { block(current) { abort.requested } } }
    }

    /**
     * Signs a copy of the document in [target], with a document of its own that reads it from there: this session's stays as
     * it is (docs/adr/0059-digital-signing.md).
     */
    override suspend fun sign(signature: NewSignature, signer: DocumentSigner, target: WritableDocumentFile): SignReport =
        access(cancellable = false) {
            val page = signature.place.page
            requireInside(page, pageCount)
            DocumentSigning.requireAllowed(info.certification, signature.place)
            val current = checkNotNull(document as? PDFDocument) { NOT_EDITABLE }
            try {
                val (copy, _) = settled.writeChecked(target, password)
                try {
                    val signedPage = setOf(page.value)
                    SignatureWriter(copy, target).sign(signature, signer) {
                        WrittenDocumentCheck.reopen(target, password, copy, signedPage)
                    }
                } finally {
                    copy.destroy()
                }
            } catch (e: SignerException) {
                throw e.cause
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                when (e) {
                    is IllegalArgumentException, is IllegalStateException -> throw e
                    else -> throw DocumentDamagedException(null, e)
                }
            }
        }

    override suspend fun previewSignature(look: SignatureAppearance, width: Float, height: Float, zoom: Float): RenderedPixels {
        val region = DocumentSigning.previewRegion(width, height, zoom)
        val buffer = ByteBuffer.allocateDirect(region.width * region.height * BYTES_PER_PIXEL)
        previewSignatureInto(look, width, height, zoom, buffer)
        return HeapRenderedPixels(region.width, region.height, buffer)
    }

    /** Draws [previewSignature]'s image into [target], as [renderInto] does a page's. */
    suspend fun previewSignatureInto(look: SignatureAppearance, width: Float, height: Float, zoom: Float, target: ByteBuffer) {
        val region = DocumentSigning.previewRegion(width, height, zoom)
        require(target.capacity() >= region.width * region.height * BYTES_PER_PIXEL) { "The target is too small" }
        check(!closed.get()) { "The session is closed" }
        // It needs nothing of the document, so it neither waits for it nor keeps it.
        withContext(renderDispatcher) {
            val list = DigitalSignatureLook.draw(look, width, height)
            try {
                bitmaps.draw(list, Matrix(zoom, 0f, 0f, zoom, 0f, 0f), region, target, cookie = null)
            } finally {
                list.destroy()
            }
        }
    }

    override suspend fun signatures(): List<DocumentSignature> {
        if (info.signedCount == 0) return emptyList()
        return readingFile { file, stop ->
            try {
                SignatureReader(file, password, stop).read()
            } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                throw DocumentDamagedException(null, e)
            }
        }
    }

    override suspend fun digestOf(covered: SignedBytes, algorithm: DigestAlgorithm): ByteArray =
        readingFile { file, stop -> SignatureReader.digest(file, covered, algorithm, stop) ?: ByteArray(0) }

    /**
     * Runs [block] on the file the document is read from, which stays open meanwhile, outside the document lock, so pages are
     * drawn as ever; `stop` tells it when nobody waits for its result any more.
     */
    private suspend fun <T> readingFile(block: (file: DocumentSource, stop: () -> Boolean) -> T): T {
        val file = mutex.withLock {
            check(!closed.get()) { "The session is closed" }
            fileReaders.incrementAndGet()
            saves.file ?: source
        }
        try {
            return withContext(dispatcher) {
                val result = try {
                    block(file) { !isActive || closed.get() }
                } catch (e: IOException) {
                    throw DocumentDamagedException(null, e)
                }
                ensureActive()
                check(!closed.get()) { "The session is closed" }
                result
            }
        } finally {
            fileReaders.decrementAndGet()
            if (closed.get() || saves.replacedLeft) tryDestroy()
        }
    }

    override suspend fun editState(): EditState =
        access(cancellable = false) { journal?.state() ?: EditState.Unchanged.copy(savesInFull = info.savedInFull) }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        tryDestroy()
    }

    /**
     * Closes this session, and [source] once the document is destroyed: at once if no call or render is using it,
     * otherwise when the last of them finishes. MuPDF reads the document from its source while it renders, so closing
     * the source earlier would make a render that is still running fail as if its page were damaged.
     */
    fun closeAndRelease(source: AutoCloseable) {
        check(releasedAfterDestroy.compareAndSet(null, source)) { "A source to release was already given" }
        closed.set(true)
        // Also releases the source if the session was closed and its document destroyed before.
        tryDestroy()
    }

    /**
     * Runs [block] on the loaded [index] under the document lock. A call cancelled after [block] produced a result loses
     * it, so [block] returns nothing that has to be released. Without [keep], the page is loaded for this call alone, so
     * work that goes through the whole document does not push the visible pages out of [pages].
     */
    private suspend fun <T> onPage(
        index: PageIndex,
        damagedIsFatal: Boolean,
        keep: Boolean = true,
        block: (Page, Abort) -> T,
    ): T {
        return access(cancellable = true) { abort ->
            requireInside(index, pageCount)
            var page: Page? = null
            try {
                val loaded = pages[index.value] ?: document.loadPage(index.value).also { if (keep) pages[index.value] = it }
                page = loaded
                block(loaded, abort)
            } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                // The caller's arguments were checked before; MuPDF's argument errors come from the file (a page tree
                // that promises pages it does not hold reports "page number out of range"), so they are damage too.
                // A page that cannot even be loaded is damaged; later failures count as damage only where asked.
                throw if (page == null || damagedIsFatal) DocumentDamagedException(index, e) else e
            } finally {
                if (!keep && page !== pages[index.value]) page?.destroy()
            }
        }
    }

    /**
     * Runs [block] with exclusive use of the document on [dispatcher].
     * With [cancellable], cancelling the caller aborts MuPDF through the cookie.
     */
    private suspend fun <T> access(cancellable: Boolean, block: (Abort) -> T): T {
        check(!closed.get()) { "The session is closed" }
        try {
            return withContext(dispatcher) {
                mutex.withLock {
                    check(!closed.get()) { "The session is closed" }
                    val abort = Abort(Cookie())
                    try {
                        if (cancellable) runAbortable(abort, block) else block(abort)
                    } finally {
                        abort.cookie.destroy()
                    }
                }
            }
        } finally {
            if (closed.get() || saves.replacedLeft) tryDestroy()
        }
    }

    /**
     * Destroys the document unless a call or a render is using it; the last of them destroys it when it finishes.
     * Display lists go first, because they refer to the document's fonts and images. Then the source given to
     * [closeAndRelease] is closed.
     *
     * Whoever finds the lock taken leaves the work to its holder, so the holder looks again after letting go: a render
     * may have finished meanwhile, found the lock taken, and left the document to it.
     */
    private fun tryDestroy() {
        while (mutex.tryLock()) {
            try {
                destroyIfUnused()
            } finally {
                mutex.unlock()
            }
            val workLeft = when {
                !closed.get() -> saves.replacedLeft && !inUse
                destroyed -> releasedAfterDestroy.get() != null
                else -> !inUse
            }
            if (!workLeft) return
        }
    }

    /** Called under [mutex]. */
    private fun destroyIfUnused() {
        if (!closed.get()) {
            saves.destroyReplaced(inUse, ::closeQuietly)
            return
        }
        displayLists.retireAll()
        if (!destroyed && !inUse) {
            destroyed = true
            pages.values.forEach { it.destroy() }
            pages.clear()
            saves.destroyReplaced(inUse = false, ::closeQuietly)
            document.destroy()
            fonts.close()
            saves.closeCurrent(::closeQuietly)
            destroyed()
        }
        if (destroyed) releasedAfterDestroy.getAndSet(null)?.let(::closeQuietly)
    }

    /** Collects only the boxes of text blocks, without the line and character objects MuPDF's own walker makes. */
    private class BlockBoxes : StructuredTextWalker {
        val boxes = mutableListOf<FitzRect>()

        override fun beginTextBlock(bbox: FitzRect, flags: Int) {
            boxes += bbox
        }

        override fun onImageBlock(bbox: FitzRect?, transform: Matrix?, image: Image?) = Unit

        override fun endTextBlock() = Unit

        override fun beginLine(bbox: FitzRect?, wmode: Int, dir: FitzPoint?) = Unit

        override fun endLine() = Unit

        override fun onChar(c: Int, origin: FitzPoint?, font: Font?, size: Float, q: FitzQuad?, argb: Int, flags: Int, bidi: Int) = Unit

        override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit

        override fun endStruct() = Unit

        override fun onVector(bbox: FitzRect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
    }

    /**
     * Collects the boxes of images that are pictures: not image masks or one-bit gray images, which are drawn in one color
     * like text. MuPDF itself leaves out images drawn less than half opaque.
     */
    private class Pictures : StructuredTextWalker {
        val boxes = mutableListOf<FitzRect>()

        override fun onImageBlock(bbox: FitzRect, transform: Matrix?, image: Image) {
            try {
                val isPicture = !image.imageMask && (image.bitsPerComponent > 1 || image.numberOfComponents > 1)
                if (isPicture) boxes += bbox
            } finally {
                image.destroy()
            }
        }

        override fun beginTextBlock(bbox: FitzRect?, flags: Int) = Unit

        override fun endTextBlock() = Unit

        override fun beginLine(bbox: FitzRect?, wmode: Int, dir: FitzPoint?) = Unit

        override fun endLine() = Unit

        override fun onChar(c: Int, origin: FitzPoint?, font: Font?, size: Float, q: FitzQuad?, argb: Int, flags: Int, bidi: Int) = Unit

        override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit

        override fun endStruct() = Unit

        override fun onVector(bbox: FitzRect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
    }

    private class HeapRenderedPixels(override val width: Int, override val height: Int, private val buffer: ByteBuffer) :
        RenderedPixels {
        @Volatile
        private var closed = false

        override val rowBytes: Int = width * BYTES_PER_PIXEL

        override val pixels: ByteBuffer
            get() {
                check(!closed) { "RenderedPixels is closed" }
                return buffer.asReadOnlyBuffer()
            }

        override fun close() {
            closed = true
        }
    }

    private companion object {
        /** Closing a source only gives back its file or memory; if that fails, nothing is left to do about it. */
        fun closeQuietly(source: AutoCloseable) {
            try {
                source.close()
            } catch (@Suppress("TooGenericExceptionCaught") expected: Exception) {
                // Nothing reads the source any more.
            }
        }

        const val BYTES_PER_PIXEL = 4

        const val NOT_EDITABLE = "Only PDF documents can be edited"

        /** Structured text options for [textBlocks]: regions such as columns, broken at paragraphs. */
        const val TEXT_BLOCK_OPTIONS = "segment,paragraph-break"

        /** Structured text options for [pictures]: images kept, as much of each as its clipping shows. */
        const val PICTURE_OPTIONS = "preserve-images,clip"

        /** Pages kept loaded and display lists kept per document: the visible pages and their neighbors. */
        const val PAGE_CACHE_SIZE = 8
        const val DISPLAY_LIST_CACHE_SIZE = 8
        const val LOAD_FACTOR = 0.75f

        /** Bitmaps kept for reuse across the process: tiles of a few sizes, plus a phone-width page or two. */
        const val RENDER_BITMAP_BYTES = 48L * 1024 * 1024
        val bitmaps = RenderBitmaps(RENDER_BITMAP_BYTES)

        /** Sessions whose document is not destroyed yet. */
        private val open = AtomicInteger()

        /** Frees what is kept for reuse once no document has been open for [IDLE_MS]; a document opening cancels it. */
        private val idle = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "PapricotEngineIdle").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
        private var giveBack: ScheduledFuture<*>? = null

        private fun opened() = synchronized(idle) {
            open.incrementAndGet()
            giveBack?.cancel(false)
            giveBack = null
        }

        private fun destroyed() = synchronized(idle) {
            if (open.decrementAndGet() == 0) giveBack = idle.schedule(::giveMemoryBackIfIdle, IDLE_MS, TimeUnit.MILLISECONDS)
        }

        /**
         * With no document left, nothing kept for reuse is of use: the bitmaps and MuPDF's store go, so an engine left
         * running between documents holds little more than its code. Not at once: a reader going from one document to
         * the next would otherwise pay for making them again (+40% for the first page's text on Android 9).
         */
        private fun giveMemoryBackIfIdle() = synchronized(idle) {
            if (open.get() != 0) return@synchronized
            bitmaps.clear()
            MuPdfDocumentEngine.trimStore(everything = true)
        }

        /** How long the engine keeps its caches with no document open. */
        const val IDLE_MS = 5_000L

        fun loadedOnlyForSize(document: Document, index: Int): PageSize? {
            val page = try {
                document.loadPage(index)
            } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
                return null
            }
            return try {
                sizeOf(page)
            } finally {
                page.destroy()
            }
        }
    }
}

private fun requireInside(page: PageIndex, pageCount: Int) =
    require(page.value < pageCount) { "$page is outside the document ($pageCount pages)" }

/** Page [index] of [document], loaded and kept among these, for an edit. Called under the document lock. */
internal fun MutableMap<Int, Page>.toEdit(document: Document, index: Int): PDFPage {
    val loaded = try {
        this[index] ?: document.loadPage(index).also { this[index] = it }
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        throw DocumentDamagedException(PageIndex(index), e)
    }
    return checkNotNull(loaded as? PDFPage) { "Only a PDF can be edited" }
}

/** Takes the last step of [journal] back, or makes it again ([redo]), with these pages loaded unless it changes the pages. */
private fun MutableMap<Int, Page>.stepped(document: Document, journal: DocumentJournal, redo: Boolean): EditResult {
    if (journal.nextChangesPages(redo)) letGo()
    return keptOverStep(document) { if (redo) journal.redo() else journal.undo() }
}

/**
 * Takes a [step] back or makes it again, letting go of these pages of [document] if they were loaded to be drawn anew and
 * are not any more, or the other way round ([AskedDrawings]): MuPDF decides that as it loads a page.
 */
private inline fun MutableMap<Int, Page>.keptOverStep(document: Document, step: () -> EditResult): EditResult {
    val before = isAskedToDraw(document)
    return step().also { if (isAskedToDraw(document) != before) letGo() }
}

private fun isAskedToDraw(document: Document): Boolean = document is PDFDocument && AskedDrawings.isAsked(document)

/** Lets go of loaded pages, which are loaded again when needed. */
internal fun MutableMap<Int, Page>.letGo() {
    values.forEach { it.destroy() }
    clear()
}

/** A MuPDF cookie, and whether the caller asked to abort the work it belongs to. */
private class Abort(val cookie: Cookie) {
    @Volatile
    var requested = false
}

/** Interprets [page] into a new display list; null if the build was aborted, since a partial list must not be kept. */
private fun buildDisplayList(page: Page, abort: Abort): DisplayListCache.Entry? {
    val bounds = page.bounds
    // onPage reports this as damage of the page.
    val size = sizeOf(page) ?: error("Unusable page bounds $bounds")
    val list = DisplayList(bounds)
    val device = DisplayListDevice(list)
    try {
        page.run(device, Matrix.Identity(), abort.cookie)
        device.close()
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        list.destroy()
        throw e
    } finally {
        device.destroy()
    }
    if (abort.requested) {
        list.destroy()
        return null
    }
    return DisplayListCache.Entry(list, DisplayListCache.Origin(bounds.x0, bounds.y0), size)
}

/** The displayed size of [page]; null if MuPDF reports bounds no page can have (for example an infinite UserUnit). */
private fun sizeOf(page: Page): PageSize? {
    val bounds = page.bounds
    return PageSize.orNull(bounds.x1 - bounds.x0, bounds.y1 - bounds.y0)
}

/**
 * Runs [block], aborting MuPDF through the cookie if the caller is cancelled meanwhile.
 */
private suspend fun <T> runAbortable(abort: Abort, block: (Abort) -> T): T = coroutineScope {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            abort.requested = true
            abort.cookie.abort()
        }
    }
    try {
        val result = block(abort)
        currentCoroutineContext().ensureActive()
        result
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        // An aborted render surfaces as a MuPDF error, possibly reported as damage; it is the cancellation it is.
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        // The cookie must outlive the watcher, which may still call abort().
        withContext(NonCancellable) {
            watcher.cancel()
            watcher.join()
        }
    }
}
