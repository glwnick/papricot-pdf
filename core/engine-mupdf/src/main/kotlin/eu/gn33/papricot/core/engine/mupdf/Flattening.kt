// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.idOf
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.Rect

/**
 * Flattens annotations of one page into its content (docs/adr/0046-outline-stamps-flattening.md): each is drawn where
 * and as MuPDF draws it ([FlattenedContent]), and is then deleted, with its pop-up window.
 *
 * MuPDF's own flattening (`pdf_bake_document`) draws every annotation anew first, which loses how its app drew it (the
 * app's ink is drawn through its outline), and stretches a note's icon over its whole rectangle; so it is not used.
 *
 * Only what a reader sees is flattened: what is hidden, seen only when printing, or in optional content stays an
 * annotation, and so does a mark for redaction. A flattened note takes its thread with it, replies drawn as they are,
 * statuses deleted. Called under the document lock; [flatten] inside a journal operation.
 */
internal class Flattening(
    document: PDFDocument,
    private val page: PDFPage,
    private val annotations: PageAnnotations,
) {
    private val content = FlattenedContent(document, page)

    /** How many annotations [flatten] would draw or delete, for [ids] or, if null, for every annotation. */
    fun count(ids: List<AnnotationId>?): Int = withChosen(ids) { it.size }

    /**
     * Flattens [ids] with their threads or, if null, every annotation, adding the areas that change to [areas]; an id
     * not on the page throws [IllegalArgumentException].
     */
    fun flatten(ids: List<AnnotationId>?, areas: MutableList<Rect>) {
        val _ = page.update()
        withChosen(ids) { chosen ->
            if (chosen.isEmpty()) return@withChosen
            content.writeAppearances(chosen)
            content.draw(chosen)
            // Read once the document changed: MuPDF then gives a note the rectangle it is reported with, not its smaller icon's.
            chosen.forEach { areas += listOfNotNull(annotations.coverOf(it)) }
            for (annotation in chosen) page.deleteAnnotation(annotation)
        }
        val _ = page.update()
    }

    /**
     * Runs [block] with the annotations to flatten, in the file's order (later ones are drawn on top); every annotation
     * object is let go afterwards.
     */
    private fun <T> withChosen(ids: List<AnnotationId>?, block: (List<PDFAnnotation>) -> T): T {
        ids?.forEach { id -> annotations.withAnnotation(id) {} }
        val listed = page.annotations.orEmpty().toList()
        try {
            // A mark that became part of the page would be seen, but would never be applied to what is under it.
            val reported = listed.filter { it.type !in AnnotationValues.UNREPORTED && it.type != PDFAnnotation.TYPE_REDACT }
            val named = ids?.toSet()
            val direct = reported.filter { annotation ->
                content.isShown(annotation) && (named == null || idOf(annotation)?.let { it in named } == true)
            }
            val threads = direct.mapNotNull(::idOf).flatMap(annotations::repliesTo).toSet()
            val chosen = reported.filter { it in direct || idOf(it)?.let { id -> id in threads } == true }
            return block(chosen)
        } finally {
            listed.forEach { it.destroy() }
        }
    }
}
