// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.engine.mupdf.MuPdfSession
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.CoroutineScope
import kotlin.math.min

/**
 * Engine side of one open document. Owns [session] and [source] and closes both when the app closes the session
 * (the source only once nothing reads the document any more).
 * Failures reach the app as [EngineCalls] tells them.
 */
internal class EngineSessionBinder(val session: MuPdfSession, private val source: AutoCloseable) : IEngineSession.Stub() {
    private val calls = EngineCalls()

    /** The outline while the app reads it in parts. */
    @Volatile
    private var outline: List<OutlineEntryParcel>? = null

    /** The matches of a page while the app reads them in parts. */
    @Volatile
    private var matches: PageMatches? = null

    /** The text of a page while the app reads it in parts. */
    @Volatile
    private var layout: PageLayout? = null

    /** The annotations of a page while the app reads them in parts; dropped by every edit. */
    @Volatile
    private var annotations: PageAnnotationParts? = null

    private class PageLayout(val page: Int, val text: TextLayout)

    private class PageAnnotationParts(val page: Int, val annotations: List<AnnotationParcel>)

    /** The form widgets of a page while the app reads them in parts; dropped by every edit. */
    private var widgets: PageWidgetParts? = null

    private class PageWidgetParts(val page: Int, val widgets: List<FormWidgetParcel>)

    /** The signatures last read, whose contents the app reads after them. */
    @Volatile
    private var signatures: List<DocumentSignature> = emptyList()

    private class PageMatches(val page: Int, val query: SearchQuery, val hits: List<SearchHitParcel>)

    override fun pageSize(page: Int): PageSizeReply {
        val reply = PageSizeReply()
        reply.error = call {
            val size = session.pageSize(PageIndex(page))
            reply.width = size.width
            reply.height = size.height
        }
        return reply
    }

    override fun pageSizes(requestId: Long, first: Int, count: Int): PageSizesReply {
        val reply = PageSizesReply()
        reply.error = calls.run(requestId) {
            val sizes = session.pageSizes(PageIndex(first), count)
            reply.sizes = FloatArray(sizes.size * 2) { index ->
                val size = sizes[index / 2]
                when {
                    size == null -> Float.NaN
                    index % 2 == 0 -> size.width
                    else -> size.height
                }
            }
        }
        return reply
    }

    override fun render(requestId: Long, page: Int, zoom: Float, left: Int, top: Int, width: Int, height: Int, target: SharedMemory): Int =
        target.use { memory ->
            val request = RenderRequest(PageIndex(page), zoom, PixelRegion(left, top, width, height))
            val buffer = memory.mapReadWrite()
            try {
                calls.run(requestId) { session.renderInto(request, buffer) }
            } finally {
                SharedMemory.unmap(buffer)
            }
        }

    override fun cancel(requestId: Long) {
        calls.cancel(requestId)
    }

    override fun metadata(): MetadataReply {
        var reply = MetadataReply()
        val error = call { reply = MetadataReplies.encode(session.metadata()) }
        return reply.also { it.error = error }
    }

    override fun hiddenData(counts: IntArray): Int = call {
        for ((kind, count) in session.hiddenData()) if (kind.ordinal < counts.size) counts[kind.ordinal] = count
    }

    override fun pendingRedactions(withTitles: Boolean, counts: IntArray): Int = call {
        val pending = session.pendingRedactions(withTitles)
        val values = intArrayOf(pending.marks, pending.pages, pending.titles)
        for (place in counts.indices.intersect(values.indices)) counts[place] = values[place]
    }

    override fun text(page: Int): TextReply {
        val reply = TextReply()
        reply.error = call { reply.text = session.text(PageIndex(page)) }
        return reply
    }

    override fun areas(page: Int, kind: Int): BoxesReply {
        val areaKind = requireNotNull(PageAreaKind.entries.getOrNull(kind)) { "Unknown kind of area: $kind" }
        val reply = BoxesReply()
        // At most a small part of binder's 1 MB.
        reply.error = call { reply.boxes = flatten(session.areas(PageIndex(page), areaKind).take(areaKind.max)) }
        return reply
    }

    /** Boxes as four floats each: left, top, right and bottom. */
    private fun flatten(boxes: List<Rect>): FloatArray = FloatArray(boxes.size * FLOATS_PER_BOX) { index ->
        val box = boxes[index / FLOATS_PER_BOX]
        when (index % FLOATS_PER_BOX) {
            0 -> box.left
            1 -> box.top
            2 -> box.right
            else -> box.bottom
        }
    }

    override fun textLayout(requestId: Long, page: Int, first: Int): TextLayoutReply {
        val reply = TextLayoutReply()
        reply.error = calls.run(requestId) {
            val known = layout?.takeIf { first > 0 && it.page == page }
            val text = known?.text ?: session.textLayout(PageIndex(page))
            require(first in 0..text.length) { "Character $first of ${text.length}" }
            val end = min(text.length, first + MAX_LAYOUT_CHARS)
            reply.text = text.text.substring(first, end)
            reply.corners = text.corners(first, end)
            reply.more = end < text.length
            layout = if (reply.more) known ?: PageLayout(page, text) else null
        }
        return reply
    }

    override fun search(requestId: Long, page: Int, text: String, matchCase: Boolean, wholeWords: Boolean, first: Int): SearchReply {
        val reply = SearchReply()
        reply.error = calls.run(requestId) {
            val query = SearchQuery(text, matchCase, wholeWords)
            val known = matches?.takeIf { first > 0 && it.page == page && it.query == query }
            val hits = known?.hits ?: session.search(PageIndex(page), query).map(::parcelOf)
            require(first in 0..hits.size) { "Match $first of ${hits.size}" }
            val sent = fitting(hits.subList(first, hits.size)) {
                ENTRY_BYTES + it.quads.size * Float.SIZE_BYTES + textBytes(it.excerpt)
            }
            reply.hits = sent.toTypedArray()
            reply.more = first + sent.size < hits.size
            matches = if (reply.more) known ?: PageMatches(page, query, hits) else null
        }
        return reply
    }

    override fun links(page: Int): LinksReply {
        val reply = LinksReply()
        reply.error = call {
            val links = session.links(PageIndex(page)).map { link ->
                LinkParcel().apply {
                    left = link.bounds.left
                    top = link.bounds.top
                    right = link.bounds.right
                    bottom = link.bounds.bottom
                    val target = Target.of(link.target)
                    this.page = target.page
                    x = target.x
                    y = target.y
                    uri = target.uri
                }
            }
            reply.links = fitting(links) { ENTRY_BYTES + textBytes(it.uri) }.toTypedArray()
        }
        return reply
    }

    override fun outline(requestId: Long, first: Int): OutlineReply {
        val reply = OutlineReply()
        reply.error = calls.run(requestId) {
            val entries = outline ?: flattened(session.outline()).also { outline = it }
            require(first in 0..entries.size) { "Outline entry $first of ${entries.size}" }
            val sent = fitting(entries.subList(first, entries.size)) { ENTRY_BYTES + textBytes(it.title) + textBytes(it.uri) }
            reply.entries = sent.toTypedArray()
            reply.more = first + sent.size < entries.size
            // Read again if it is ever asked for again, rather than kept for that.
            if (!reply.more) outline = null
        }
        return reply
    }

    override fun pageLabels(requestId: Long): PageLabelsReply {
        val reply = PageLabelsReply()
        reply.error = calls.run(requestId) {
            // Binder transactions are limited to 1 MB for the whole process; labels too large to send are left
            // out, so pages are numbered, rather than failing as if the engine had died.
            val ranges = session.pageLabels().ranges.takeIf { ranges ->
                ranges.sumOf { it.prefix.length.toLong() * Char.SIZE_BYTES + LABEL_RANGE_BYTES } <= MAX_LABEL_BYTES
            }.orEmpty()
            reply.firsts = IntArray(ranges.size) { ranges[it].first.value }
            reply.styles = IntArray(ranges.size) { EngineProtocol.encodeLabelStyle(ranges[it].style) }
            reply.prefixes = Array(ranges.size) { ranges[it].prefix }
            reply.starts = IntArray(ranges.size) { ranges[it].start }
        }
        return reply
    }

    override fun annotations(page: Int, first: Int): AnnotationsReply {
        val reply = AnnotationsReply()
        reply.error = call {
            val known = annotations?.takeIf { first > 0 && it.page == page }
            val all = known?.annotations ?: session.annotations(PageIndex(page)).map(AnnotationParcels::encode)
            require(first in 0..all.size) { "Annotation $first of ${all.size}" }
            // Each annotation fits a reply on its own (AnnotationContent's limits).
            val sent = fitting(all.subList(first, all.size), AnnotationParcels::bytesOf)
            reply.annotations = sent.toTypedArray()
            reply.more = first + sent.size < all.size
            annotations = if (reply.more) known ?: PageAnnotationParts(page, all) else null
        }
        return reply
    }

    override fun formWidgets(page: Int, first: Int): FormWidgetsReply {
        val reply = FormWidgetsReply()
        reply.error = call {
            val known = widgets?.takeIf { first > 0 && it.page == page }
            val all = known?.widgets ?: session.formWidgets(PageIndex(page)).map(FormParcels::encode)
            require(first in 0..all.size) { "Widget $first of ${all.size}" }
            // Each widget fits a reply on its own (FormWidget's limits).
            val sent = fitting(all.subList(first, all.size), FormParcels::bytesOf)
            reply.widgets = sent.toTypedArray()
            reply.more = first + sent.size < all.size
            widgets = if (reply.more) known ?: PageWidgetParts(page, all) else null
        }
        return reply
    }

    override fun fillField(page: Int, action: Int, widget: Int, value: String?, values: Array<String?>?, answers: IntArray?): EditReply {
        val scripts = if (answers == null) FormScripts.Off else FormScripts.On(answers.map(::buttonOf))
        val index = PageIndex(page)
        val edit = when (action) {
            EngineProtocol.EDIT_FILL -> DocumentEdit.FillField(index, WidgetId(widget), requireNotNull(value) { "A fill without a value" })
            EngineProtocol.EDIT_CHOOSE -> DocumentEdit.ChooseOptions(
                index,
                WidgetId(widget),
                requireNotNull(values) { "A choice without values" }.map { requireNotNull(it) { "A choice of no value" } },
            )
            EngineProtocol.EDIT_TOGGLE -> DocumentEdit.ToggleField(index, WidgetId(widget))
            else -> throw IllegalArgumentException("Unknown edit: $action")
        }
        return editReply { made(edit, scripts) }
    }

    /** Makes [edit], which must end in time if scripts run. */
    private suspend fun made(edit: DocumentEdit, scripts: FormScripts): EditResult =
        session.edit(edit, scripts)

    private fun buttonOf(answer: Int): ScriptButton =
        requireNotNull(ScriptButton.entries.getOrNull(answer)) { "Unknown answer: $answer" }

    override fun edit(page: Int, action: Int, id: Int, content: AnnotationParcel?): EditReply {
        val index = PageIndex(page)
        val edit = when (action) {
            EngineProtocol.EDIT_ADD -> DocumentEdit.AddAnnotation(index, AnnotationParcels.decodeContent(requireNotNull(content)))
            EngineProtocol.EDIT_CHANGE ->
                DocumentEdit.ChangeAnnotation(index, AnnotationId(id), AnnotationParcels.decodeContent(requireNotNull(content)))
            else -> throw IllegalArgumentException("Unknown edit: $action")
        }
        return editReply { session.edit(edit) }
    }

    override fun editAnnotations(page: Int, edit: AnnotationsEditParcel): EditReply =
        editReply { session.edit(AnnotationsEdits.decode(PageIndex(page), edit)) }

    override fun addStamp(page: Int, stamp: StampParcel, picture: SharedMemory?): EditReply = try {
        editReply { session.edit(StampParcels.decode(PageIndex(page), stamp, picture)) }
    } finally {
        picture?.close()
    }

    override fun editDocument(edit: DocumentEditParcel): EditReply =
        editReply {
            val scripts = if (edit.scripts) FormScripts.On() else FormScripts.Off
            made(DocumentEdits.decode(edit, session.pageCount), scripts)
        }

    override fun insertPages(file: ParcelFileDescriptor?, memory: SharedMemory?, count: Int, before: Int): EditReply {
        return SourceTransfer.received(file, memory).use { editReply { session.edit(DocumentEdit.InsertPages(it, count, before)) } }
    }

    override fun addFont(id: String, file: ParcelFileDescriptor?, memory: SharedMemory?): Int =
        SourceTransfer.received(file, memory).use { call { session.addFont(id, it) } }

    override fun undo(): EditReply = stepReply { session.undo() }

    override fun redo(): EditReply = stepReply { session.redo() }

    /** Nothing to undo or redo is the session's IllegalStateException, reported as a code like other outcomes. */
    private fun stepReply(block: suspend () -> EditResult): EditReply = try {
        editReply(block)
    } catch (expected: IllegalStateException) {
        EditReply().apply { error = EngineProtocol.ERROR_NO_STEP }
    }

    override fun countMissingFields(): Int {
        var missing = 0
        val error = call { missing = session.countMissingFields() }
        return if (error == EngineProtocol.OK) missing else -error
    }

    override fun editState(): EditReply {
        val reply = EditReply()
        reply.error = call { EditReplies.encode(session.editState(), reply) }
        return reply
    }

    /**
     * The session owns [target] once the save succeeds; until then, and when it fails, it is closed here. A save the
     * session refuses (not a PDF) is reported as an internal error: this engine opens nothing else.
     */
    override fun save(target: ParcelFileDescriptor): SaveReply {
        val reply = SaveReply()
        var saved = false
        try {
            val file = FileDescriptorFile("saved", target.fileDescriptor, target)
            reply.error = call {
                annotations = null
                widgets = null
                val report = session.save(file)
                saved = true
                reply.incremental = report.incremental
                reply.settled = report.settled.map { it.value }.toIntArray()
                reply.size = report.size
            }
        } catch (expected: IllegalStateException) {
            reply.error = EngineProtocol.ERROR_INTERNAL
        } finally {
            if (!saved) target.close()
        }
        return reply
    }

    /** The caller owns the file [target] refers to, and this process its descriptor, which is closed here. */
    override fun protect(
        openPassword: String?,
        ownerPassword: String?,
        denied: IntArray,
        currentOwner: String?,
        target: ParcelFileDescriptor,
    ): Int = FileDescriptorFile("protected", target.fileDescriptor, target).use { file ->
        val protection = if (ownerPassword == null) {
            Protection.None
        } else {
            val permissions = denied.mapTo(mutableSetOf()) { DocumentPermission.entries[it] }
            Protection.Passwords(openPassword?.let(::DocumentPassword), DocumentPassword(ownerPassword), permissions)
        }
        var allowed = false
        val error = call { allowed = session.protect(protection, file, currentOwner?.let(::DocumentPassword)) }
        if (error == EngineProtocol.OK && !allowed) EngineProtocol.ERROR_OWNER_ONLY else error
    }

    override fun hasMoreThanPages(found: BooleanArray): Int = call { found[0] = session.hasMoreThanPages() }

    /** The caller owns the files, and this process their descriptors, which are closed here. */
    override fun writeForPrint(work: ParcelFileDescriptor, target: ParcelFileDescriptor, annotations: Boolean): Int =
        FileDescriptorFile("work", work.fileDescriptor, work).use { made ->
            FileDescriptorFile("print", target.fileDescriptor, target).use { file ->
                call { session.writeForPrint(made, file, annotations) }
            }
        }

    /** The caller owns the file [work] refers to; this process closes its descriptor with the compression. */
    override fun startCompressing(work: ParcelFileDescriptor): CompressionReply {
        val reply = CompressionReply()
        val file = FileDescriptorFile("work", work.fileDescriptor, work)
        reply.error = call { reply.compression = EngineCompressionBinder(session.startCompressing(file), file) }
        if (reply.compression == null) file.close()
        return reply
    }

    /** The caller owns the file [target] refers to, and this process its descriptor, which is closed here. */
    override fun extractPages(requestId: Long, pages: IntArray, target: ParcelFileDescriptor): Int =
        FileDescriptorFile("pages", target.fileDescriptor, target).use { file ->
            calls.run(requestId) { session.extractPages(pages.map(::PageIndex), file) }
        }

    /** The caller owns the file [target] refers to, and this process its descriptor, which is closed here either way. */
    override fun sign(
        page: Int,
        signature: SignatureParcel,
        picture: SharedMemory?,
        signer: IDocumentSigner,
        target: ParcelFileDescriptor,
    ): SignReply {
        val reply = SignReply()
        try {
            val file = FileDescriptorFile("signed", target.fileDescriptor, target)
            val asked = SignatureParcels.decode(PageIndex(page), signature, picture)
            reply.error = call {
                val report = session.sign(asked, RemoteSigner(signer, signature.maxBytes), file)
                reply.fieldName = report.fieldName
                reply.size = report.size
            }
        } catch (expected: SignerRefusedException) {
            reply.error = EngineProtocol.ERROR_SIGNER
        } finally {
            picture?.close()
            target.close()
        }
        return reply
    }

    override fun previewSignature(
        lines: Array<String>?,
        picture: SharedMemory?,
        width: Float,
        height: Float,
        zoom: Float,
        target: SharedMemory,
    ): Int = target.use { memory ->
        val buffer = memory.mapReadWrite()
        try {
            val look = picture.use { SignatureAppearance(it?.let(StampParcels::bytesOf), lines.orEmpty().asList()) }
            call { session.previewSignatureInto(look, width, height, zoom, buffer) }
        } finally {
            SharedMemory.unmap(buffer)
        }
    }

    override fun signatures(requestId: Long, first: Int): SignaturesReply {
        val reply = SignaturesReply()
        reply.error = calls.run(requestId) {
            if (first == 0) signatures = session.signatures()
            val all = signatures
            require(first in 0..all.size) { "Signature $first of ${all.size}" }
            val sent = fitting(all.subList(first, all.size).map(ReadSignatures::encode), ReadSignatures::bytesOf)
            reply.signatures = sent.toTypedArray()
            reply.more = first + sent.size < all.size
        }
        return reply
    }

    override fun signatureContents(index: Int, first: Int): BytesReply {
        val reply = BytesReply()
        reply.error = call {
            val contents = requireNotNull(signatures.getOrNull(index)) { "No signature $index" }.contents
            require(first in 0..contents.size) { "Byte $first of ${contents.size}" }
            reply.bytes = contents.copyOfRange(first, min(contents.size, first + ReadSignatures.PART_BYTES))
        }
        return reply
    }

    override fun digestOf(requestId: Long, firstEnd: Long, secondStart: Long, end: Long, algorithm: Int): BytesReply {
        val reply = BytesReply()
        val wanted = requireNotNull(DigestAlgorithm.entries.getOrNull(algorithm)) { "No algorithm $algorithm" }
        reply.error = calls.run(requestId) { reply.bytes = session.digestOf(SignedBytes(firstEnd, secondStart, end), wanted) }
        return reply
    }

    private fun editReply(block: suspend () -> EditResult): EditReply {
        val reply = EditReply()
        reply.error = call {
            annotations = null
            widgets = null
            EditReplies.encode(block(), reply)
        }
        return reply
    }

    /** The source closes once the session's last running call or render has finished with the document. */
    override fun close() = session.closeAndRelease(source)

    private fun call(block: suspend CoroutineScope.() -> Unit): Int = calls.run(block)

    /** A link target flattened into parcel fields: page -1 means none or external, NaN means no point. */
    private class Target(val page: Int, val x: Float, val y: Float, val uri: String?) {
        companion object {
            fun of(target: LinkTarget?): Target = when (target) {
                is LinkTarget.Page -> Target(target.page.value, target.point?.x ?: Float.NaN, target.point?.y ?: Float.NaN, null)
                is LinkTarget.External -> Target(-1, Float.NaN, Float.NaN, target.uri)
                null -> Target(-1, Float.NaN, Float.NaN, null)
            }
        }
    }

    private companion object {
        const val TAG = "PapricotEngine"

        /** What a link or an outline entry costs in a reply besides its texts: its numbers, and the sizes binder writes. */
        const val ENTRY_BYTES = 48L

        /** Binder transactions are limited to 1 MB for the whole process; links and outlines use a quarter of it. */
        const val MAX_REPLY_BYTES = 256L * 1024

        /** A char of a page's text is two bytes and its corners. */
        const val MAX_LAYOUT_CHARS = (MAX_REPLY_BYTES / (Char.SIZE_BYTES + TextLayout.FLOATS_PER_CHAR * Float.SIZE_BYTES)).toInt()

        fun textBytes(text: String?): Long = (text?.length ?: 0).toLong() * Char.SIZE_BYTES

        /** The first of [items] that fit a reply, each of [bytes]; at least one, since the engine bounds each text. */
        fun <T> fitting(items: List<T>, bytes: (T) -> Long): List<T> {
            var total = 0L
            return items.takeWhile { item -> (total == 0L || total + bytes(item) <= MAX_REPLY_BYTES).also { total += bytes(item) } }
        }

        fun parcelOf(hit: SearchHit) = SearchHitParcel().apply {
            quads = EngineProtocol.encodeQuads(hit.quads)
            excerpt = hit.excerpt.text
            start = hit.excerpt.start
            end = hit.excerpt.end
        }

        /** [items] and everything below them, each before its own. */
        fun flattened(items: List<OutlineItem>): List<OutlineEntryParcel> = buildList {
            fun add(items: List<OutlineItem>, depth: Int) {
                for (item in items) {
                    val target = Target.of(item.target)
                    this += OutlineEntryParcel().apply {
                        this.depth = depth
                        title = item.title
                        page = target.page
                        x = target.x
                        y = target.y
                        uri = target.uri
                    }
                    add(item.children, depth + 1)
                }
            }
            add(items, depth = 0)
        }

        /** What a range costs in a reply besides its prefix: three ints, and a string's length and padding. */
        const val LABEL_RANGE_BYTES = 20L

        /** A small part of binder's 1 MB; real documents need a few hundred bytes. */
        const val MAX_LABEL_BYTES = 128L * 1024

        /** 128 KB of boxes; a dense page has a few hundred blocks. */
        const val FLOATS_PER_BOX = 4
    }
}
