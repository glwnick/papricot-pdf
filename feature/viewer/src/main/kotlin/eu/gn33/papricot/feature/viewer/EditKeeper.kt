// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.storage.EditStep
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.KeptEdits
import eu.gn33.papricot.core.storage.UnsavedEdits

/** Why edits kept from last time were not restored (docs/adr/0037-unsaved-edits.md). */
enum class NotRestoredReason {
    /** Another app changed the file since, so the edits would not land where they were made. */
    FileChanged,

    /** They were made before the app was installed again or updated. */
    OtherVersion,

    /** The engine refused one of them while they were made again; those before it are restored. */
    Incomplete,
}

/**
 * Keeps the unsaved edits of the shown document in [edits] (docs/adr/0037-unsaved-edits.md), and offers the edits kept
 * from last time through [prompts]. Steps wait in memory until the edits kept for the document are known ([offer]),
 * and while they are restored, so a log is never started over one the reader may still want; a document that [keeps]
 * nothing (it has no URI to open it by again) has none to wait for.
 *
 * Only used on the main thread.
 */
internal class EditKeeper(private val edits: UnsavedEdits, private val prompts: ChangesPrompts, keeps: Boolean = true) {
    private var uri: String? = null

    /** What the file held when it was opened or last saved; without it, edits cannot be kept. */
    private var fingerprint: FileFingerprint? = null

    /** Steps not written yet; null once they are written as they come. */
    private var waiting: MutableList<EditStep>? = if (keeps) ArrayList() else null

    /** Whether the log of [uri] was started, so steps are added to it. */
    private var started = false

    /** The edits kept from last time, while the reader is asked whether to restore them. */
    private var offered: KeptEdits? = null

    /** The document's file is [uri] (null for a document without one), which held what [fingerprint] says. */
    fun file(uri: String?, fingerprint: FileFingerprint?) {
        this.uri = uri
        this.fingerprint = fingerprint
    }

    /**
     * Offers the edits kept for the document, once the history knows it, unless the reader [edited] it meanwhile: those
     * edits are kept instead. From then on, steps are written as they come.
     */
    suspend fun offer(edited: Boolean) {
        val found = uri?.let { edits.kept(it) }
        val reason = when {
            found == null || edited -> null
            !found.sameVersion -> NotRestoredReason.OtherVersion
            found.fingerprint != fingerprint -> NotRestoredReason.FileChanged
            else -> {
                offered = found
                prompts.show(ChangesPrompt.Restore)
                return
            }
        }
        found?.close()
        if (reason != null) {
            forget()
            prompts.show(ChangesPrompt.NotRestored(reason))
        }
        write()
    }

    /**
     * Whether a password was typed into the document since it was last saved or its changes discarded: then its edits are
     * not kept, as a password is never kept outside the document (docs/adr/0049-forms-in-the-engine.md).
     */
    private var holdsPassword = false

    /** Notes [step], which the engine made. */
    fun record(step: EditStep) {
        val document = uri
        val base = fingerprint
        if (!holdsPassword && step is EditStep.Edit && (step.edit as? DocumentEdit.FillField)?.isPassword == true) {
            holdsPassword = true
            waiting?.clear()
            forget()
        }
        when {
            holdsPassword -> Unit
            waiting != null -> waiting?.add(step)
            document == null || base == null -> Unit
            started -> edits.add(document, step)
            else -> {
                edits.start(document, base, listOf(step))
                started = true
            }
        }
    }

    /**
     * Makes the edits offered again through [edit], and saves into private storage with [saveAside] where they were,
     * then keeps them as made now. Throws as [edit] does if the engine stopped, which leaves the kept edits as they were.
     */
    suspend fun restore(edit: suspend (EditStep.Edit) -> EditResult, saveAside: suspend () -> Boolean) {
        val found = offered ?: return
        offered = null
        prompts.dismiss()
        val complete = found.use { replay(it.inEffect(), edit, saveAside) }
        if (waiting.isNullOrEmpty()) forget()
        write()
        if (!complete) prompts.show(ChangesPrompt.NotRestored(NotRestoredReason.Incomplete))
    }

    /** The reader does not want the edits offered: they go. */
    fun discardOffered() {
        letGo()
        prompts.dismiss()
        forget()
        write()
    }

    /** The reader put the question off: the edits offered stay until the next open, or until the next edit replaces them. */
    fun keepOffered() {
        letGo()
        prompts.dismiss()
        write()
    }

    /** The document closes, perhaps while the reader is still asked. */
    fun close() = letGo()

    private fun letGo() {
        offered?.close()
        offered = null
    }

    /** Every change reached the file at [uri], which holds what [fingerprint] says now; the next edit starts a new log. */
    fun saved(uri: String, fingerprint: FileFingerprint) {
        cleared()
        file(uri, fingerprint)
    }

    /** The reader discarded the changes. */
    fun discarded() = cleared()

    /** Writes the steps that waited, and the next ones as they come. */
    private fun write() {
        val steps = waiting ?: return
        waiting = null
        steps.forEach(::record)
    }

    private fun forget() {
        uri?.let(edits::forget)
        started = false
    }

    /** The document holds no edits of its own any more: the next ones are kept again. */
    private fun cleared() {
        forget()
        holdsPassword = false
    }
}

/**
 * Makes [steps], as [KeptEdits.inEffect] gives them, again: each edit through [edit], with the ids of annotations that
 * earlier edits added as the engine gives them now, and each save into private storage through [saveAside]. Returns
 * whether every step was made; it stops at the first that is not. Throws as [edit] does if the engine stopped.
 */
internal suspend fun replay(
    steps: List<EditStep>,
    edit: suspend (EditStep.Edit) -> EditResult,
    saveAside: suspend () -> Boolean,
): Boolean {
    val ids = HashMap<Int, Int>()
    return try {
        for (step in steps) makeAgain(step, ids, edit, saveAside)
        true
    } catch (expected: IllegalArgumentException) {
        false
    } catch (expected: IllegalStateException) {
        false
    } catch (expected: DocumentDamagedException) {
        false
    }
}

/** Makes [step] again, noting in [ids] the ids the annotations and widgets it adds have now; throws if it cannot. */
private suspend fun makeAgain(
    step: EditStep,
    ids: MutableMap<Int, Int>,
    edit: suspend (EditStep.Edit) -> EditResult,
    saveAside: suspend () -> Boolean,
) {
    when (step) {
        is EditStep.Edit -> {
            val now = edit(step.copy(edit = step.edit.withIds(ids)))
            step.added?.let { before -> now.added?.let { ids[before.value] = it.value } }
            val copied = now.pages?.copiedIds.orEmpty()
            check(copied.size == step.copied.size) { "The copied pages hold ${copied.size} annotations, not ${step.copied.size}" }
            for ((before, id) in step.copied.zip(copied)) ids[before] = id
        }
        EditStep.SavedAside -> check(saveAside()) { "The document could not be saved into private storage" }
        EditStep.Undo, EditStep.Redo -> Unit
    }
}

/** This edit with the ids of annotations and widgets in [ids] replaced by what they map to. */
private fun DocumentEdit.withIds(ids: Map<Int, Int>): DocumentEdit {
    fun AnnotationId.now() = ids[value]?.let(::AnnotationId) ?: this
    fun AnnotationContent.now() = copy(inReplyTo = inReplyTo?.now())
    return when (this) {
        is DocumentEdit.AddAnnotation -> copy(content = content.now())
        is DocumentEdit.ChangeAnnotation -> copy(id = id.now(), content = content.now())
        is DocumentEdit.DeleteAnnotations -> copy(ids = this.ids.map { it.now() })
        is DocumentEdit.MoveAnnotations -> copy(ids = this.ids.map { it.now() })
        is DocumentEdit.RestyleAnnotations -> copy(ids = this.ids.map { it.now() })
        is DocumentEdit.FlattenAnnotations -> copy(ids = this.ids.map { it.now() })
        is DocumentEdit.FieldEdit -> on(ids[widget.value]?.let(::WidgetId) ?: widget)
        is DocumentEdit.EraseInk, is DocumentEdit.AddStamp, is DocumentEdit.AddOutlineEntries, is DocumentEdit.FlattenAllAnnotations,
        is DocumentEdit.FlattenForm, is DocumentEdit.ResetForm, is DocumentEdit.SetDetails, is DocumentEdit.RemoveHiddenData,
        is DocumentEdit.MarkForRedaction, is DocumentEdit.ApplyRedactions, is DocumentEdit.PagesEdit,
        -> this
    }
}

private fun DocumentEdit.FieldEdit.on(widget: WidgetId): DocumentEdit = when (this) {
    is DocumentEdit.FillField -> copy(widget = widget)
    is DocumentEdit.ToggleField -> copy(widget = widget)
    is DocumentEdit.ChooseOptions -> copy(widget = widget)
}
