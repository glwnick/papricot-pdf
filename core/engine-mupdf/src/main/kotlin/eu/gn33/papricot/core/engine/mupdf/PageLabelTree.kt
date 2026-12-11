// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle

/**
 * Reads the page label ranges of a PDF from its `/PageLabels` number tree (ISO 32000-2, section 12.4.2), in the
 * order the file lists them, without loading any page.
 *
 * MuPDF's bindings only label loaded pages, one at a time, which would load every page of a long document; this reads
 * the same tree MuPDF reads (`pdf_lookup_page_label`) and leaves the formatting to `PageLabels`, which formats as MuPDF
 * does. The tree comes from the file, so it is read defensively: entries that are not what the specification says are
 * skipped, a node reached twice is read once, and depth and size are bounded, so a hostile tree can neither loop nor
 * take long.
 */
internal class PageLabelTree private constructor(private val aborted: () -> Boolean) {
    private val ranges = mutableListOf<PageLabelRange>()
    private val seen = HashSet<Int>()
    private val objects = mutableListOf<PDFObject>()
    private var entries = 0

    private fun walk(node: PDFObject, depth: Int) {
        if (depth > MAX_DEPTH || aborted()) return
        val kids = node.child("Kids")
        if (kids.isArray) {
            for (index in 0 until kids.size()) {
                val kid = kids.child(index)
                // A tree that refers back to one of its own nodes would otherwise be read forever.
                val unseen = !kid.isIndirect || seen.add(kid.asIndirect())
                if (unseen && kid.isDictionary) walk(kid, depth + 1)
            }
        }
        val nums = node.child("Nums")
        if (nums.isArray) readEntries(nums)
    }

    /** Reads the pairs of page index and label dictionary in [nums]. */
    private fun readEntries(nums: PDFObject) {
        var index = 0
        while (index + 1 < nums.size() && entries < MAX_ENTRIES && !aborted()) {
            val key = nums.child(index)
            val value = nums.child(index + 1)
            entries++
            val first = if (key.isNumber && value.isDictionary) key.asInteger() else -1
            if (first >= 0) ranges += rangeOf(PageIndex(first), value)
            index += 2
        }
    }

    private fun rangeOf(first: PageIndex, label: PDFObject): PageLabelRange {
        val style = label.child("S")
        val prefix = label.child("P")
        val start = label.child("St")
        return PageLabelRange(
            first = first,
            style = if (style.isName) STYLES[style.asName()] ?: PageLabelStyle.None else PageLabelStyle.None,
            prefix = if (prefix.isString) prefix.asString().orEmpty() else "",
            start = if (start.isNumber) start.asInteger() else 1,
        )
    }

    /** Objects are freed explicitly, under the document lock, rather than by finalizers on another thread. */
    private fun PDFObject.child(name: String): PDFObject = get(name).also(objects::add)

    private fun PDFObject.child(index: Int): PDFObject = get(index).also(objects::add)

    companion object {
        /** Deeper than any real number tree; MuPDF's own writer keeps them flat. */
        private const val MAX_DEPTH = 32

        /** Far more entries than any document has pages to label. */
        private const val MAX_ENTRIES = 100_000

        private val STYLES = mapOf(
            "D" to PageLabelStyle.Decimal,
            "R" to PageLabelStyle.UpperRoman,
            "r" to PageLabelStyle.LowerRoman,
            "A" to PageLabelStyle.UpperLetters,
            "a" to PageLabelStyle.LowerLetters,
        )

        /**
         * The label ranges of [document] as its file lists them; empty if it has none or is not a PDF. Stops early,
         * with what it has read, once [aborted] returns true, or where an object of the tree cannot be read: labels
         * are a convenience, and pages without one are labeled with their numbers. Must be called with exclusive use
         * of [document].
         */
        fun read(document: Document, aborted: () -> Boolean): List<PageLabelRange> {
            val pdf = document.asPDF() ?: return emptyList()
            val tree = PageLabelTree(aborted)
            try {
                val trailer = pdf.trailer.also(tree.objects::add)
                val labels = with(tree) { trailer.child("Root").child("PageLabels") }
                if (labels.isIndirect) tree.seen.add(labels.asIndirect())
                if (labels.isDictionary) tree.walk(labels, depth = 0)
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
                // MuPDF reports a broken object as a RuntimeException; the ranges before it still count.
            } finally {
                tree.objects.forEach { it.destroy() }
                pdf.destroy()
            }
            return tree.ranges.toList()
        }
    }
}
