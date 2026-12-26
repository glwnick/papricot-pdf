// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.model.AnnotationId

/** One step of the edits made to a document since it was opened or saved (docs/adr/0037-unsaved-edits.md). */
sealed interface EditStep {
    /**
     * The engine made [edit]; [added] is the id it gave an annotation the edit added, [answers] what the reader answered the
     * form's scripts (docs/adr/0053-form-scripts.md), [copied] the ids it gave the annotations and widgets of copied pages.
     */
    data class Edit(
        val edit: DocumentEdit,
        val added: AnnotationId? = null,
        val answers: List<ScriptButton> = emptyList(),
        val copied: List<Int> = emptyList(),
    ) : EditStep

    /** The engine took back the last edit in effect. */
    data object Undo : EditStep

    /** The engine made again the last edit taken back. */
    data object Redo : EditStep

    /**
     * The document was saved into private storage, not into the reader's file, and is read from there since; undo
     * starts again from it.
     */
    data object SavedAside : EditStep
}

/**
 * The unsaved edits kept for a document: made to the file whose content had [fingerprint], by this version of the app
 * or not ([sameVersion]), as [steps] in the order they were made. Holds the files the steps put in open until [close]d.
 */
class KeptEdits(val fingerprint: FileFingerprint, val sameVersion: Boolean, val steps: List<EditStep>) :
    AutoCloseable {
    override fun close() {
        for (step in steps) ((step as? EditStep.Edit)?.edit as? DocumentEdit.InsertPages)?.file?.close()
    }

    /**
     * What restoring makes again: every [EditStep.Edit] and [EditStep.SavedAside] in effect, in order, with undo and
     * redo worked out. An undo never takes back a save, as the engine's never does.
     */
    fun inEffect(): List<EditStep> {
        val done = ArrayList<EditStep>()
        val undone = ArrayList<EditStep.Edit>()
        var saved = 0
        for (step in steps) {
            when (step) {
                is EditStep.Edit -> {
                    done += step
                    undone.clear()
                }
                EditStep.Undo -> if (done.size > saved) undone += done.removeAt(done.lastIndex) as EditStep.Edit
                EditStep.Redo -> if (undone.isNotEmpty()) done += undone.removeAt(undone.lastIndex)
                EditStep.SavedAside -> {
                    done += step
                    saved = done.size
                    undone.clear()
                }
            }
        }
        return done
    }
}

/**
 * Where the viewer keeps the unsaved edits of documents, so that a crash or a stopped process loses none
 * (docs/adr/0037-unsaved-edits.md). Only documents the history keeps have them: with history off or incognito,
 * nothing is written. Steps are written in the order they are given, after the calls return.
 */
interface UnsavedEdits {
    /** The edits kept for [uri], for the caller to close, or null if there are none, or none that can be read. */
    suspend fun kept(uri: String): KeptEdits?

    /**
     * Starts keeping the edits of [uri], made to the file whose content has [fingerprint], with [steps] so far; replaces
     * any kept before.
     */
    fun start(uri: String, fingerprint: FileFingerprint, steps: List<EditStep> = emptyList())

    /** Adds [step] to the edits kept for [uri]; nothing if they are not kept. */
    fun add(uri: String, step: EditStep)

    /** Stops keeping the edits of [uri]: they were saved or discarded. */
    fun forget(uri: String)

    /** Keeps nothing: for screens shown without the app, as in tests. */
    object None : UnsavedEdits {
        override suspend fun kept(uri: String): KeptEdits? = null

        override fun start(uri: String, fingerprint: FileFingerprint, steps: List<EditStep>) = Unit

        override fun add(uri: String, step: EditStep) = Unit

        override fun forget(uri: String) = Unit
    }
}
