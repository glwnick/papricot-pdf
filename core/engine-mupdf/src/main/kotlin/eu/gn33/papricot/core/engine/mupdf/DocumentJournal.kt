// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.Rect
import java.util.Date

/**
 * The edits of one PDF document through MuPDF's journal (ADR 0035): one named operation per edit, switched on by the
 * first edit. The journal does not say what an operation changed on screen, so [steps] keeps that alongside it.
 * Used under the document lock only.
 */
internal class DocumentJournal(
    private val document: PDFDocument,
    /** Whether a save may append to the file the document is read from (ADR 0036). */
    val appendable: Boolean,
) {
    /** What each step of the journal changed on screen: step `n` (from 1) at `n - 1`; null for a step MuPDF made itself. */
    private val steps = mutableListOf<PageChange?>()
    private var journaling = false

    /** Makes [edit] on [page], the edit's page, loaded, as one operation; one that fails is taken back whole. */
    fun edit(page: PDFPage, edit: DocumentEdit): EditResult {
        val annotations = PageAnnotations(page)
        val areas = mutableListOf<Rect>()
        val changes = AnnotationChanges(document, page, annotations, Date(), areas)
        // Checked before the operation begins, so a refused edit leaves no trace in the journal.
        when (edit) {
            is DocumentEdit.AddAnnotation -> Unit
            is DocumentEdit.ChangeAnnotation -> annotations.withAnnotation(edit.id) { annotation ->
                require(AnnotationValues.kindOf(annotation) == edit.content.kind) { "An annotation's kind cannot change" }
            }
            else -> changes.check(edit)
        }
        // An eraser that reaches no ink changes nothing, and leaves no step to undo.
        if (edit is DocumentEdit.EraseInk && changes.inkTouched(edit.path, edit.radius).isEmpty()) return EditResult(emptyList(), state())
        if (!journaling) {
            document.enableJournal()
            journaling = true
        }
        val before = document.undoRedoPosition()
        document.beginOperation(operationName(edit))
        val added = try {
            make(edit, annotations, changes, areas).also { document.endOperation() }
        } catch (e: IllegalArgumentException) {
            abandon()
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            abandon()
            throw DocumentDamagedException(edit.page, e)
        }
        val change = PageChange(edit.page, areas)
        val after = document.undoRedoPosition()
        if (after > before) {
            // MuPDF dropped the steps that could have been redone.
            while (steps.size >= after) steps.removeAt(steps.lastIndex)
            while (steps.size < after - 1) steps += null
            steps += change
        }
        return EditResult(listOf(change), state(), added)
    }

    /** Takes back the last step; throws [IllegalStateException] if there is none. */
    fun undo(): EditResult {
        check(journaling && document.canUndo()) { "There is nothing to undo" }
        val step = steps.getOrNull(document.undoRedoPosition() - 1)
        move { document.undo() }
        return EditResult(listOfNotNull(step), state())
    }

    /** Makes the last step taken back again; throws [IllegalStateException] if there is none. */
    fun redo(): EditResult {
        check(journaling && document.canRedo()) { "There is nothing to redo" }
        val step = steps.getOrNull(document.undoRedoPosition())
        move { document.redo() }
        return EditResult(listOfNotNull(step), state())
    }

    fun state(): EditState = EditState(
        canUndo = journaling && document.canUndo(),
        canRedo = journaling && document.canRedo(),
        hasUnsavedChanges = document.hasUnsavedChanges(),
        savesInFull = !appendable || !document.canBeSavedIncrementally(),
    )

    /** Makes [edit] inside its operation, adding the areas it changes to [areas]; returns the id of an added annotation. */
    private fun make(
        edit: DocumentEdit,
        annotations: PageAnnotations,
        changes: AnnotationChanges,
        areas: MutableList<Rect>,
    ): AnnotationId? {
        val now = Date()
        when (edit) {
            is DocumentEdit.AddAnnotation -> {
                val (id, cover) = annotations.add(document, edit.content, now)
                areas += listOfNotNull(cover)
                return id
            }
            is DocumentEdit.ChangeAnnotation -> annotations.withAnnotation(edit.id) { annotation ->
                areas += listOfNotNull(annotations.coverOf(annotation))
                annotations.write(document, annotation, edit.content, now)
                areas += listOfNotNull(annotations.coverOf(annotation))
            }
            is DocumentEdit.DeleteAnnotations -> changes.delete(edit.ids)
            is DocumentEdit.MoveAnnotations -> changes.move(edit.ids, edit.placement)
            is DocumentEdit.RestyleAnnotations -> changes.restyle(edit.ids, edit.color, edit.opacity)
            is DocumentEdit.EraseInk -> changes.erase(edit.path, edit.radius)
        }
        return null
    }

    /** MuPDF brings the pages it has loaded up to date itself. */
    private inline fun move(step: () -> Unit) {
        try {
            step()
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw DocumentDamagedException(null, e)
        }
    }

    /** Takes back a failed operation; if even that fails, the journal is in no state to say more. */
    private fun abandon() {
        try {
            document.abandonOperation()
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            // The edit's own failure is what the caller hears about.
        }
    }

    private companion object {
        /** The name of [edit]'s step in the journal, which a saved journal keeps. */
        fun operationName(edit: DocumentEdit): String = when (edit) {
            is DocumentEdit.AddAnnotation -> "Add ${edit.content.kind}"
            is DocumentEdit.ChangeAnnotation -> "Change ${edit.content.kind}"
            is DocumentEdit.DeleteAnnotations -> "Delete annotations"
            is DocumentEdit.MoveAnnotations -> if (edit.placement.resizes) "Resize annotations" else "Move annotations"
            is DocumentEdit.RestyleAnnotations -> "Restyle annotations"
            is DocumentEdit.EraseInk -> "Erase ink"
        }
    }
}
