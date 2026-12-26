// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.engine.api.PagesPlan
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize

/**
 * Changes the pages of [document], which has [pageCount] (docs/adr/0064-page-changes.md): the page tree itself
 * ([PageTree]), and then what refers to pages. Called under the document lock, inside a journal operation, with no page
 * loaded.
 */
internal class PageEdits(private val document: PDFDocument, private val pageCount: Int) {
    /** Makes [edit], as [plan] says for one that does not only turn pages. */
    fun make(edit: DocumentEdit.PagesEdit, plan: PagesPlan?): PagesChange = PageTree(document).use { tree ->
        check(tree.numbers.size == pageCount) { "The page tree has ${tree.numbers.size} pages, not $pageCount" }
        tree.giveOwnObjects()
        when {
            edit is DocumentEdit.RotatePages -> rotate(tree, edit)
            else -> change(tree, edit, checkNotNull(plan) { "No plan for $edit" })
        }
    }

    private fun rotate(tree: PageTree, edit: DocumentEdit.RotatePages): PagesChange {
        val turned = edit.pages.map { it.value }.toHashSet()
        val others = tree.numbers.filterIndexedTo(HashSet()) { index, _ -> index !in turned }
        val done = HashSet<Int>()
        for (index in turned.sorted()) {
            // A page the document shows in two places is one object; only the one here turns.
            val number = tree.numbers[index]
            if (number in others || !done.add(number)) tree.replace(index, PageCopies(document).plainCopyOf(tree.page(index)))
            val page = tree.page(index)
            val now = page.getInheritable(ROTATE).using { if (it.isNumber) it.asInteger() else 0 }
            page.put(ROTATE, (quartersOf(now) + edit.quarterTurns) % QUARTERS * RIGHT_ANGLE)
        }
        return PagesChange(PageOrder.unchanged(pageCount), turned.sorted().map(::PageIndex))
    }

    private fun change(tree: PageTree, edit: DocumentEdit.PagesEdit, plan: PagesPlan): PagesChange {
        val before = tree.numbers
        val labels = labelsAfter(plan)
        val copies = PageCopies(document)
        if (edit is DocumentEdit.DeletePages || edit is DocumentEdit.DuplicatePages) {
            FieldParents(document).complete(edit.pages.map { tree.page(it.value) })
        }
        tree.make(plan) { inserted ->
            when (inserted) {
                is PagesPlan.Inserted.Copy -> copies.copyOf(tree.page(inserted.index))
                PagesPlan.Inserted.Blank -> blank((edit as DocumentEdit.InsertBlankPage).size)
                is PagesPlan.Inserted.Moved -> error("A page moved is not made")
            }
        }
        val after = tree.numbers.toHashSet()
        val gone = before.filterTo(HashSet()) { it !in after }
        PageReferences(document, before, plan.order, gone).update(tree)
        if (gone.isNotEmpty()) RemovedPages(document, gone, left = after).clear()
        labels?.let(::writeLabels)
        if (edit is DocumentEdit.DeletePages || edit is DocumentEdit.DuplicatePages) XfaForms.dropUnlessSigned(document)
        return PagesChange(plan.order, copiedIds = copies.ids.takeIf { it.size <= PagesChange.MAX_COPIED_IDS }.orEmpty())
    }

    private fun blank(size: PageSize): PDFObject = document.newDictionary().using { page ->
        document.newName("Page").using { page.put("Type", it) }
        document.newArray().using { box ->
            for (value in listOf(0f, 0f, size.width, size.height)) box.push(value)
            page.put("MediaBox", box)
            box.withCopy(document) { page.put("CropBox", it) }
        }
        page.put(ROTATE, 0)
        document.newDictionary().using { page.put("Resources", it) }
        document.addOwnObject(page)
    }

    /** The ranges of page labels once [plan] is made; null for a document that has none. */
    private fun labelsAfter(plan: PagesPlan): List<PageLabelRange>? {
        val ranges = PageLabelTree.read(document) { false }.ifEmpty { return null }
        val now = PageLabels.of(ranges, pageCount).ranges
        return plan.shifted(now.map { it.first.value }).zip(now) { first, range -> first?.let { range.copy(first = PageIndex(it)) } }
            .filterNotNull()
    }

    private fun writeLabels(ranges: List<PageLabelRange>) = document.withForm { catalog, _ ->
        document.newDictionary().using { labels ->
            document.newArray().using { numbers ->
                for (range in ranges) {
                    numbers.push(range.first.value)
                    labelOf(range).using(numbers::append)
                }
                labels.put("Nums", numbers)
            }
            catalog.put("PageLabels", labels)
        }
    }

    private fun labelOf(range: PageLabelRange): PDFObject = document.newDictionary().also { label ->
        STYLES[range.style]?.let { style -> document.newName(style).using { label.put("S", it) } }
        if (range.prefix.isNotEmpty()) document.newString(range.prefix).using { label.put("P", it) }
        if (range.start != 1) label.put("St", range.start)
    }

    private companion object {
        const val ROTATE = "Rotate"
        const val RIGHT_ANGLE = 90
        const val QUARTERS = 4

        val STYLES = mapOf(
            PageLabelStyle.Decimal to "D",
            PageLabelStyle.UpperRoman to "R",
            PageLabelStyle.LowerRoman to "r",
            PageLabelStyle.UpperLetters to "A",
            PageLabelStyle.LowerLetters to "a",
        )

        /** The quarter turns [degrees] stand for, rounded as MuPDF does for angles there are not. */
        fun quartersOf(degrees: Int): Int = Math.floorMod(
            Math.floorDiv(Math.floorMod(degrees, QUARTERS * RIGHT_ANGLE) + RIGHT_ANGLE / 2, RIGHT_ANGLE),
            QUARTERS
        )
    }
}
