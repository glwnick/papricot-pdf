// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.mupdf.AnnotationValues.kindOf
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.InkErasing
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.canMove
import eu.gn33.papricot.core.model.canResize
import eu.gn33.papricot.core.model.canRestyle
import eu.gn33.papricot.core.model.placed
import java.util.Date
import com.artifex.mupdf.fitz.Point as FitzPoint

/**
 * Moves, resizes, restyles, deletes and erases annotations already on a page (docs/adr/0044-selecting-and-erasing.md),
 * each as part of one journal operation, adding every area it changes to [areas].
 *
 * Kinds whose look MuPDF draws from their values are written again with the new values; ink keeps the outline its
 * appearance has ([InkOutlines]), moved, resized or cut as the ink is. Other kinds (stamps, attachments) keep the
 * appearance they came with, which MuPDF fits into their rectangle, so only that is moved. Called under the document
 * lock, inside an operation.
 */
internal class AnnotationChanges(
    private val document: PDFDocument,
    private val page: PDFPage,
    private val annotations: PageAnnotations,
    private val now: Date,
    private val areas: MutableList<Rect>,
) {
    private val origin = page.bounds

    /** Checks, before an operation begins, that [edit] can be made as it says. */
    fun check(edit: DocumentEdit) {
        when (edit) {
            is DocumentEdit.DeleteAnnotations -> edit.ids.forEach { annotations.withAnnotation(it) {} }
            is DocumentEdit.MoveAnnotations -> edit.ids.forEach { id ->
                annotations.withAnnotation(id) { annotation ->
                    val kind = kindOf(annotation)
                    require(kind.canMove) { "Annotations of kind $kind cannot be moved" }
                    require(!edit.placement.resizes || kind.canResize) { "Annotations of kind $kind cannot be resized" }
                }
            }
            is DocumentEdit.RestyleAnnotations -> edit.ids.forEach { id ->
                annotations.withAnnotation(id) { annotation ->
                    val kind = kindOf(annotation)
                    require(kind.canRestyle) { "Annotations of kind $kind cannot be restyled" }
                }
            }
            else -> Unit
        }
    }

    /** Deletes [ids], with their threads (docs/adr/0043-notes.md). */
    fun delete(ids: List<AnnotationId>) {
        val gone = linkedSetOf<AnnotationId>()
        for (id in ids) {
            if (gone.add(id)) gone += annotations.repliesTo(id)
        }
        for (id in gone) {
            annotations.withAnnotation(id) { annotation ->
                areas += listOfNotNull(annotations.coverOf(annotation))
                page.deleteAnnotation(annotation)
                val _ = page.update()
            }
        }
    }

    /** Moves [ids] by [placement], notes with their replies, which are drawn where their note is. */
    fun move(ids: List<AnnotationId>, placement: Placement) {
        for (id in withReplies(ids)) {
            annotations.withAnnotation(id) { annotation ->
                val content = contentWithOutline(annotation)
                // A text box keeps its look while it only moves: another app's may be styled in ways the app does not write.
                if (content.kind in KEPT_LOOK || (content.kind in TEXTS && !placement.resizes)) {
                    areas += listOfNotNull(annotations.coverOf(annotation))
                    moveInDictionary(annotation, placement)
                    areas += listOfNotNull(annotations.coverOf(annotation))
                } else {
                    // A resized text box keeps the box it is given, rather than being fitted to its text again.
                    rewrite(annotation, content.placed(placement), fitted = !placement.resizes)
                }
            }
        }
    }

    /** Gives [ids] [color] and [opacity] where given, notes with their replies, which are drawn in their note's look. */
    fun restyle(ids: List<AnnotationId>, color: Int?, opacity: Float?) {
        for (id in withReplies(ids)) {
            annotations.withAnnotation(id) { annotation ->
                val content = contentWithOutline(annotation)
                // A text box keeps its size.
                rewrite(annotation, content.copy(color = color ?: content.color, opacity = opacity ?: content.opacity), fitted = false)
            }
        }
    }

    /**
     * Erases the ink along [path] within [radius] of what it draws, half its width beyond its lines; ink left with nothing
     * is deleted.
     */
    fun erase(path: List<Point>, radius: Float) {
        val emptied = mutableListOf<AnnotationId>()
        for (id in inkTouched(path, radius)) {
            annotations.withAnnotation(id) { annotation ->
                val content = annotations.contentOf(annotation) ?: return@withAnnotation
                val reach = InkErasing.reachOf(radius, content.borderWidth)
                val pieces = InkErasing.erased(content.ink, path, reach)
                if (pieces.isEmpty()) {
                    emptied += id
                    return@withAnnotation
                }
                val outline = InkOutlines.read(page, origin, annotation)?.let { OutlineCut.cut(it, path, radius) }.orEmpty()
                rewrite(annotation, content.copy(ink = pieces, outline = outline))
            }
        }
        if (emptied.isNotEmpty()) delete(emptied)
    }

    /** The ink on the page that the eraser along [path] within [radius] of what it draws reaches. */
    fun inkTouched(path: List<Point>, radius: Float): List<AnnotationId> = annotations.read(Int.MAX_VALUE)
        .filter { it.content.kind == AnnotationKind.Ink }
        .filter { InkErasing.touches(it.content.ink, path, InkErasing.reachOf(radius, it.content.borderWidth)) }
        .map { it.id }

    /** [ids], each note followed by the replies in its thread that are not among them. */
    private fun withReplies(ids: List<AnnotationId>): List<AnnotationId> {
        val all = linkedSetOf<AnnotationId>()
        for (id in ids) {
            all += id
            val note = annotations.withAnnotation(id) { kindOf(it) == AnnotationKind.Text }
            if (note) all += annotations.repliesTo(id)
        }
        return all.toList()
    }

    /** [annotation]'s content, ink with the outline of its appearance where it has one of the app's. */
    private fun contentWithOutline(annotation: PDFAnnotation): AnnotationContent {
        val content = requireNotNull(annotations.contentOf(annotation)) { "This annotation is too large to change" }
        if (content.kind != AnnotationKind.Ink) return content
        return content.copy(outline = InkOutlines.read(page, origin, annotation).orEmpty())
    }

    private fun rewrite(annotation: PDFAnnotation, content: AnnotationContent, fitted: Boolean = true) {
        areas += listOfNotNull(annotations.coverOf(annotation))
        annotations.write(document, annotation, content, now, fitted)
        areas += listOfNotNull(annotations.coverOf(annotation))
    }

    /**
     * Moves [annotation] by [placement] straight in its dictionary, its rectangle and its callout line, keeping its
     * appearance, which MuPDF fits into the rectangle: drawing it again would lose how its app drew it.
     */
    private fun moveInDictionary(annotation: PDFAnnotation, placement: Placement) {
        val toPage = page.transform
        val toPdf = toPage.invert()
        val move = { point: FitzPoint -> placement.map(point.transform(toPage).toModel(origin)).toFitz(origin).transform(toPdf) }
        annotation.getObject().using { dictionary ->
            val corners = dictionary.get(RECT).using { it.numbers(RECT_NUMBERS) }?.let(::pointsOf)?.map(move)
            if (corners != null) dictionary.put(RECT, boundsOf(corners))
            val line = dictionary.get(CALLOUT).using { it.numbers() }?.takeIf { it.size % 2 == 0 }?.let(::pointsOf)?.map(move)
            if (line != null) {
                document.newArray().using { array ->
                    for (point in line) {
                        array.push(point.x)
                        array.push(point.y)
                    }
                    dictionary.put(CALLOUT, array)
                }
            }
        }
        annotation.modificationDate = now
        val _ = page.update()
    }

    private companion object {
        /** Kinds whose appearance comes from their app, not from their values. */
        val KEPT_LOOK = setOf(AnnotationKind.Stamp, AnnotationKind.Caret, AnnotationKind.FileAttachment, AnnotationKind.Other)

        /** Kinds that keep their look while they only move. */
        val TEXTS = setOf(AnnotationKind.FreeText, AnnotationKind.PageText)
        const val RECT = "Rect"
        const val CALLOUT = "CL"
    }
}
