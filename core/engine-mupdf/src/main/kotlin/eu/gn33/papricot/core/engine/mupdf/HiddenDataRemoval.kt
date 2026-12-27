// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect

/**
 * Finds what [document] holds besides what its [pageCount] pages show, and takes it out
 * (docs/adr/0075-removing-hidden-data.md). What is taken out leaves the file only once a save writes it in full, without
 * the objects nothing refers to; [earlierVersions] says how many versions the next save leaves behind. [pageAt] loads a page.
 * Called under the document lock.
 */
internal class HiddenDataRemoval(
    private val document: PDFDocument,
    private val pageCount: Int,
    private val earlierVersions: Int,
    private val pageAt: (Int) -> PDFPage,
) {
    /** How much there is of each kind there is any of. */
    fun find(): Map<HiddenData, Int> {
        val sweep = HiddenDataSweep(document).also { it.run() }
        val annotations = HiddenAnnotations(document, pageCount).count()
        return HiddenData.entries.associateWith { kind ->
            when (kind) {
                HiddenData.Layers -> HiddenLayers(document, pageCount, pageAt).count(sweep.hasLayerRules)
                HiddenData.EarlierVersions -> earlierVersions
                // A pin shows a file that is counted already, unless the file is missing.
                HiddenData.Attachments -> sweep.count(kind).takeIf { it > 0 } ?: (annotations[kind] ?: 0)
                else -> sweep.count(kind) + (annotations[kind] ?: 0)
            }
        }.filterValues { it > 0 }
    }

    /** What takes [kinds] out inside a journal operation; null if the document has nothing of them. */
    fun removing(kinds: Set<HiddenData>): (() -> JournalSteps.Step)? {
        val found = find().keys.intersect(kinds).ifEmpty { return null }
        return {
            HiddenDataSweep(document, found).run()
            val pages = HiddenAnnotations(document, pageCount).remove(found).toMutableSet()
            if (HiddenData.Layers in found) pages += HiddenLayers(document, pageCount, pageAt).remove()
            touch()
            JournalSteps.Step(
                pages.sorted().map { document.wholePage(it, pageAt) },
                details = HiddenData.Details in found,
                removes = JournalSteps.Removal.HiddenData,
            )
        }
    }

    /** Changes the document though nothing in it does, as when only its earlier versions go: there is something to save, and to undo. */
    private fun touch() = document.trailer.using { trailer ->
        trailer.get("Root").using { catalog -> document.newName("Catalog").using { catalog.put("Type", it) } }
    }
}

/** All of page [index], which [pageAt] loads, as changed. */
internal fun PDFDocument.wholePage(index: Int, pageAt: (Int) -> PDFPage): PageChange {
    val bounds = pageAt(index).bounds
    return PageChange(PageIndex(index), listOf(Rect(0f, 0f, bounds.x1 - bounds.x0, bounds.y1 - bounds.y0)))
}

/** What [read] finds in the whole document; anything MuPDF fails at on the way is damage. */
internal inline fun <T> readingAll(read: () -> T): T = try {
    read()
} catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
    throw DocumentDamagedException(null, e)
}
