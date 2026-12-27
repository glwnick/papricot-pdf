// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.system.ErrnoException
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
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.engine.api.SignReport
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.engine.api.openUninterruptibly
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** App side of one document open in the engine process. */
internal class RemoteSession(
    internal val remote: IEngineSession,
    override val info: DocumentInfo,
    private val memoryPool: SharedMemoryPool,
) : DocumentSession {
    /** Follows what edits, undos and redos say became of the pages. */
    @Volatile
    override var pageCount: Int = info.pageCount
        private set

    /** Edits, undos and redos are sent one at a time, so each reply is about the pages the last one left. */
    private val editing = Mutex()

    /** Goes up as an edit, undo or redo is sent and again once its reply is taken in, so it is odd while one is on its way. */
    private val steps = AtomicInteger()

    private val closed = AtomicBoolean(false)
    private val nextRequestId = AtomicLong()

    override suspend fun hiddenData(): Map<HiddenData, Int> {
        val counts = IntArray(HiddenData.entries.size)
        check(null, call { remote.hiddenData(counts) })
        return HiddenData.entries.associateWith { counts[it.ordinal] }.filterValues { it > 0 }
    }

    override suspend fun pendingRedactions(withTitles: Boolean): PendingRedactions {
        val counts = IntArray(EngineProtocol.REDACTION_COUNTS)
        check(null, call { remote.pendingRedactions(withTitles, counts) })
        val (marks, pages, titles) = counts
        return PendingRedactions(marks, pages, titles)
    }

    override suspend fun metadata(): DocumentMetadata =
        MetadataReplies.decode(call { remote.metadata().also { check(null, it.error) } })

    override suspend fun pageSize(page: PageIndex): PageSize {
        val reply = call { remote.pageSize(page.value).also { check(page, it.error) } }
        return PageSize.orNull(reply.width, reply.height) ?: throw DocumentDamagedException(page)
    }

    override suspend fun pageSizes(first: PageIndex, count: Int): List<PageSize?> {
        DocumentSession.requirePageRange(first, count, pageCount)
        val id = nextRequestId.incrementAndGet()
        val reply = call(onCancel = { remote.cancel(id) }) { remote.pageSizes(id, first.value, count).also { check(null, it.error) } }
        val sizes = reply.sizes
        // The engine is the untrusted side: a reply of the wrong shape counts as damage, and unusable sizes as unknown.
        if (sizes == null || sizes.size != count * 2) throw DocumentDamagedException(null)
        return List(count) { index -> PageSize.orNull(sizes[index * 2], sizes[index * 2 + 1]) }
    }

    override suspend fun render(request: RenderRequest): RenderedPixels = drawn(request.region) { memory ->
        val region = request.region
        val id = nextRequestId.incrementAndGet()
        call(onCancel = { remote.cancel(id) }) {
            val error = remote.render(id, request.page.value, request.zoom, region.left, region.top, region.width, region.height, memory)
            check(request.page, error)
        }
    }

    override suspend fun previewSignature(look: SignatureAppearance, width: Float, height: Float, zoom: Float): RenderedPixels =
        drawn(DocumentSigning.previewRegion(width, height, zoom)) { memory ->
            ofMemory { look.picture?.let(StampParcels::shared) }.use { picture ->
                call { check(null, remote.previewSignature(look.lines.toTypedArray(), picture, width, height, zoom, memory)) }
            }
        }

    /** The pixels of [region] that [draw] has the engine draw into shared memory. */
    private suspend fun drawn(region: PixelRegion, draw: suspend (SharedMemory) -> Unit): RenderedPixels {
        checkOpen()
        val memory = ofMemory { memoryPool.take(region.width * region.height * BYTES_PER_PIXEL) }
        var handedOut = false
        try {
            draw(memory)
            val pixels = SharedRenderedPixels(region.width, region.height, memory, ofMemory { memory.mapReadOnly() }, memoryPool)
            handedOut = true
            return pixels
        } finally {
            // A failed or cancelled render's region may still be written by the engine; it is not reused.
            if (!handedOut) memory.close()
        }
    }

    /** Without memory to share with the engine it is as good as gone: the document must be closed, which frees some. */
    private inline fun <T> ofMemory(get: () -> T): T = try {
        get()
    } catch (e: ErrnoException) {
        throw EngineDiedException(e)
    }

    override suspend fun text(page: PageIndex): String =
        call { remote.text(page.value).also { check(page, it.error) } }.text.orEmpty()

    override suspend fun areas(page: PageIndex, kind: PageAreaKind): List<Rect> =
        boxesOf(page, call { remote.areas(page.value, kind.ordinal).also { check(page, it.error) } }).take(kind.max)

    /** The engine is the untrusted side: a reply of the wrong shape counts as damage, and unusable boxes are left out. */
    private fun boxesOf(page: PageIndex, reply: BoxesReply): List<Rect> {
        val boxes = reply.boxes ?: FloatArray(0)
        if (boxes.size % FLOATS_PER_BOX != 0) throw DocumentDamagedException(page)
        return boxes.asList().chunked(FLOATS_PER_BOX).mapNotNull(::usableBox)
    }

    override suspend fun textLayout(page: PageIndex): TextLayout {
        val text = StringBuilder()
        val parts = mutableListOf<FloatArray>()
        do {
            val id = nextRequestId.incrementAndGet()
            val reply = call(onCancel = { remote.cancel(id) }) {
                remote.textLayout(id, page.value, text.length).also { check(page, it.error) }
            }
            val part = reply.text.orEmpty()
            val corners = reply.corners ?: FloatArray(0)
            // The engine is the untrusted side: what is not characters with places counts as damage, and text without end ends.
            val isLayout = corners.size == part.length * TextLayout.FLOATS_PER_CHAR && corners.all { it.isFinite() }
            if (!isLayout || text.length + part.length > TextLayout.MAX_LENGTH) throw DocumentDamagedException(page)
            text.append(part)
            parts += corners
        } while (reply.more && part.isNotEmpty())
        val all = FloatArray(text.length * TextLayout.FLOATS_PER_CHAR)
        var at = 0
        for (part in parts) {
            part.copyInto(all, at)
            at += part.size
        }
        return TextLayout(text.toString(), all)
    }

    override suspend fun search(page: PageIndex, query: SearchQuery): List<SearchHit> {
        val hits = mutableListOf<SearchHitParcel>()
        do {
            val id = nextRequestId.incrementAndGet()
            val reply = call(onCancel = { remote.cancel(id) }) {
                remote.search(id, page.value, query.text, query.matchCase, query.wholeWords, hits.size).also { check(page, it.error) }
            }
            val part = reply.hits.orEmpty().filterNotNull()
            hits += part
            // The engine is the untrusted side: matches without end end here.
        } while (reply.more && part.isNotEmpty() && hits.size < SearchHit.MAX_ON_PAGE)
        // Nor does it say what is a match: those that are not quads in a text are left out.
        return hits.take(SearchHit.MAX_ON_PAGE).mapNotNull(::usableHit)
    }

    private fun usableHit(hit: SearchHitParcel): SearchHit? {
        val quads = hit.quads ?: FloatArray(0)
        val text = hit.excerpt.orEmpty()
        val areQuads = quads.isNotEmpty() && quads.size % EngineProtocol.FLOATS_PER_QUAD == 0 && quads.all { it.isFinite() }
        val isInText = hit.start in 0 until hit.end && hit.end <= text.length
        return if (areQuads && isInText) SearchHit(EngineProtocol.decodeQuads(quads), SearchExcerpt(text, hit.start, hit.end)) else null
    }

    override suspend fun links(page: PageIndex): List<Link> {
        val reply = call { remote.links(page.value).also { check(page, it.error) } }
        return reply.links.orEmpty().filterNotNull().mapNotNull { link ->
            val target = targetOf(link.page, link.x, link.y, link.uri)
            val bounds = usableBox(listOf(link.left, link.top, link.right, link.bottom))
            if (target != null && bounds != null) Link(bounds, target) else null
        }
    }

    override suspend fun outline(): List<OutlineItem> {
        val entries = outlineEntries()
        var index = 0
        fun build(depth: Int): List<OutlineItem> {
            val items = mutableListOf<OutlineItem>()
            while (index < entries.size && entries[index].depth == depth) {
                val entry = entries[index++]
                val target = targetOf(entry.page, entry.x, entry.y, entry.uri)
                // The engine is the untrusted side: nesting beyond any real outline ends the outline there.
                items += OutlineItem(entry.title.orEmpty(), target, if (depth < MAX_OUTLINE_DEPTH) build(depth + 1) else emptyList())
            }
            return items
        }
        return build(depth = 0)
    }

    /** The outline's entries in order; the engine sends as many at a time as fit a reply. */
    private suspend fun outlineEntries(): List<OutlineEntryParcel> {
        val entries = mutableListOf<OutlineEntryParcel>()
        do {
            val id = nextRequestId.incrementAndGet()
            val reply = call(onCancel = { remote.cancel(id) }) { remote.outline(id, entries.size).also { check(null, it.error) } }
            val part = reply.entries.orEmpty().filterNotNull()
            entries += part
            // The engine is the untrusted side: an outline without end ends here.
        } while (reply.more && part.isNotEmpty() && entries.size < MAX_OUTLINE_ENTRIES)
        return entries
    }

    override suspend fun annotations(page: PageIndex): List<Annotation> {
        val annotations = mutableListOf<Annotation>()
        do {
            val reply = call { remote.annotations(page.value, annotations.size).also { check(page, it.error) } }
            val part = reply.annotations.orEmpty().filterNotNull()
            // The engine is the untrusted side: an annotation of the wrong shape counts as damage, and a list without end ends.
            annotations += part.map { parcel -> decoded(page) { AnnotationParcels.decodeAnnotation(parcel) } }
        } while (reply.more && part.isNotEmpty() && annotations.size < DocumentEditing.MAX_ANNOTATIONS)
        return annotations.take(DocumentEditing.MAX_ANNOTATIONS)
    }

    override suspend fun formWidgets(page: PageIndex): List<FormWidget> {
        val widgets = mutableListOf<FormWidget>()
        do {
            val reply = call { remote.formWidgets(page.value, widgets.size).also { check(page, it.error) } }
            val part = reply.widgets.orEmpty().filterNotNull()
            // The engine is the untrusted side: a widget of the wrong shape counts as damage, and a list without end ends.
            widgets += part.map { parcel -> decoded(page) { FormParcels.decode(parcel) } }
        } while (reply.more && part.isNotEmpty() && widgets.size < DocumentForms.MAX_WIDGETS)
        return widgets.take(DocumentForms.MAX_WIDGETS)
    }

    override suspend fun edit(edit: DocumentEdit, scripts: FormScripts): EditResult {
        if (edit !is DocumentEdit.PageEdit) {
            if (edit is DocumentEdit.AddOutlineEntries) {
                require(edit.entries.all { it.page.value < pageCount }) { "An outline entry goes outside the document" }
            }
            if (edit is DocumentEdit.InsertPages) return editResult(null) { SourceTransfer.insert(edit, remote) }
            val parcel = DocumentEdits.encode(edit).also { it.scripts = scripts != FormScripts.Off }
            return editResult(null) { remote.editDocument(parcel) }
        }
        require(edit.page.value < pageCount) { "${edit.page} is outside the document ($pageCount pages)" }
        val page = edit.page.value
        return editResult(edit.page) {
            when (edit) {
                is DocumentEdit.AddAnnotation -> remote.edit(page, EngineProtocol.EDIT_ADD, 0, AnnotationParcels.encode(edit.content))
                is DocumentEdit.ChangeAnnotation ->
                    remote.edit(page, EngineProtocol.EDIT_CHANGE, edit.id.value, AnnotationParcels.encode(edit.content))
                is DocumentEdit.FieldEdit -> fill(edit, scripts)
                is DocumentEdit.AddStamp -> {
                    val (stamp, picture) = StampParcels.encode(edit)
                    picture.use { remote.addStamp(page, stamp, it) }
                }
                else -> remote.editAnnotations(page, checkNotNull(AnnotationsEdits.encode(edit)))
            }
        }
    }

    private fun fill(edit: DocumentEdit.FieldEdit, scripts: FormScripts): EditReply {
        val answers = (scripts as? FormScripts.On)?.answers?.map { it.ordinal }?.toIntArray()
        val (action, value, values) = when (edit) {
            is DocumentEdit.FillField -> Triple(EngineProtocol.EDIT_FILL, edit.value, null)
            is DocumentEdit.ChooseOptions -> Triple(EngineProtocol.EDIT_CHOOSE, null, edit.values.toTypedArray())
            is DocumentEdit.ToggleField -> Triple(EngineProtocol.EDIT_TOGGLE, null, null)
        }
        return remote.fillField(edit.page.value, action, edit.widget.value, value, values, answers)
    }

    override suspend fun addFont(id: String, file: DocumentSource) {
        val error = call { SourceTransfer.addFont(id, file, remote) }
        if (error == EngineProtocol.ERROR_NOT_WRITTEN) throw IOException("The font cannot be read")
        check(null, error)
    }

    override suspend fun undo(): EditResult = editResult(null) { remote.undo() }

    override suspend fun redo(): EditResult = editResult(null) { remote.redo() }

    override suspend fun countMissingFields(): Int = call { remote.countMissingFields().also { check(null, maxOf(0, -it)) } }

    override suspend fun editState(): EditState =
        EditReplies.decodeState(call { remote.editState().also { check(null, it.error) } })

    /**
     * The engine gets its own descriptor of [target], which it reads the document from once saved and closes when it no
     * longer does; this side never reads it, so it closes [target] as soon as the session owns it. Sent whole: a save is
     * not cancelled once it began.
     */
    override suspend fun save(target: WritableDocumentFile): SaveReport {
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        val reply = withContext(NonCancellable) {
            call { ParcelFileDescriptor.dup(target.fileDescriptor).use { remote.save(it) } }
        }
        check(null, reply.error)
        target.close()
        return decoded(null) { SaveReport(reply.incremental, reply.size, reply.settled?.map(::PageIndex).orEmpty()) }
    }

    /** The engine writes through its own copy of the file's descriptor. */
    override suspend fun protect(protection: Protection, target: WritableDocumentFile, owner: DocumentPassword?): Boolean {
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        val passwords = protection as? Protection.Passwords
        val denied = passwords?.denied.orEmpty().map { it.ordinal }.toIntArray()
        val error = withContext(NonCancellable) {
            call {
                ParcelFileDescriptor.dup(target.fileDescriptor).use {
                    remote.protect(passwords?.open?.value, passwords?.owner?.value, denied, owner?.value, it)
                }
            }
        }
        if (error == EngineProtocol.ERROR_OWNER_ONLY) return false
        check(null, error)
        return true
    }

    override suspend fun hasMoreThanPages(): Boolean {
        val found = BooleanArray(1)
        check(null, call { remote.hasMoreThanPages(found) })
        return found.single()
    }

    override suspend fun writeForPrint(work: WritableDocumentFile, target: WritableDocumentFile, annotations: Boolean) {
        require(work is FileDescriptorFile && target is FileDescriptorFile) { "The isolated engine writes only into file descriptors" }
        val error = withContext(NonCancellable) {
            call {
                ParcelFileDescriptor.dup(work.fileDescriptor).use { made ->
                    ParcelFileDescriptor.dup(target.fileDescriptor).use { remote.writeForPrint(made, it, annotations) }
                }
            }
        }
        if (error == EngineProtocol.ERROR_NOT_WRITTEN) throw IOException("The document cannot be written for a printer")
        check(null, error)
    }

    override suspend fun startCompressing(work: WritableDocumentFile): Compression {
        require(work is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        return openUninterruptibly(Dispatchers.IO, close = Compression::close) {
            check(!closed.get()) { "The session is closed" }
            val reply = try {
                ParcelFileDescriptor.dup(work.fileDescriptor).use(remote::startCompressing)
            } catch (e: RemoteException) {
                throw EngineDiedException(e)
            }
            check(null, reply.error)
            RemoteCompression(reply.compression ?: throw EngineDiedException(null))
        }
    }

    /** The engine writes through its own copy of the file's descriptor. */
    override suspend fun extractPages(pages: List<PageIndex>, target: WritableDocumentFile) {
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        DocumentSession.requireExtractable(pages, pageCount)
        val numbers = pages.map { it.value }.toIntArray()
        val id = nextRequestId.incrementAndGet()
        val error = call(onCancel = { remote.cancel(id) }) {
            ParcelFileDescriptor.dup(target.fileDescriptor).use { remote.extractPages(id, numbers, it) }
        }
        if (error == EngineProtocol.ERROR_NOT_WRITTEN) throw IOException("The pages cannot be written")
        check(null, error)
    }

    /** The engine writes through its own copy of the file's descriptor and has [signer] called here, once. */
    override suspend fun sign(signature: NewSignature, signer: DocumentSigner, target: WritableDocumentFile): SignReport {
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        val stub = SignerStub(signer)
        val (parcel, picture) = ofMemory { SignatureParcels.encode(signature, signer.maxBytes) }
        val reply = picture.use {
            withContext(NonCancellable) {
                call {
                    ParcelFileDescriptor.dup(target.fileDescriptor).use { file ->
                        remote.sign(signature.place.page.value, parcel, it, stub, file)
                    }
                }
            }
        }
        if (reply.error == EngineProtocol.ERROR_SIGNER) throw stub.failure ?: DocumentDamagedException(null)
        check(null, reply.error)
        return SignReport(reply.fieldName.orEmpty(), reply.size)
    }

    override suspend fun signatures(): List<DocumentSignature> {
        val parcels = mutableListOf<ReadSignatureParcel>()
        do {
            val id = nextRequestId.incrementAndGet()
            val reply = call(onCancel = { remote.cancel(id) }) { remote.signatures(id, parcels.size).also { check(null, it.error) } }
            val part = reply.signatures.orEmpty().filterNotNull()
            parcels += part
        } while (reply.more && part.isNotEmpty() && parcels.size < DocumentSignature.MAX_IN_DOCUMENT)
        return parcels.take(DocumentSignature.MAX_IN_DOCUMENT).mapIndexed { index, parcel ->
            val contents = contentsOf(index, parcel.contentsSize)
            decoded(null) { ReadSignatures.decode(parcel, contents) }
        }
    }

    /** The [size] bytes of signature [index] of those last read; the engine is the untrusted side, so any others count as damage. */
    private suspend fun contentsOf(index: Int, size: Int): ByteArray {
        if (size !in 0..DocumentSignature.MAX_CONTENTS) throw DocumentDamagedException(null)
        val contents = ByteArray(size)
        var filled = 0
        while (filled < size) {
            val part = call { remote.signatureContents(index, filled).also { check(null, it.error) } }.bytes ?: ByteArray(0)
            if (part.isEmpty() || part.size > size - filled) throw DocumentDamagedException(null)
            part.copyInto(contents, filled)
            filled += part.size
        }
        return contents
    }

    override suspend fun digestOf(covered: SignedBytes, algorithm: DigestAlgorithm): ByteArray {
        val id = nextRequestId.incrementAndGet()
        val reply = call(onCancel = { remote.cancel(id) }) {
            remote.digestOf(id, covered.firstEnd, covered.secondStart, covered.end, algorithm.ordinal).also { check(null, it.error) }
        }
        return reply.bytes ?: throw DocumentDamagedException(null)
    }

    /** Sends an edit, undo or redo, which the engine makes whole or not at all, so it is not cancelled once sent. */
    private suspend fun editResult(page: PageIndex?, send: () -> EditReply): EditResult = withContext(NonCancellable) {
        editing.withLock {
            val _ = steps.incrementAndGet()
            try {
                val reply = call(isStep = true) { send() }
                check(reply.error != EngineProtocol.ERROR_NO_STEP) { "There is nothing to undo or redo" }
                check(page, reply.error)
                decoded(page) { EditReplies.decodeResult(reply, pageCount) }
                    .also { result -> result.pages?.let { pageCount = it.order.pageCount } }
            } finally {
                val _ = steps.incrementAndGet()
            }
        }
    }

    /** The engine is the untrusted side: what does not decode counts as damage. */
    private inline fun <T> decoded(page: PageIndex?, decode: () -> T): T = try {
        decode()
    } catch (e: IllegalArgumentException) {
        throw DocumentDamagedException(page, e)
    }

    override suspend fun pageLabels(): PageLabels {
        val id = nextRequestId.incrementAndGet()
        val reply = call(onCancel = { remote.cancel(id) }) { remote.pageLabels(id).also { check(null, it.error) } }
        val firsts = reply.firsts ?: IntArray(0)
        val count = firsts.size
        // The engine is the untrusted side: a reply of the wrong shape counts as damage, and PageLabels.of drops ranges
        // outside the document.
        val styles = reply.styles?.takeIf { it.size == count } ?: throw DocumentDamagedException(null)
        val prefixes = reply.prefixes?.takeIf { it.size == count } ?: throw DocumentDamagedException(null)
        val starts = reply.starts?.takeIf { it.size == count } ?: throw DocumentDamagedException(null)
        val ranges = (0 until count).filter { firsts[it] >= 0 }.map { index ->
            PageLabelRange(
                PageIndex(firsts[index]),
                EngineProtocol.decodeLabelStyle(styles[index]),
                prefixes[index].orEmpty(),
                starts[index]
            )
        }
        return PageLabels.of(ranges, pageCount)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            remote.close()
        } catch (expected: RemoteException) {
            // The engine is gone, and the document with it.
        }
    }

    private fun checkOpen() = check(!closed.get()) { "The session is closed" }

    /**
     * Makes a [binderCall] and maps binder failures to the engine API's errors.
     * Unless it is an edit itself ([isStep]), what it asked for may have gone with one made meanwhile: that is reported as
     * damage, as the caller could not know.
     */
    private suspend fun <T> call(onCancel: (() -> Unit)? = null, isStep: Boolean = false, block: () -> T): T {
        checkOpen()
        val before = steps.get()
        try {
            return binderCall(onCancel, block)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            throw engineErrorOf(e, isOvertaken = !isStep && (before % 2 != 0 || steps.get() != before))
        }
    }

    /** What a call that ended with [e] reports; [isOvertaken] says that the document was edited meanwhile. */
    private fun engineErrorOf(e: Exception, isOvertaken: Boolean): Exception = when {
        e is RemoteException -> EngineDiedException(e)
        isOvertaken && e is IllegalArgumentException -> DocumentDamagedException(null, e)
        // An illegal argument is the caller's: the engine checks what only it knows, such as whether a region is on its
        // page. The other two are the API's own.
        e is CancellationException || e is EngineException || e is IllegalArgumentException -> e
        closed.get() -> IllegalStateException("The session is closed", e)
        // The engine, the untrusted side, sent what it never should.
        else -> DocumentDamagedException(null, e)
    }

    /** Turns an error code from the engine into the engine API's exception. */
    private fun check(page: PageIndex?, error: Int) {
        when (error) {
            EngineProtocol.OK -> Unit
            // Only reported when this side asked to cancel; the coroutine is cancelled and the result is discarded.
            EngineProtocol.ERROR_CANCELLED -> throw CancellationException("The engine aborted the call")
            else -> throw DocumentDamagedException(page)
        }
    }

    private fun targetOf(page: Int, x: Float, y: Float, uri: String?): LinkTarget? = when {
        uri != null -> LinkTarget.External(uri)
        page in 0 until pageCount -> LinkTarget.Page(PageIndex(page), if (x.isFinite() && y.isFinite()) Point(x, y) else null)
        else -> null
    }

    private class SharedRenderedPixels(
        override val width: Int,
        override val height: Int,
        private val memory: SharedMemory,
        private val mapping: ByteBuffer,
        private val pool: SharedMemoryPool,
    ) : RenderedPixels {
        private val closed = AtomicBoolean(false)

        override val rowBytes: Int = width * BYTES_PER_PIXEL

        override val pixels: ByteBuffer
            get() {
                check(!closed.get()) { "RenderedPixels is closed" }
                return mapping.asReadOnlyBuffer()
            }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            SharedMemory.unmap(mapping)
            pool.give(memory)
        }
    }

    private companion object {
        const val BYTES_PER_PIXEL = 4
        const val FLOATS_PER_BOX = 4

        /** A box from its left, top, right and bottom, or null if it is not a rectangle. */
        fun usableBox(box: List<Float>): Rect? {
            val (left, top, right) = box
            val bottom = box.last()
            return if (box.all { it.isFinite() } && left <= right && top <= bottom) Rect(left, top, right, bottom) else null
        }

        /** Deeper than any outline a reader could use. */
        const val MAX_OUTLINE_DEPTH = 64

        /** More than the engine ever sends. */
        const val MAX_OUTLINE_ENTRIES = 100_000
    }
}
