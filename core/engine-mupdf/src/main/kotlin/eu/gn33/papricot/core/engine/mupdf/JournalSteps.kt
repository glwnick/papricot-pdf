// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.model.PageIndex

/**
 * The steps in MuPDF's journal of [document], switched on by the first, with what each changed on screen, which the journal
 * does not say (ADR 0035). Used under the document lock only.
 */
internal class JournalSteps(private val document: PDFDocument) {
    /**
     * What one step changed: areas of pages, whether the outline, whether the form was flattened, and the pages themselves,
     * and what it took out for good ([removes]), and whether the document's [details].
     */
    class Step(
        val changes: List<PageChange>,
        val outline: Boolean = false,
        val flattensForm: Boolean = false,
        val pages: PagesChange? = null,
        val removes: Removal? = null,
        val details: Boolean = false,
    )

    /** What a step takes out so that nothing of it may be left in the file ([DocumentJournal.savesWithoutRemains]). */
    enum class Removal { Pages, HiddenData }

    /**
     * A [step] of the journal, null for one MuPDF made itself, with what all steps up to it did together: looking through them
     * all after each edit would make every edit slower than the one before.
     */
    private class Made(val step: Step?, before: Made?) {
        val flattensForm: Boolean = before?.flattensForm == true || step?.flattensForm == true
        val removes: Set<Removal> = before?.removes.orEmpty().let { if (step?.removes == null) it else it + step.removes }
    }

    /** Step `n` of the journal (from 1) at `n - 1`. */
    private val steps = mutableListOf<Made>()
    private var journaling = false
    private val danglingReferences = DanglingReferences(document)
    private val information = InformationReference(document)

    /** The last step made and not taken back. */
    private val last: Made? get() = if (journaling) steps.getOrNull(document.undoRedoPosition() - 1) else null

    /** Whether a step made and not taken back flattened the form. */
    val formFlattened: Boolean get() = last?.flattensForm == true

    /** What the steps made and not taken back took out for good. */
    val removals: Set<Removal> get() = last?.removes.orEmpty()

    val canUndo: Boolean get() = journaling && document.canUndo()

    val canRedo: Boolean get() = journaling && document.canRedo()

    /** The step an undo, or [redo], goes over next; null if there is none. */
    fun next(redo: Boolean): Step? = if (journaling) steps.getOrNull(document.undoRedoPosition() - if (redo) 0 else 1)?.step else null

    fun undo(): Step? = next(redo = false).also { move(document::undo) }

    fun redo(): Step? = next(redo = true).also { move(document::redo) }

    /**
     * Runs [make] as one operation named [name], keeping the step it returns; a failure takes the operation back, and is
     * reported as damage to [page] (null for the document) unless it is a refusal ([IllegalArgumentException]).
     */
    fun make(name: String, page: PageIndex?, make: () -> Step): Step = checkNotNull(makeOrNothing(name, page, make))

    /** Runs [make] as the other [make] does; one that returns null is taken back, and is no step. */
    fun makeOrNothing(name: String, page: PageIndex?, make: () -> Step?): Step? {
        if (!journaling) {
            document.enableJournal()
            journaling = true
        }
        val before = document.undoRedoPosition()
        information.read()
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
            while (steps.size < after - 1) steps += Made(null, steps.lastOrNull())
            steps += Made(step, steps.lastOrNull())
        }
        information.stepped(after)
        return step
    }

    /** Runs [work] and takes back whatever it changed, which is no step. What can be undone and redone stays. */
    fun temporarily(work: () -> Unit) {
        // MuPDF drops the steps that could be redone at the first change, also one that is taken back.
        val own = NativeJournal.setAside(document)
        try {
            document.beginOperation("Write")
            try {
                danglingReferences.reserve()
                work()
            } finally {
                abandonOperation()
            }
        } finally {
            NativeJournal.putBack(document, own)
            information.moved(document.undoRedoPosition())
        }
    }

    /** MuPDF brings the pages it has loaded up to date itself. */
    private inline fun move(step: () -> Unit) {
        try {
            step()
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw DocumentDamagedException(null, e)
        }
        information.moved(document.undoRedoPosition())
    }

    /** Takes back a failed operation; if even that fails, the journal is in no state to say more. */
    private fun abandon() {
        abandonOperation()
        information.moved(document.undoRedoPosition())
    }

    private fun abandonOperation() = try {
        document.abandonOperation()
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        // The edit's own failure is what the caller hears about.
    }
}
