// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.EditStep
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.OriginalChangedException
import eu.gn33.papricot.core.storage.UnsavedEdits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Why a save did not reach the reader's file (docs/adr/0036-saving.md). */
enum class SaveProblem {
    /** Another app changed the file since it was opened; nothing was written. */
    OriginalChanged,

    /** The file could not be written; the saved document is kept in private storage. */
    WriteFailed,

    /** The document could not be written at all (the engine failed, or private storage is full). */
    NotWritten,
}

/** What the reader is asked or told about the document's changes. */
sealed interface ChangesPrompt {
    /** Leaving a document with unsaved changes: save, discard or keep editing. */
    data object Leaving : ChangesPrompt

    /** A save failed for [problem]; "Save a copy" may still keep the changes. */
    data class Failed(val problem: SaveProblem) : ChangesPrompt

    /** The document has unsaved edits kept from last time: restore or discard them (docs/adr/0037-unsaved-edits.md). */
    data object Restore : ChangesPrompt

    /** Edits kept from last time were not restored, for [reason]. */
    data class NotRestored(val reason: NotRestoredReason) : ChangesPrompt
}

/**
 * What the reader is asked or told about the document's changes, one thing at a time, and where they go once the changes
 * are settled if they were leaving. Only used on the main thread.
 */
@Stable
internal class ChangesPrompts {
    var current: ChangesPrompt? by mutableStateOf(null)
        private set

    /** What to do once the reader saved or discarded the changes. */
    private var afterLeaving: (() -> Unit)? = null

    fun show(prompt: ChangesPrompt) {
        current = prompt
    }

    /** Asks whether to save before leaving, then runs [then] once the changes are settled. */
    fun leave(then: () -> Unit) {
        afterLeaving = then
        current = ChangesPrompt.Leaving
    }

    /** Says a save failed for [problem]; the reader stays. Returns false, for the save that failed. */
    fun failed(problem: SaveProblem): Boolean {
        afterLeaving = null
        current = ChangesPrompt.Failed(problem)
        return false
    }

    /** The reader chose to keep editing, or closed a question or message. */
    fun dismiss() {
        afterLeaving = null
        current = null
    }

    /** The changes reached a file or were discarded: nothing is asked any more, and the reader leaves if they were leaving. */
    fun settled() {
        current = null
        afterLeaving?.let { leave ->
            afterLeaving = null
            leave()
        }
    }
}

/**
 * The changes made to the open document and how they are saved (docs/adr/0036-saving.md): edits, undo and redo
 * through the [session], whose changed areas the [renderer] draws again, and saves into the reader's file at [uri]
 * (null for a document that has none) or into a copy, through [files], working on [work]. Edits and saves that break
 * the document's signatures wait for the reader's [consent]. Until they are saved, the [keeper] keeps them in [edits]
 * (docs/adr/0037-unsaved-edits.md).
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class DocumentChanges(
    private val session: DocumentSession,
    private val redraw: (EditResult) -> Unit,
    private val files: DocumentFiles,
    uri: String?,
    private val work: CoroutineDispatcher,
    edits: UnsavedEdits = UnsavedEdits.None,
) {
    val consent = SignatureConsent(session)

    val prompts = ChangesPrompts()

    val keeper = EditKeeper(edits, prompts, keeps = uri != null)

    /** The reader's file the document saves into; a copy saved becomes it. */
    var uri: String? = uri
        private set

    var editState: EditState by mutableStateOf(EditState.Unchanged)
        private set

    /** How many edits, undos and redos changed the outline. */
    var outlineVersion: Int by mutableIntStateOf(0)
        private set

    /** Whether the document can be saved into [uri]; otherwise only into a copy. Known shortly after it opens. */
    var writable: Boolean by mutableStateOf(false)
        private set

    var saving: Boolean by mutableStateOf(false)
        private set

    val prompt: ChangesPrompt? get() = prompts.current

    /** How many saves reached the reader's file, so the screen can say each one did. */
    var saves: Int by mutableIntStateOf(0)
        private set

    /** How many edits, undos and redos were made, so something offering to take one back knows whether it is still the last. */
    var steps: Int by mutableIntStateOf(0)
        private set

    /** The step at which each page last changed, so what was read of a page knows when to read it again. */
    val pageVersions: PageVersions = PageVersions()

    /** Whether the document has ever been edited here, which printing needs to know (ADR 0028). */
    var everEdited: Boolean = false
        private set

    /** A saved document that did not reach [uri] yet, kept in private storage. */
    private var pending: File? = null

    /** What [uri] held when it was opened or last saved; null if unknown, which counts as changed. */
    private var fingerprint: FileFingerprint? = null

    /** The size of the reader's file after the last save, null before. */
    val fileSize: Long? get() = if (pending == null) savedSize else null

    private var savedSize: Long? = null

    /** Whether there are changes the reader's file does not have. */
    val hasUnsavedChanges: Boolean get() = editState.hasUnsavedChanges || pending != null

    /**
     * Reads whether [uri] can be written and what it holds now, for saving into it later, and for keeping its edits
     * even if it cannot be written, since they can be saved into a copy (docs/adr/0037-unsaved-edits.md).
     */
    suspend fun learnFile() {
        val document = uri ?: return
        writable = files.canWrite(document)
        fingerprint = files.fingerprintOrNull(document)
        keeper.file(document, fingerprint)
    }

    /**
     * Throws [IllegalStateException] unless the [consent] allows editing: a way into editing goes through
     * [SignatureConsent.startEditing].
     */
    suspend fun edit(edit: DocumentEdit): EditResult {
        check(consent.editingAllowed) { "Edits would break the signatures, which the reader has not accepted" }
        val result = session.edit(edit)
        // An edit that changed nothing (an eraser that reached no ink, bookmarks all in the outline) is no step.
        return if (!result.changedAnything) result else changed(result) { EditStep.Edit(edit, it.added) }
    }

    suspend fun undo(): EditResult = changed(session.undo()) { EditStep.Undo }

    suspend fun redo(): EditResult = changed(session.redo()) { EditStep.Redo }

    /**
     * Makes again the edits kept from last time, which the reader chose to restore; editing a signed document was accepted
     * then, as it had to be. Throws [EngineDiedException] if the engine stopped.
     */
    suspend fun restore() {
        if (!consent.editingAllowed) consent.allow()
        keeper.restore(::edit, ::saveAside)
    }

    private fun changed(result: EditResult, step: (EditResult) -> EditStep): EditResult {
        keeper.record(step(result))
        steps++
        // A step that names no page, but for one of the outline, is one MuPDF made itself: it may have changed any.
        if (result.changes.isNotEmpty() || !result.outlineChanged) pageVersions.changed(result.changes.map { it.page.value }, steps)
        if (result.outlineChanged) outlineVersion++
        everEdited = true
        editState = result.state
        redraw(result)
        return result
    }

    /**
     * Saves into the reader's file. Throws [EngineDiedException] if the engine stopped; any other failure becomes a
     * [ChangesPrompt.Failed]. Returns whether the file has every change now; [again] makes the same save once the
     * reader accepted that it breaks signatures, if it waits for that.
     */
    suspend fun save(again: () -> Unit = {}): Boolean {
        val document = uri
        if (saving || !writable || document == null) return false
        saving = true
        try {
            val saved = savedDocument(again) ?: return false
            // A file whose content was not known when it opened counts as changed since.
            return written(saved, document) { files.replace(document, saved, fingerprint ?: throw OriginalChangedException()) }
        } finally {
            saving = false
        }
    }

    /**
     * Saves into [copy], a document the reader just created, which then is the document's file. Returns whether it
     * has every change now, and makes the same save [again] as [save] does.
     */
    suspend fun saveCopy(copy: String, again: () -> Unit = {}): Boolean {
        if (saving) return false
        saving = true
        try {
            val saved = savedDocument(again) ?: return false
            if (!written(saved, copy) { files.copy(saved, copy) }) return false
            uri = copy
            writable = files.canWrite(copy)
            return true
        } finally {
            saving = false
        }
    }

    /**
     * The document with every change, written and checked in private storage: the one kept from a save that did not
     * reach the reader's file if nothing changed since, else a new one the engine writes. Null if it cannot be written,
     * or if writing it waits for the reader to accept that it breaks the signatures; then [again] runs once they do.
     */
    private suspend fun savedDocument(again: () -> Unit): File? {
        if (consent.saveWaits(again)) return null
        if (pending != null && !editState.hasUnsavedChanges) return pending
        return if (saveAside()) pending else null
    }

    /**
     * Writes the document with every change into private storage, from where the session reads it then, as the reader's
     * file has to wait; returns whether it was written, and says why not otherwise. Throws [EngineDiedException] if the
     * engine stopped.
     */
    private suspend fun saveAside(): Boolean {
        val file = withContext(work) { files.newSaveFile() }
        val access = withContext(work) { RandomAccessFile(file, "rw") }
        val target = FileDescriptorFile(file.name, access.fd, access)
        val written = try {
            session.save(target)
            true
        } catch (expected: DocumentDamagedException) {
            false
        } catch (e: EngineDiedException) {
            target.close()
            files.remove(file)
            throw e
        }
        if (!written) {
            target.close()
            files.remove(file)
            return prompts.failed(SaveProblem.NotWritten)
        }
        // The session reads the document from the new file now, which has every change.
        editState = session.editState()
        pending?.let(files::remove)
        pending = file
        keeper.record(EditStep.SavedAside)
        return true
    }

    /**
     * Writes [saved] into the reader's file or a copy, [target], through [write], and returns whether it got there. Once
     * it did, the name of [saved] goes, while the engine still reads it, the edits kept until then go, and the reader
     * leaves if they were leaving; otherwise they are told why it did not.
     */
    private suspend fun written(saved: File, target: String, write: suspend () -> FileFingerprint): Boolean {
        val problem = try {
            val written = write()
            fingerprint = written
            savedSize = written.size
            keeper.saved(target, written)
            null
        } catch (expected: OriginalChangedException) {
            SaveProblem.OriginalChanged
        } catch (expected: IOException) {
            SaveProblem.WriteFailed
        } catch (expected: SecurityException) {
            SaveProblem.WriteFailed
        }
        if (problem != null) return prompts.failed(problem)
        saves++
        files.remove(saved)
        pending = null
        prompts.settled()
        return true
    }

    /** Runs [then] now if the file has every change, otherwise once the reader saved or discarded them. */
    fun leave(then: () -> Unit) {
        if (hasUnsavedChanges) prompts.leave(then) else then()
    }

    /** Drops the changes the reader's file does not have, and leaves if the reader was leaving. */
    fun discard() {
        pending?.let(files::remove)
        pending = null
        editState = EditState.Unchanged
        keeper.discarded()
        prompts.settled()
    }

    /**
     * The document closes: a saved document that never reached the reader's file is no longer needed, as the kept edits
     * make it again.
     */
    fun close() {
        pending?.let(files::remove)
        pending = null
    }
}

private suspend fun DocumentFiles.fingerprintOrNull(document: String): FileFingerprint? = try {
    fingerprint(document)
} catch (expected: IOException) {
    null
} catch (expected: SecurityException) {
    null
}

/**
 * The step of [DocumentChanges] at which each page last changed (docs/adr/0045-annotation-list.md), 0 for one that has
 * not; a step that names no page, as MuPDF's own steps do not, changes every page. Only used on the main thread.
 */
@Stable
internal class PageVersions {
    private val pages = mutableStateMapOf<Int, Int>()
    private var all by mutableIntStateOf(0)

    /** The step at which [page] last changed; reads Compose state. */
    fun of(page: Int): Int = maxOf(all, pages[page] ?: 0)

    /** The step at which any page last changed; reads Compose state. */
    val latest: Int get() = maxOf(all, pages.values.maxOrNull() ?: 0)

    fun changed(pages: List<Int>, step: Int) {
        if (pages.isEmpty()) all = step else for (page in pages) this.pages[page] = step
    }
}
