// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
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
    /** Whether the form's scripts were given up already, before a save (docs/adr/0053-form-scripts.md). */
    scriptsGivenUp: Boolean = false,
    /** Whether the form was flattened already, before a save. */
    private val formFlattenedBefore: Boolean = false,
) {
    /** What each step of the journal changed: step `n` (from 1) at `n - 1`; null for a step MuPDF made itself. */
    private val steps = mutableListOf<Step?>()
    private var journaling = false

    /** Whether MuPDF takes the document for saved, though it was only written ([writing]). */
    var unsavedThoughWritten = false
    private val danglingReferences = DanglingReferences(document)
    private val pageObjects = PageObjects(document)
    private val scriptRunner = ScriptRunner(document, scriptsGivenUp)

    /** Whether the scripts of this document's form no longer run. */
    val scriptsGivenUp: Boolean get() = scriptRunner.givenUp

    /** What one step changed: areas of pages, whether the outline, and whether the form was flattened. */
    private class Step(val changes: List<PageChange>, val outline: Boolean = false, val flattensForm: Boolean = false)

    /** Makes [edit] on [page], the edit's page, loaded, as one operation; one that fails is taken back whole. */
    fun edit(page: PDFPage, edit: DocumentEdit.PageEdit): EditResult {
        val annotations = PageAnnotations(page)
        val areas = mutableListOf<Rect>()
        val changes = AnnotationChanges(document, page, annotations, Date(), areas)
        // Checked before the operation begins, so a refused edit leaves no trace in the journal.
        when (edit) {
            is DocumentEdit.AddAnnotation -> Unit
            is DocumentEdit.AddStamp -> Stamps.check(edit)
            is DocumentEdit.ChangeAnnotation -> annotations.withAnnotation(edit.id) { annotation ->
                require(AnnotationValues.kindOf(annotation) == edit.content.kind) { "An annotation's kind cannot change" }
            }
            else -> changes.check(edit)
        }
        // An eraser that reaches no ink, or a flattening of nothing a reader sees, changes nothing: no step to undo.
        if (edit is DocumentEdit.EraseInk && changes.inkTouched(edit.path, edit.radius).isEmpty()) return EditResult(emptyList(), state())
        scriptRunner.forget()
        val flattening = Flattening(document, page, annotations)
        if (edit is DocumentEdit.FlattenAnnotations && flattening.count(edit.ids) == 0) return EditResult(emptyList(), state())
        var added: AnnotationId? = null
        val step = operation(operationName(edit), edit.page) {
            added = make(edit, annotations, changes, flattening, areas)
            Step(listOf(PageChange(edit.page, areas)))
        }
        return EditResult(step.changes, state(), added)
    }

    /**
     * Makes [edit], of the whole document of [pageCount] pages, which [pageAt] loads, as one operation; one that fails is
     * taken back whole. The form's scripts run while a field is filled as [scripts] say.
     */
    fun edit(edit: DocumentEdit, scripts: FormScripts, pageCount: Int, pageAt: (Int) -> PDFPage): EditResult = when (edit) {
        is DocumentEdit.FieldEdit -> fill(edit, scripts, pageCount, pageAt)
        is DocumentEdit.PageEdit -> edit(pageAt(edit.page.value), edit)
        is DocumentEdit.AddOutlineEntries -> addToOutline(edit)
        is DocumentEdit.FlattenAllAnnotations, is DocumentEdit.FlattenForm, is DocumentEdit.ResetForm ->
            editAll(edit, scripts, pageCount, pageAt)
    }

    /**
     * Fills a form field as one operation (docs/adr/0049-forms-in-the-engine.md); a value the field has already, or one it
     * refuses, is no step. Its scripts run inside the operation, so undo takes back what they did too; if they fail, the
     * field is filled without them.
     */
    private fun fill(edit: DocumentEdit.FieldEdit, scripts: FormScripts, pageCount: Int, pageAt: (Int) -> PDFPage): EditResult {
        val filling = FormFilling(document, pageAt, pageObjects::pageOf)
        if (!filling.changes(edit)) return EditResult(emptyList(), state())
        var run: ScriptRunner.Run? = null
        val drawsAll = AskedDrawings.isAsked(document)
        val step = try {
            operationOrNothing(operationName(edit), edit.page) {
                run = scriptRunner.start(scripts, edit.widget.value)
                filling.fill(edit, run)?.let {
                    XfaForms.dropUnlessSigned(document)
                    Step(AskedDrawings.writeIfAsked(document, pageCount, pageAt, it))
                }
            }
        } catch (e: DocumentDamagedException) {
            if (scriptsGivenUp || scripts == FormScripts.Off) throw e
            scriptRunner.giveUp()
            return fill(edit, FormScripts.Off, pageCount, pageAt)
        }
        val stopped = run?.let { scriptRunner.finish(it, made = step != null) } == true
        if (drawsAll) scriptRunner.forget()
        val outcome = run?.outcome(refused = step == null, stopped) ?: ScriptOutcome(refused = step == null)
        return EditResult(step?.changes.orEmpty(), state(), scripts = outcome)
    }

    /**
     * Makes [edit], of every page with annotations or fields, as one operation. A form is reset with its scripts running as
     * [scripts] say, as they write how a value is shown; what they say is left out, and if they fail, it is reset without.
     */
    private fun editAll(edit: DocumentEdit, scripts: FormScripts, pageCount: Int, pageAt: (Int) -> PDFPage): EditResult {
        val make = try {
            DocumentWideEdits(document, pageCount, pageAt).of(edit)
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw DocumentDamagedException(null, e)
        } ?: return EditResult(emptyList(), state())
        var run: ScriptRunner.Run? = null
        scriptRunner.forget()
        val step = try {
            operation(operationName(edit), page = null) {
                if (edit is DocumentEdit.ResetForm) run = scriptRunner.start(scripts, widget = null)
                Step(run?.quietly(make) ?: make(), flattensForm = edit is DocumentEdit.FlattenForm)
            }
        } catch (e: DocumentDamagedException) {
            if (run == null) throw e
            scriptRunner.giveUp()
            return editAll(edit, FormScripts.Off, pageCount, pageAt)
        }
        val stopped = run?.let { scriptRunner.finish(it, made = true) } == true
        return EditResult(step.changes, state(), scripts = ScriptOutcome(stopped = stopped))
    }

    private fun addToOutline(edit: DocumentEdit.AddOutlineEntries): EditResult {
        val outline = OutlineEntries(document)
        val missing = outline.missing(edit)
        if (missing.isEmpty()) return EditResult(emptyList(), state())
        operation(operationName(edit), page = null) {
            outline.add(edit.heading, missing)
            Step(emptyList(), outline = true)
        }
        return EditResult(emptyList(), state(), outlineChanged = true)
    }

    /**
     * Runs [make] as one operation named [name], keeping the step it returns; a failure takes the operation back, and is
     * reported as damage to [page] (null for the document) unless it is a refusal ([IllegalArgumentException]).
     */
    private fun operation(name: String, page: PageIndex?, make: () -> Step): Step = checkNotNull(operationOrNothing(name, page, make))

    /** Runs [make] as [operation] does; one that returns null is taken back, and is no step. */
    private fun operationOrNothing(name: String, page: PageIndex?, make: () -> Step?): Step? {
        if (!journaling) {
            document.enableJournal()
            journaling = true
        }
        val before = document.undoRedoPosition()
        document.beginOperation(name)
        val step = try {
            danglingReferences.reserve()
            make().also { if (it == null) abandon() else document.endOperation() } ?: return null
        } catch (e: IllegalArgumentException) {
            abandon()
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            abandon()
            throw DocumentDamagedException(page, e)
        }
        val after = document.undoRedoPosition()
        if (after > before) {
            // MuPDF dropped the steps that could have been redone.
            while (steps.size >= after) steps.removeAt(steps.lastIndex)
            while (steps.size < after - 1) steps += null
            steps += step
        }
        return step
    }

    /** Takes back the last step; throws [IllegalStateException] if there is none. */
    fun undo(): EditResult {
        check(journaling && document.canUndo()) { "There is nothing to undo" }
        val step = steps.getOrNull(document.undoRedoPosition() - 1)
        move { document.undo() }
        return resultOf(step)
    }

    /** Makes the last step taken back again; throws [IllegalStateException] if there is none. */
    fun redo(): EditResult {
        check(journaling && document.canRedo()) { "There is nothing to redo" }
        val step = steps.getOrNull(document.undoRedoPosition())
        move { document.redo() }
        return resultOf(step)
    }

    private fun resultOf(step: Step?) = EditResult(step?.changes.orEmpty(), state(), outlineChanged = step?.outline == true)

    fun state(): EditState = EditState(
        canUndo = journaling && document.canUndo(),
        canRedo = journaling && document.canRedo(),
        hasUnsavedChanges = unsavedThoughWritten || document.hasUnsavedChanges(),
        savesInFull = !appendable || !document.canBeSavedIncrementally(),
        formFlattened = formFlattenedBefore || journaling && steps.take(document.undoRedoPosition()).any { it?.flattensForm == true },
    )

    /** Makes [edit] inside its operation, adding the areas it changes to [areas]; returns the id of an added annotation. */
    private fun make(
        edit: DocumentEdit.PageEdit,
        annotations: PageAnnotations,
        changes: AnnotationChanges,
        flattening: Flattening,
        areas: MutableList<Rect>,
    ): AnnotationId? {
        val now = Date()
        when (edit) {
            is DocumentEdit.AddAnnotation -> {
                val (id, cover) = annotations.add(document, edit.content, now)
                areas += listOfNotNull(cover)
                return id
            }
            is DocumentEdit.AddStamp -> {
                val (id, cover) = Stamps(annotations.page).add(edit, now)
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
            is DocumentEdit.FlattenAnnotations -> flattening.flatten(edit.ids, areas)
            is DocumentEdit.FieldEdit -> error("Form edits are filled by FormFilling")
        }
        return null
    }

    /** MuPDF brings the pages it has loaded up to date itself. */
    private inline fun move(step: () -> Unit) {
        scriptRunner.forget()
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
            is DocumentEdit.PageEdit -> pageOperationName(edit)
            is DocumentEdit.FlattenAllAnnotations -> "Flatten all annotations"
            is DocumentEdit.AddOutlineEntries -> "Add outline entries"
            is DocumentEdit.ResetForm -> "Reset form"
            is DocumentEdit.FlattenForm -> "Flatten form"
        }

        fun pageOperationName(edit: DocumentEdit.PageEdit): String = when (edit) {
            is DocumentEdit.AddAnnotation -> "Add ${edit.content.kind}"
            is DocumentEdit.AddStamp -> "Add stamp"
            is DocumentEdit.ChangeAnnotation -> "Change ${edit.content.kind}"
            is DocumentEdit.DeleteAnnotations -> "Delete annotations"
            is DocumentEdit.MoveAnnotations -> if (edit.placement.resizes) "Resize annotations" else "Move annotations"
            is DocumentEdit.RestyleAnnotations -> "Restyle annotations"
            is DocumentEdit.EraseInk -> "Erase ink"
            is DocumentEdit.FlattenAnnotations -> "Flatten annotations"
            is DocumentEdit.FieldEdit -> fieldOperationName(edit)
        }

        fun fieldOperationName(edit: DocumentEdit.FieldEdit): String = when (edit) {
            is DocumentEdit.FillField -> "Fill field"
            is DocumentEdit.ToggleField -> "Toggle field"
            is DocumentEdit.ChooseOptions -> "Choose options"
        }
    }
}
