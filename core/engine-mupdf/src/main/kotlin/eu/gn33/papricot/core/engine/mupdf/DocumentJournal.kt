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
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PagesPlan
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.engine.mupdf.JournalSteps.Removal
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.Rect
import java.util.Date

/**
 * The edits of one PDF document through MuPDF's journal (ADR 0035): one named operation per edit, switched on by the
 * first edit. [JournalSteps] keeps what each changed.
 * Used under the document lock only.
 */
internal class DocumentJournal(
    private val document: PDFDocument,
    appendable: Boolean,
    /** Whether the form's scripts were given up already, before a save (docs/adr/0053-form-scripts.md). */
    scriptsGivenUp: Boolean = false,
    /** Whether the form was flattened already, before a save. */
    private val formFlattenedBefore: Boolean = false,
    /** Whether the document has signatures, which only a save that appends keeps whole. */
    private val isSigned: Boolean = false,
    private val fonts: PageFonts = PageFonts(),
) {
    /**
     * Whether a save may append to the file the document is read from (ADR 0036): not once the document was written in full,
     * as MuPDF then no longer knows what changed since it was opened ([writtenInFull]).
     */
    var appendable = appendable
        private set

    fun writtenInFull() {
        appendable = false
    }

    /** Whether MuPDF takes the document for saved, though it was only written ([writing]). */
    var unsavedThoughWritten = false
    val steps = JournalSteps(document)
    private val pageObjects = PageObjects(document)
    private val scriptRunner = ScriptRunner(document, scriptsGivenUp)

    /** Whether the scripts of this document's form no longer run. */
    val scriptsGivenUp: Boolean get() = scriptRunner.givenUp

    /** Whether hidden data was taken out, which the file has until a save writes it anew. */
    private val removesHiddenData: Boolean get() = steps.inEffect.any { it.removes == Removal.HiddenData }

    /**
     * Whether the document has edits that took something out for good, so a save must write it anew without what that held:
     * hidden data, or pages. For pages alone, a signed document is only ever appended to: its earlier version is what was signed.
     */
    val savesWithoutRemains: Boolean get() = removesHiddenData || !isSigned && steps.inEffect.any { it.removes == Removal.Pages }

    /**
     * How many earlier versions of the document its file will have once it is saved: those it has now, and the one before edits not
     * saved yet; none if the save writes it without remains.
     */
    val earlierVersions: Int
        get() = if (savesWithoutRemains) 0 else document.countVersions() - 1 + if (steps.canUndo) 1 else 0

    /** Whether the next undo, or redo, changes the pages themselves or what they list, which must not be loaded then. */
    fun nextChangesPages(redo: Boolean): Boolean = steps.next(redo)?.run { pages != null || removes != null } == true

    /** Makes [edit] on [page], the edit's page, loaded, as one operation; one that fails is taken back whole. */
    fun edit(page: PDFPage, edit: DocumentEdit.PageEdit): EditResult {
        val annotations = PageAnnotations(page, fonts = fonts)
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
        val step = steps.make(operationName(edit), edit.page) {
            added = make(edit, annotations, changes, flattening, areas)
            JournalSteps.Step(listOf(PageChange(edit.page, areas)))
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
        is DocumentEdit.AddOutlineEntries -> editBesidesPages(edit, document.addingToOutline(edit))
        is DocumentEdit.SetDetails -> editBesidesPages(edit, document.settingDetails(edit))
        is DocumentEdit.RemoveHiddenData -> editBesidesPages(edit, document.removing(edit, pageCount, { earlierVersions }, pageAt))
        is DocumentEdit.MarkForRedaction -> editBesidesPages(edit, document.marking(edit, pageCount, pageAt))
        is DocumentEdit.ApplyRedactions -> editBesidesPages(edit, document.redacting(edit, pageCount, { earlierVersions }, pageAt))
        is DocumentEdit.PagesEdit -> editPages(edit, pageCount)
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
            steps.makeOrNothing(operationName(edit), edit.page) {
                run = scriptRunner.start(scripts, edit.widget.value)
                filling.fill(edit, run)?.let {
                    XfaForms.dropUnlessSigned(document)
                    JournalSteps.Step(AskedDrawings.writeIfAsked(document, pageCount, pageAt, it))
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
            steps.make(operationName(edit), page = null) {
                if (edit is DocumentEdit.ResetForm) run = scriptRunner.start(scripts, widget = null)
                JournalSteps.Step(run?.quietly(make) ?: make(), flattensForm = edit is DocumentEdit.FlattenForm)
            }
        } catch (e: DocumentDamagedException) {
            if (run == null) throw e
            scriptRunner.giveUp()
            return editAll(edit, FormScripts.Off, pageCount, pageAt)
        }
        val stopped = run?.let { scriptRunner.finish(it, made = true) } == true
        return EditResult(step.changes, state(), scripts = ScriptOutcome(stopped = stopped))
    }

    /** Makes [edit] of the pages themselves as one operation; no page may be loaded. One that leaves all as they are is no step. */
    private fun editPages(edit: DocumentEdit.PagesEdit, pageCount: Int): EditResult {
        val plan = PagesPlan.of(edit, pageCount)
        if (plan == null && edit !is DocumentEdit.RotatePages) return EditResult(emptyList(), state())
        forgetForm()
        val inserted = if (edit is DocumentEdit.InsertPages) PagesInsertion.open(edit.file, edit.count) else null
        try {
            val step = steps.make(operationName(edit), page = null) {
                val pages = PageEdits(document, pageCount, inserted).make(edit, plan)
                JournalSteps.Step(
                    emptyList(),
                    outline = plan != null,
                    pages = pages,
                    removes = Removal.Pages.takeIf { edit is DocumentEdit.DeletePages },
                )
            }
            return resultOf(step)
        } finally {
            inserted?.destroy()
        }
    }

    /** Lets go of what was read of the form and the pages, which changed. */
    private fun forgetForm() {
        scriptRunner.forget()
        pageObjects.forget()
    }

    /** Makes [edit], of what the document holds besides its pages, as [step] does; no step if that is null. */
    private fun editBesidesPages(edit: DocumentEdit, step: (() -> JournalSteps.Step)?): EditResult {
        if (step == null) return EditResult(emptyList(), state())
        forgetForm()
        return resultOf(steps.make(operationName(edit), page = null, step).readingLayersOf(document))
    }

    /** Takes back the last step; throws [IllegalStateException] if there is none. */
    fun undo(): EditResult {
        check(steps.canUndo) { "There is nothing to undo" }
        forgetForm()
        return resultOf(steps.undo().readingLayersOf(document)).run { copy(pages = pages?.let { it.copy(order = it.order.inverse()) }) }
    }

    /** Makes the last step taken back again; throws [IllegalStateException] if there is none. */
    fun redo(): EditResult {
        check(steps.canRedo) { "There is nothing to redo" }
        forgetForm()
        return resultOf(steps.redo().readingLayersOf(document))
    }

    private fun resultOf(step: JournalSteps.Step?) = EditResult(
        step?.changes.orEmpty(),
        state(),
        outlineChanged = step?.outline == true,
        pages = step?.pages,
        detailsChanged = step?.details == true,
        hiddenDataRemoved = step?.removes == Removal.HiddenData,
    )

    fun state(): EditState = EditState(
        canUndo = steps.canUndo,
        canRedo = steps.canRedo,
        hasUnsavedChanges = unsavedThoughWritten || document.hasUnsavedChanges(),
        savesInFull = !appendable || savesWithoutRemains || !document.canBeSavedIncrementally(),
        formFlattened = formFlattenedBefore || steps.inEffect.any { it.flattensForm },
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

    private companion object {
        /** The name of [edit]'s step in the journal, which a saved journal keeps. */
        fun operationName(edit: DocumentEdit): String = when (edit) {
            is DocumentEdit.PageEdit -> pageOperationName(edit)
            is DocumentEdit.FlattenAllAnnotations -> "Flatten all annotations"
            is DocumentEdit.AddOutlineEntries -> "Add outline entries"
            is DocumentEdit.ResetForm -> "Reset form"
            is DocumentEdit.FlattenForm -> "Flatten form"
            is DocumentEdit.SetDetails -> "Set details"
            is DocumentEdit.RemoveHiddenData -> "Remove hidden data"
            is DocumentEdit.MarkForRedaction -> "Mark for redaction"
            is DocumentEdit.ApplyRedactions -> "Apply redactions"
            is DocumentEdit.PagesEdit -> pagesOperationName(edit)
        }

        fun pagesOperationName(edit: DocumentEdit.PagesEdit): String = when (edit) {
            is DocumentEdit.MovePages -> "Move pages"
            is DocumentEdit.RotatePages -> "Rotate pages"
            is DocumentEdit.DeletePages -> "Delete pages"
            is DocumentEdit.DuplicatePages -> "Duplicate pages"
            is DocumentEdit.InsertBlankPage -> "Insert page"
            is DocumentEdit.InsertPages -> "Insert pages"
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

/** Pages inserted may bring layers along, which come and go with them, and hidden ones may be taken out. */
private fun JournalSteps.Step?.readingLayersOf(document: PDFDocument) =
    also { if (it != null && (it.pages != null || it.removes != null)) document.readLayersAgain() }

/** What takes the hidden data of [edit] out of this document, as [HiddenDataRemoval] finds it; null if it has none of it. */
private fun PDFDocument.removing(
    edit: DocumentEdit.RemoveHiddenData,
    pageCount: Int,
    earlierVersions: () -> Int,
    pageAt: (Int) -> PDFPage,
): (() -> JournalSteps.Step)? = readingAll { HiddenDataRemoval(this, pageCount, earlierVersions(), pageAt).removing(edit.kinds) }

/** What marks the areas of [edit]; a page the document does not have throws [IllegalArgumentException]. */
private fun PDFDocument.marking(edit: DocumentEdit.MarkForRedaction, pageCount: Int, pageAt: (Int) -> PDFPage): () -> JournalSteps.Step {
    require(edit.areas.all { it.page.value < pageCount }) { "An area on a page that is not there" }
    return { JournalSteps.Step(RedactionMark.mark(this, edit.areas, pageAt)) }
}

/** What takes out what lies under the marks of this document, as [Redactions] does; null if it has none. */
private fun PDFDocument.redacting(
    edit: DocumentEdit.ApplyRedactions,
    pageCount: Int,
    earlierVersions: () -> Int,
    pageAt: (Int) -> PDFPage,
): (() -> JournalSteps.Step)? = readingAll {
    Redactions(this, pageCount, pageAt).applying(edit) { kinds ->
        HiddenDataRemoval(this, pageCount, earlierVersions(), pageAt).removing(kinds)
    }
}

/** What adds the entries of [edit] the outline does not have yet; null if it has them all. */
private fun PDFDocument.addingToOutline(edit: DocumentEdit.AddOutlineEntries): (() -> JournalSteps.Step)? {
    val outline = OutlineEntries(this)
    val missing = outline.missing(edit).ifEmpty { return null }
    return {
        outline.add(edit.heading, missing)
        JournalSteps.Step(emptyList(), outline = true)
    }
}

/** What gives the document the details of [edit] it does not have yet; null if it has them all. */
private fun PDFDocument.settingDetails(edit: DocumentEdit.SetDetails): (() -> JournalSteps.Step)? {
    val changes = DocumentDetails.changes(this, edit).ifEmpty { return null }
    return {
        DocumentDetails.write(this, changes)
        JournalSteps.Step(emptyList(), details = true)
    }
}
