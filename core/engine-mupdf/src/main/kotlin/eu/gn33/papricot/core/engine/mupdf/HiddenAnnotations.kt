// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.HiddenData

/**
 * The annotations of the pages of [document], of which it has [pageCount], that are data a reader may not want to pass on:
 * links, comments and pinned files. Called under the document lock.
 */
internal class HiddenAnnotations(private val document: PDFDocument, private val pageCount: Int) {
    /** How many there are of each kind; notes' statuses and pop-up windows, which are part of a comment, are not counted. */
    fun count(): Map<HiddenData, Int> {
        val counts = HashMap<HiddenData, Int>()
        for (page in 0 until pageCount) {
            forEachOf(page) { _, annotation ->
                val kind = kindOf(annotation)
                if (kind != null && annotation.get("StateModel").using { it.isNull }) counts[kind] = (counts[kind] ?: 0) + 1
            }
        }
        return counts
    }

    /** Takes those of [kinds] off their pages, inside a journal operation; returns the pages, by their place, that had any. */
    fun remove(kinds: Set<HiddenData>): List<Int> = if (kinds.none { it in KINDS }) {
        emptyList()
    } else {
        remove { _, _, annotation ->
            val kind = kindOf(annotation)
            kind != null && kind in kinds || isPopupOf(annotation, kinds)
        }
    }

    /** Takes those off their pages that [goes] says, by the place of the page and theirs on it, as [remove] of kinds does. */
    fun remove(goes: (page: Int, place: Int, annotation: PDFObject) -> Boolean): List<Int> {
        val gone = HashSet<Int>()
        val pages = (0 until pageCount).filter { page ->
            val going = HashSet<Int>()
            forEachOf(page) { place, annotation ->
                if (!goes(page, place, annotation)) return@forEachOf
                going += place
                if (annotation.isIndirect) gone += annotation.asIndirect()
            }
            if (going.isNotEmpty()) takeOff(page, going)
            going.isNotEmpty()
        }
        if (gone.isNotEmpty()) RemovedPages(document, gone = emptySet(), left = emptySet()).clearAnnotations(gone)
        return pages
    }

    private fun takeOff(page: Int, places: Set<Int>) = document.findPage(page).using { holder ->
        holder.get(ANNOTATIONS).using { list ->
            document.newArray().using { left ->
                for (place in 0 until list.size()) if (place !in places) list.get(place).using(left::append)
                if (left.size() > 0) holder.put(ANNOTATIONS, left) else holder.delete(ANNOTATIONS)
            }
        }
    }

    private inline fun forEachOf(page: Int, block: (place: Int, annotation: PDFObject) -> Unit) {
        if (!document.listsAnnotations(page)) return
        document.findPage(page).using { holder ->
            holder.get(ANNOTATIONS).using { list ->
                for (place in 0 until list.size()) list.get(place).using { if (it.isDictionary) block(place, it) }
            }
        }
    }

    private fun kindOf(annotation: PDFObject): HiddenData? =
        when (annotation.get("Subtype").using { if (it.isName) FormValues.nameOf(it) else null }) {
            null, "Widget", "Popup", "PrinterMark", "TrapNet", "Watermark", "Screen", "Movie", "3D", "RichMedia" -> null
            "Link" -> HiddenData.Links
            "FileAttachment" -> HiddenData.Attachments
            // Text added to the page is no comment, though a stamp until it is saved.
            else -> HiddenData.Comments.takeUnless { PageTexts.isPageText(annotation) }
        }

    /** Whether [annotation] is the window of one of [kinds], or of none, which nobody can open. */
    private fun isPopupOf(annotation: PDFObject, kinds: Set<HiddenData>): Boolean {
        if (!annotation.get("Subtype").using { it.isNamed("Popup") }) return false
        return annotation.get("Parent").using { parent -> !parent.isDictionary || kindOf(parent) in kinds }
    }

    private companion object {
        const val ANNOTATIONS = "Annots"
        val KINDS = setOf(HiddenData.Links, HiddenData.Attachments, HiddenData.Comments)
    }
}
