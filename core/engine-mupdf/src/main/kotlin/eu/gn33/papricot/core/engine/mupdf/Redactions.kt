// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.RedactedWords
import eu.gn33.papricot.core.engine.mupdf.JournalSteps.Removal
import eu.gn33.papricot.core.engine.mupdf.JournalSteps.Step
import eu.gn33.papricot.core.model.Point

/**
 * Takes out of [document], of [pageCount] pages that [pageAt] loads, what lies under its marks for redaction
 * (docs/adr/0080-redaction.md): what the page draws there, the annotations and form fields there with all they say, and, if
 * asked, what repeats a marked text in the titles of the outline and of the document. The file loses it once a save writes it in
 * full. Called under the document lock.
 */
internal class Redactions(private val document: PDFDocument, private val pageCount: Int, private val pageAt: (Int) -> PDFPage) {
    private val listing = (0 until pageCount).filter(document::listsAnnotations)

    /** The marks, by the place of their page. */
    private val marks: Map<Int, List<RedactionMark>> =
        listing.associateWith { RedactionMark.on(document, it) }.filterValues { it.isNotEmpty() }

    fun pending(withTitles: Boolean): PendingRedactions =
        PendingRedactions(marks.values.sumOf { it.size }, marks.size, if (marks.isEmpty() || !withTitles) 0 else titles().count())

    /**
     * What makes [edit] inside a journal operation; null if there are no marks. What else of the document's hidden data goes,
     * [removing] takes out as part of the same step.
     */
    fun applying(edit: DocumentEdit.ApplyRedactions, removing: (Set<HiddenData>) -> (() -> Step)?): (() -> Step)? {
        if (marks.isEmpty()) return null
        // The words are read now, as they are gone from the pages once these are redacted.
        val titles = if (edit.titles) titles().takeIf { it.count() > 0 } else null
        val removal = if (edit.hidden.isEmpty()) null else removing(edit.hidden)
        return {
            val changes = redact()
            val outline = titles?.leaveOutOfOutline() == true
            val details = titles?.leaveOutOfDetails() == true
            val removed = removal?.invoke()
            Step(
                (changes + removed?.changes.orEmpty()).groupBy { it.page }.map { (page, of) -> PageChange(page, of.flatMap { it.areas }) },
                outline = outline,
                details = details || removed?.details == true,
                removes = Removal.HiddenData,
            )
        }
    }

    private fun titles() = RedactedTitles(document) {
        RedactedWords(marks.flatMap { (index, marks) -> MarkedText.under(marks, pageAt(index)) })
    }

    private fun redact(): List<PageChange> {
        val work = NativeRedaction.newRedaction(document)
        try {
            for (index in marks.keys) settleTexts(index)
            val marks = marks.mapValues { (index, marks) -> pageAt(index).let { page -> marks.map { it.reachingOver(page) } } }
            val touched = marks.mapValues { (index, marks) -> touched(work, index, cornersOf(marks)) }
            val fields = RedactedFields(document, pageCount, pageAt, touched.values.flatMapTo(HashSet()) { it.widgets }).empty()
            val contents = marks.keys.flatMapTo(HashSet(), document::contentsOf)
            for ((index, marks) in marks) {
                NativeRedaction.redactPage(work, pageAt(index), cornersOf(marks), colorsOf(marks))
            }
            val _ = HiddenAnnotations(document, pageCount).remove { page, place, _ -> touched[page]?.places?.contains(place) == true }
            XfaForms.dropUnlessNeeded(document)
            RedactionRemains(document, pageCount).clear(work, contents)
            return marks.keys.map { document.wholePage(it, pageAt) } + fields
        } finally {
            NativeRedaction.dropRedaction(work)
        }
    }

    /** Text added to the page becomes part of it now, not with the next save, so that a mark reaches it. */
    private fun settleTexts(index: Int) {
        val page = pageAt(index)
        val annotations = PageAnnotations(page)
        val texts = annotations.pageTexts()
        if (texts.isNotEmpty()) Flattening(document, page, annotations).flatten(texts, mutableListOf())
    }

    /** What goes of a page's annotations: their [places] in its list, and the [widgets] among them, by number. */
    private class Touched(val places: Set<Int>, val widgets: Set<Int>)

    /** What lies under the marks at [corners] on page [index], with the marks themselves, pop-up windows and answers. */
    private fun touched(work: Long, index: Int, corners: FloatArray): Touched {
        val page = pageAt(index)
        val places = HashSet<Int>()
        val numbers = HashSet<Int>()
        val widgets = HashSet<Int>()
        fun take(place: Int, annotation: PDFObject) {
            places += place
            if (!annotation.isIndirect) return
            numbers += annotation.asIndirect()
            if (annotation.get("Subtype").using { it.isNamed("Widget") }) widgets += annotation.asIndirect()
        }
        document.forEachAnnotation(index) { place, annotation ->
            val isTouched = !isPopup(annotation) && NativeRedaction.isMarked(work, page, annotation, corners)
            if (isTouched || RedactionMark.isMark(annotation)) take(place, annotation)
        }
        // An answer may have answers, listed before or after it.
        do {
            val before = places.size
            document.forEachAnnotation(index) { place, annotation ->
                val belongs = BELONGS_TO.any { key -> annotation.get(key).using { it.isIndirect && it.asIndirect() in numbers } }
                if (belongs && place !in places) take(place, annotation)
            }
        } while (places.size > before)
        return Touched(places, widgets)
    }

    private fun isPopup(annotation: PDFObject) = annotation.get("Subtype").using { it.isNamed("Popup") }

    private fun cornersOf(marks: List<RedactionMark>): FloatArray =
        marks.flatMap { it.corners }.flatMap { point: Point -> listOf(point.x, point.y) }.toFloatArray()

    /** The color of each part of [marks], one after the other. */
    private fun colorsOf(marks: List<RedactionMark>): IntArray = marks.flatMap { mark -> List(mark.parts) { mark.color } }.toIntArray()

    private companion object {
        /** Where an annotation says which other one it is the window of, or answers. */
        val BELONGS_TO = listOf("Parent", "IRT")
    }
}

/** What the titles in [document]'s outline and its details repeat of the redacted words, which [read] finds if there are any titles. */
internal class RedactedTitles(private val document: PDFDocument, read: () -> RedactedWords) {
    private val words by lazy(LazyThreadSafetyMode.NONE, read)

    /** How many titles, and details, repeat any. */
    fun count(): Int {
        var count = details().size
        forEachTitle { _, _ -> count++ }
        return count
    }

    /** Leaves it out of the outline, inside a journal operation; returns whether anything was. */
    fun leaveOutOfOutline(): Boolean {
        var isChanged = false
        forEachTitle { entry, left ->
            document.newString(left).using { entry.put(TITLE, it) }
            isChanged = true
        }
        return isChanged
    }

    /** Leaves it out of the details, inside a journal operation; returns whether anything was. */
    fun leaveOutOfDetails(): Boolean {
        val changes = details()
        if (changes.isNotEmpty()) DocumentDetails.write(document, changes)
        return changes.isNotEmpty()
    }

    private fun details(): Map<Detail, String> {
        val now = DocumentDetails.of(document)
        val texts = mapOf(
            Detail.Title to now.title,
            Detail.Author to now.author,
            Detail.Subject to now.subject,
            Detail.Keywords to now.keywords,
        )
        return buildMap { for ((detail, text) in texts) text?.let { words.leftOutOf(it) }?.let { put(detail, it) } }
    }

    /** Runs [block] with every entry of the outline that repeats any, and what is left of its title. */
    private fun forEachTitle(block: (PDFObject, String) -> Unit) = document.withForm { catalog, _ ->
        catalog.get("Outlines").using { root ->
            if (!root.isDictionary) return@using
            // By number, as an outline may go round in circles; an entry has to be an object of its own.
            val seen = HashSet<Int>()
            val waiting = ArrayDeque<Int>()
            fun note(parent: PDFObject) =
                OutlineItems.forEachChild(parent) { if (it.isIndirect && seen.add(it.asIndirect())) waiting += it.asIndirect() }
            note(root)
            while (waiting.isNotEmpty()) {
                document.newIndirect(waiting.removeFirst(), 0).using { entry ->
                    note(entry)
                    val title = entry.get(TITLE).using { if (it.isString) it.asString() else null }
                    title?.let { words.leftOutOf(it) }?.let { block(entry, it) }
                }
            }
        }
    }

    private companion object {
        const val TITLE = "Title"
    }
}
