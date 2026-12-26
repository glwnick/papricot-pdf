// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.WritableDocumentFile

/**
 * Writes a new PDF into [target] made of pages of others, one after another (docs/adr/0067-copying-pages-between-documents.md),
 * which are read only while they are added. [finish] ends it. Used under the lock of the document being added; [stop] ends
 * it early.
 */
internal class PagesFile(private val target: WritableDocumentFile, private val stop: () -> Boolean) : AutoCloseable {
    private val sink = PdfFileSink(target)
    private val form = ForeignForm(sink, existing = null)
    private val layers = sink.values.newDictionary()
    private val catalog = sink.values.newDictionary()
    private val outline = mutableListOf<ForeignEntry>()
    private val pages = mutableListOf<Int>()

    /** The nodes of the page tree over the pages, a few pages each. */
    private val nodes = mutableListOf<Int>()

    /** Adds [chosen] of [source], in that order. */
    fun add(source: PDFDocument, chosen: List<Int>) = ForeignPages(source, sink, onlyUsed = true, stop).use { from ->
        val before = pages.size
        pages += from.copy(chosen, form) { index ->
            if ((before + index) % KIDS_OF_NODE == 0) nodes += sink.reserve()
            nodes.last()
        }
        outline += from.outline()
        from.joinLayers(layers)
        // What the document as a whole says of how its pages look and read aloud; of several, the first one's word counts.
        if (before == 0) for (key in OF_DOCUMENT) from.catalogValue(key)?.using { catalog.put(key, it) }
    }

    /** Ends the file. */
    fun finish() {
        sink.putName(catalog, "Type", "Catalog")
        sink.reference(writeTree()) { catalog.put("Pages", it) }
        if (!form.isEmpty) writeForm()
        if (layers.keyList().onEach(PDFObject::destroy).isNotEmpty()) {
            sink.reference(sink.add(layers)) { catalog.put(ForeignLayers.PROPERTIES, it) }
        }
        if (outline.isNotEmpty()) writeOutline()
        sink.finish(sink.add(catalog))
    }

    private fun writeTree(): Int {
        var level = nodes.toList()
        var kids = pages.chunked(KIDS_OF_NODE)
        var counts = kids.map { it.size }
        while (true) {
            val above = if (level.size == 1) emptyList() else List((level.size + KIDS_OF_NODE - 1) / KIDS_OF_NODE) { sink.reserve() }
            level.forEachIndexed { index, node ->
                sink.values.newDictionary().using { dictionary ->
                    sink.putName(dictionary, "Type", "Pages")
                    sink.putList(dictionary, "Kids", kids[index])
                    dictionary.put("Count", counts[index])
                    above.getOrNull(index / KIDS_OF_NODE)?.let { up -> sink.reference(up) { dictionary.put("Parent", it) } }
                    sink.write(node, dictionary)
                }
            }
            if (above.isEmpty()) return level.single()
            kids = level.chunked(KIDS_OF_NODE)
            counts = counts.chunked(KIDS_OF_NODE) { it.sum() }
            level = above
        }
    }

    private fun writeForm() = sink.values.newDictionary().using { dictionary ->
        form.join(dictionary)
        if (form.asksForDrawing) dictionary.put("NeedAppearances", true)
        sink.reference(sink.add(dictionary)) { catalog.put("AcroForm", it) }
    }

    private fun writeOutline() = sink.values.newDictionary().using { dictionary ->
        val root = sink.reserve()
        val written = OutlineWriter(sink).write(outline, root)
        sink.putName(dictionary, "Type", "Outlines")
        sink.reference(written.first) { dictionary.put("First", it) }
        sink.reference(written.last) { dictionary.put("Last", it) }
        dictionary.put("Count", written.shown)
        sink.write(root, dictionary)
        sink.reference(root) { catalog.put("Outlines", it) }
    }

    override fun close() {
        outline.forEach(ForeignEntry::close)
        catalog.destroy()
        layers.destroy()
        form.close()
        sink.close()
    }

    companion object {
        private const val KIDS_OF_NODE = 64

        /** The language, and what the colors of a printing press are to look like. */
        private val OF_DOCUMENT = listOf("Lang", "OutputIntents")

        /** Writes [pages] of [source] into [target] and checks what was written; throws if anything goes wrong, or on [stop]. */
        fun extract(source: PDFDocument, pages: List<Int>, target: WritableDocumentFile, stop: () -> Boolean) {
            PagesFile(target, stop).use { file ->
                file.add(source, pages)
                file.finish()
            }
            WrittenDocumentCheck.requirePages(target, pages.size)
        }
    }
}

/**
 * Puts the pages of the PDF [source] into the open [document] (docs/adr/0067-copying-pages-between-documents.md). Called
 * under the document lock, inside a journal operation: first [pages], for the page tree, then [finish] once they are in it.
 */
internal class PagesInsertion(private val document: PDFDocument, source: PDFDocument) : AutoCloseable {
    private val sink = DocumentSink(document)
    private val from = ForeignPages(source, sink, onlyUsed = false) { false }
    private val form = document.withForm { _, existing -> ForeignForm(sink, existing) }

    /** The copies of the pages, by object number, not yet in the page tree. */
    val pages: List<Int> by lazy(LazyThreadSafetyMode.NONE) { from.copy(List(from.pageCount) { it }, form) { null } }

    /** The object numbers of the annotations and widgets on them, page by page. */
    val annotations: List<Int> get() = from.annotations

    /** Has the document show what came with the pages, which are now those of [tree] from [first] on. */
    fun finish(tree: PageTree, first: Int) {
        document.withForm { catalog, _ ->
            if (!form.isEmpty) {
                catalog.owned("AcroForm", form::join)
                drawFields(first)
            }
            catalog.owned(ForeignLayers.PROPERTIES, from::joinLayers)
        }
        joinOutline(tree.numbers, first)
        // Last, as an insertion that fails takes back the layers it added.
        document.readLayersAgain()
    }

    /** Runs [block] with the dictionary this catalog has at [key]; a new one, if there is none, stays only if [block] adds to it. */
    private fun PDFObject.owned(key: String, block: (PDFObject) -> Unit) = get(key).using { existing ->
        if (existing.isDictionary) return@using block(existing)
        document.newDictionary().using { made ->
            block(made)
            if (made.keyList().onEach(PDFObject::destroy).isNotEmpty()) document.addOwnObject(made).using { put(key, it) }
        }
    }

    /** Draws the fields where the form they come from leaves that to the reader, as this one need not. */
    private fun drawFields(first: Int) {
        XfaForms.dropUnlessSigned(document)
        if (!form.asksForDrawing || AskedDrawings.isAsked(document)) return
        val loaded = HashMap<Int, PDFPage>()
        try {
            AskedDrawings.draw(document, (first until first + pages.size).toList()) { index ->
                loaded.getOrPut(index) { document.loadPage(index) as PDFPage }
            }
        } finally {
            loaded.values.forEach { it.destroy() }
        }
    }

    /** Puts the entries of the outline before the first at its top that leads to where the pages were put, or further. */
    private fun joinOutline(numbers: List<Int>, first: Int) {
        val entries = from.outline()
        try {
            if (entries.isEmpty()) return
            OutlineEntries(document).withRoot(create = true) { root ->
                checkNotNull(root)
                Destinations(document, numbers).use { destinations ->
                    val after = first + pages.size
                    OutlineInsertion(document).insert(root, entries, sink) { item ->
                        Destinations.goingTo(item)?.using(destinations::pageOf)?.let { it >= after } == true
                    }
                }
            }
        } finally {
            entries.forEach(ForeignEntry::close)
        }
    }

    override fun close() {
        form.close()
        from.close()
    }

    companion object {
        /**
         * Opens [file], whose [count] pages are to be inserted, for the caller to destroy. Throws [DocumentDamagedException] if
         * it is no PDF that opens without a password, or has another number of pages.
         */
        fun open(file: DocumentSource, count: Int): PDFDocument {
            val opened = refusingDamage { Document.openDocument(SourceInputStream(file), PDF_MAGIC) }
            var accepted = false
            try {
                refusingDamage {
                    check(opened is PDFDocument && !opened.needsPassword()) { "Not a PDF that opens without a password" }
                    check(opened.countPages() == count) { "The file has ${opened.countPages()} pages, not $count" }
                }
                accepted = true
                return opened as PDFDocument
            } finally {
                if (!accepted) opened.destroy()
            }
        }

        private inline fun <T> refusingDamage(read: () -> T): T = try {
            read()
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw DocumentDamagedException(null, e)
        }
    }
}

/** Has MuPDF read which layers this document has, and which are off, again: `layers.c` sees to it. */
internal fun PDFDocument.readLayersAgain() = selectLayerConfig(READ_LAYERS_AGAIN)

/** What `layers.c` takes for reading them again. */
private const val READ_LAYERS_AGAIN = -2
