// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Copies pages of [source] into [sink], with their annotations, form fields and layers, and the links between them
 * (docs/adr/0067-copying-pages-between-documents.md). [source] stays as it is. Used under the lock of both documents;
 * [stop] ends it early.
 */
internal class ForeignPages(
    private val source: PDFDocument,
    private val sink: ObjectSink,
    onlyUsed: Boolean,
    private val stop: () -> Boolean,
) : AutoCloseable {
    private val tree = PagesToRead(source)
    private val objects = ForeignObjects(source, sink, onlyUsed, stop)
    private val drawings = ForeignDrawings(sink, objects)
    private val destinations = Destinations(source, tree.numbers)

    /** Where the pages copied are, by their place in [source]. */
    private val places = LinkedHashMap<Int, Int>()

    /** The object numbers of the annotations copied, page by page. */
    val annotations: List<Int> field = mutableListOf()

    val pageCount: Int get() = tree.numbers.size

    /**
     * Copies [pages], each under the node [parentOf] gives for its place among them, if any, and their fields into [form];
     * returns the numbers of the copies.
     */
    fun copy(pages: List<Int>, form: ForeignForm, parentOf: (Int) -> Int?): List<Int> {
        for (page in pages) {
            val place = sink.reserve()
            places[page] = place
            tree.numbers[page].takeIf { it != 0 }?.let { objects.place(it, place) }
        }
        val fields = ForeignFields(source, sink, objects, form)
        fields.use {
            pages.forEachIndexed { index, page ->
                check(!stop()) { "Stopped" }
                copyPage(tree.page(page), places.getValue(page), parentOf(index), fields)
                objects.finish()
            }
            fields.finish()
        }
        objects.finish()
        return pages.map(places::getValue)
    }

    /** The outline of [source] as far as it leads to the pages copied, for the caller to close. */
    fun outline(): List<ForeignEntry> = ForeignOutline(source, sink, ::destinationOf).read()

    /** Adds the layers of what was copied to [properties], a document's, as they are in [source]. */
    fun joinLayers(properties: PDFObject) = ForeignLayers(source, sink).join(objects.layers, properties)

    /** A copy of the value [key] of the catalog, and of what it refers to, for the caller to let go; null if there is none. */
    fun catalogValue(key: String): PDFObject? = source.withForm { catalog, _ ->
        catalog.get(key).using { if (it.isNull) null else objects.copyOf(it) ?: it.resolve() }
    }.also { objects.finish() }

    private fun copyPage(page: PDFObject, place: Int, parent: Int?, fields: ForeignFields) {
        objects.dictionaryOf(page, without = LEFT_OUT).using { copy ->
            sink.putName(copy, "Type", "Page")
            if (parent != null) sink.reference(parent) { copy.put("Parent", it) }
            for (key in PageInheritance.KEYS) {
                if (key == RESOURCES || page.get(key).using { !it.isNull }) continue
                page.getInheritable(key).using { found -> if (!found.isNull) objects.withCopyOf(found) { copy.put(key, it) } }
            }
            // As MuPDF takes a page that does not say.
            if (page.getInheritable("MediaBox").using { it.isNull }) copy.put("MediaBox", LETTER)
            val shown = annotationsOf(page)
            try {
                putResources(page, shown, copy)
                if (shown.isNotEmpty()) sink.putList(copy, ANNOTATIONS, copyAnnotations(shown, place, fields))
            } finally {
                shown.forEach { it.destroy() }
            }
            sink.write(place, copy)
        }
    }

    private fun putResources(page: PDFObject, shown: List<PDFObject>, copy: PDFObject) = page.getInheritable(RESOURCES).using { found ->
        if (found.isNull) return@using sink.values.newDictionary().using { copy.put(RESOURCES, it) }
        val streams = mutableListOf<PDFObject>()
        try {
            val contents = page.get("Contents").also(streams::add)
            for (index in 0 until if (contents.isArray) contents.size() else 0) streams.add(contents.get(index))
            shown.flatMapTo(streams, drawings::usingPageResources)
            objects.putResources(copy, found, streams)
        } finally {
            streams.forEach { it.destroy() }
        }
    }

    /** What [page] shows but links that lead to a page that stays behind, or nowhere; the caller lets them go. */
    private fun annotationsOf(page: PDFObject): List<PDFObject> = page.get(ANNOTATIONS).using { list ->
        (0 until if (list.isArray) list.size() else 0).mapNotNull { index ->
            val annotation = list.get(index)
            if (annotation.isDictionary && !isDeadLink(annotation)) annotation else annotation.destroy().let { null }
        }
    }

    private fun isDeadLink(annotation: PDFObject): Boolean {
        if (!annotation.get("Subtype").using { it.isNamed("Link") }) return false
        return Destinations.goingTo(annotation)?.using { !leadsToCopy(it) } == true
    }

    private fun leadsToCopy(destination: PDFObject): Boolean = destinations.pageOf(destination) in places

    /** [destination] on the copy of its page, for the caller to let go; null if that page stays behind. */
    private fun destinationOf(destination: PDFObject): PDFObject? {
        val place = places[destinations.pageOf(destination)] ?: return null
        return destinations.listOf(destination)?.using { original ->
            sink.values.newArray().also { copy ->
                sink.reference(place, copy::append)
                for (index in 1 until original.size()) original.get(index).using { item -> objects.withCopyOf(item, copy::append) }
            }
        }
    }

    private fun copyAnnotations(shown: List<PDFObject>, page: Int, fields: ForeignFields): List<Int> {
        val copies = shown.map { original ->
            sink.reserve().also { if (original.isIndirect) objects.place(original.asIndirect(), it) }
        }
        for ((original, place) in shown.zip(copies)) {
            val isPopup = original.get("Subtype").using { it.isNamed("Popup") }
            objects.dictionaryOf(original, without = if (isPopup) ANNOTATION_LEFT_OUT - "Parent" else ANNOTATION_LEFT_OUT).using { copy ->
                sink.reference(page) { copy.put("P", it) }
                putAction(original, copy)
                drawings.put(original, copy)
                fields.add(original, copy, place)
                sink.write(place, copy)
            }
        }
        annotations += copies
        return copies
    }

    /** What a tap on [original] does, if a page alone can do it: scripts, and what acts on the whole form, stay behind. */
    private fun putAction(original: PDFObject, copy: PDFObject) {
        val destination = Destinations.goingTo(original)
        if (destination != null) {
            destination.using { found -> destinationOf(found)?.using { putDestination(it, copy) } }
        } else {
            original.get(ACTION).using { action ->
                if (action.isDictionary && action.get("S").using { FormValues.nameOf(it) } in ACTIONS) {
                    objects.dictionaryOf(action, without = setOf("Next")).using { copy.put(ACTION, it) }
                }
            }
        }
    }

    /** Only a link has a destination of its own; others go there by an action. */
    private fun putDestination(destination: PDFObject, copy: PDFObject) {
        if (copy.get("Subtype").using { it.isNamed("Link") }) {
            copy.put("Dest", destination)
        } else {
            sink.values.newDictionary().using { action ->
                sink.putName(action, "S", "GoTo")
                action.put("D", destination)
                copy.put(ACTION, action)
            }
        }
    }

    override fun close() {
        destinations.close()
        tree.close()
    }

    private companion object {
        const val RESOURCES = "Resources"
        const val ANNOTATIONS = "Annots"
        const val ACTION = "A"

        /** What a page has for its own document: its place in it, article threads, scripts, printing plates, and other apps' data. */
        val LEFT_OUT = setOf(RESOURCES, ANNOTATIONS, "Parent", "B", "AA", "PieceInfo", "SeparationInfo", "Type")
        val ANNOTATION_LEFT_OUT = setOf("P", "Parent", "Kids", "Dest", ACTION, "PA", "AP")

        val ACTIONS = setOf("URI", "GoToR", "Launch", "Named", "SetOCGState")

        val LETTER = com.artifex.mupdf.fitz.Rect(0f, 0f, 612f, 792f)
    }
}
