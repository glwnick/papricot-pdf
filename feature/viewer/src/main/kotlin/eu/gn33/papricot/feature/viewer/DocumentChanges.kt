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
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.EditStep
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.OriginalChangedException
import eu.gn33.papricot.core.storage.SharedFile
import eu.gn33.papricot.core.storage.UnsavedEdits
import eu.gn33.papricot.core.storage.fingerprintOrNull
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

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

    /** [count] fields the form requires are empty, which a save, into a [copy] or the file, waits for. */
    data class Missing(val count: Int, val copy: Boolean) : ChangesPrompt

    /** [count] marks for redaction were not applied, which a save, into a [copy] or the file, waits for. */
    data class Marks(val count: Int, val copy: Boolean) : ChangesPrompt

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

    /** Tells the reader what a save waits for; they may still be leaving, after it. */
    fun warn(waitsFor: ChangesPrompt) {
        current = waitsFor
    }

    /** The reader read a warning and goes on, to the question they were asked before it, if they are leaving. */
    fun warned() {
        current = if (afterLeaving == null) null else ChangesPrompt.Leaving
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

/** A change the document could not take, the [count]th, on [page] (from 0), or on the document if null. */
data class NotMade(val count: Int, val page: Int?)

/** The changes the document could not take, being damaged, so the screen can say so. */
@Stable
internal class RefusedChanges {
    /** The last one, or null. */
    var last: NotMade? by mutableStateOf(null)
        private set

    /** Runs [change]; a [DocumentDamagedException] it throws is the [last] one. */
    suspend fun told(change: suspend () -> EditResult): EditResult = try {
        change()
    } catch (e: DocumentDamagedException) {
        last = NotMade((last?.count ?: 0) + 1, e.page?.value)
        throw e
    }
}

/**
 * The changes made to the open document and how they are saved (docs/adr/0036-saving.md): edits, undo and redo
 * through the [session], whose changed areas the [renderer] draws again, and saves into the reader's file at [uri]
 * (null for a document that has none) or into a copy, through [files], working on [work]. Edits and saves that break
 * the document's signatures wait for the reader's [consent]. Until they are saved, the [keeper] keeps them
 * (docs/adr/0037-unsaved-edits.md), as the [terms] say.
 *
 * Edits, undos, redos, saves and restores each wait for the one before ([turns]), so the engine, the kept edits and the
 * reader's file see them in one order: an edit made while a save is on its way is made after it, and kept.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class DocumentChanges(
    val session: DocumentSession,
    private val shows: ShowsChanges,
    private val files: DocumentFiles,
    uri: String?,
    val work: CoroutineDispatcher,
    terms: EditTerms = EditTerms(),
) {
    val consent = SignatureConsent(session)

    val prompts = ChangesPrompts()

    val keeper = EditKeeper(terms.edits, prompts, keeps = uri != null)

    /** What the scripts of the document's form ask and say while its fields are filled. */
    val scripts = FormScriptTalk(session, terms.formScripts)

    /** The reader's file the document saves into; a copy saved becomes it. */
    var uri: String? = uri
        private set

    var editState: EditState by mutableStateOf(EditState.Unchanged)
        private set

    /** How many edits, undos and redos changed the outline. */
    var outlineVersion: Int by mutableIntStateOf(0)
        private set

    /** How many edits, undos and redos changed what the document says of itself. */
    var detailsVersion: Int by mutableIntStateOf(0)
        private set

    /** How many edits, undos and redos may have changed the links of its pages. */
    var linksVersion: Int by mutableIntStateOf(0)
        private set

    /** Whether the document can be saved into [uri]; otherwise only into a copy. Known shortly after it opens. */
    var writable: Boolean by mutableStateOf(false)
        private set

    var saving: Boolean by mutableStateOf(false)
        private set

    val prompt: ChangesPrompt? get() = prompts.current

    /** Edits, undos and redos the document could not take, being damaged. */
    val refused = RefusedChanges()

    /** Taken by each edit, undo, redo, save, restore and signing while it runs. */
    val turns = Mutex()

    /** Required fields still empty, which the reader is told of before a save. */
    val missing = MissingFieldsCheck(session, prompts, turns)

    /** Marks for redaction not applied, which the reader is told of before the document is saved or leaves the app. */
    val marks = UnappliedMarks(session, prompts, turns)

    /** How many saves reached the reader's file, so the screen can say each one did. */
    var saves: Int by mutableIntStateOf(0)
        private set

    /** How many edits, undos and redos were made, so something offering to take one back knows whether it is still the last. */
    var steps: Int by mutableIntStateOf(0)
        private set

    /** The step at which each page last changed, so what was read of a page knows when to read it again. */
    val pageVersions: PageVersions = PageVersions()

    /** Which page is which, as edits move, delete and add them (docs/adr/0065-following-pages.md). */
    val pageMoves: PageMoves = PageMoves(session.pageCount, shows)
    val pageIds: PageIds get() = pageMoves.ids

    /** Whether the document has ever been edited here, which printing needs to know (ADR 0028). */
    var everEdited: Boolean = false
        private set

    /** The fonts the reader added, which text on the pages is written in. */
    val fonts: AddedFonts = terms.fonts
    private val documentFonts = DocumentFonts(session, terms.fonts, work)

    /** Whether a save made text that was added part of its page, for the message that says so. */
    val settledText = SettledText()

    /** Files whose pages were put in, open while an edit waits to be kept (docs/adr/0037-unsaved-edits.md). */
    private val inserted = ArrayList<SharedFile>()

    /** A saved document that did not reach [uri] yet, kept in private storage. */
    private val pending = PendingSave(session, files, work)

    /** What [uri] held when it was opened or last saved; null if unknown, which counts as changed. */
    var fingerprint: FileFingerprint? = null
        private set

    /** The size of the reader's file after the last save, null before. */
    val fileSize: Long? get() = if (pending.file == null) savedSize else null

    private var savedSize: Long? = null

    /** Whether there are changes the reader's file does not have. */
    val hasUnsavedChanges: Boolean get() = editState.hasUnsavedChanges || pending.file != null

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
     * [SignatureConsent.startEditing]. Throws as the [session] does; one the document cannot take, being damaged, is
     * also [refused].
     */
    suspend fun edit(edit: DocumentEdit): EditResult {
        val asked = pageIds
        return marks.changing {
            val now = edit.following(asked, pageIds) ?: return@changing EditResult(emptyList(), editState)
            val make: suspend () -> EditResult = { refused.told { editNow(now) { scripts.make(now) } } }
            (if (now is DocumentEdit.PagesEdit) pageMoves.during(make) else make()).also { scripts.tell(now, it.scripts) }
        }
    }

    private suspend fun editNow(edit: DocumentEdit, make: suspend () -> FormScriptTalk.Made): EditResult {
        check(consent.allows(edit)) { "The edit would break the signatures, which the reader has not accepted" }
        documentFonts.readyFor(edit)
        val made = make()
        if (made.result.changedAnything) {
            missing.made(edit)
            marks.made(edit)
        }
        // An edit that changed nothing (an eraser that reached no ink, a value the form refused) is no step.
        return if (!made.result.changedAnything) {
            made.result
        } else {
            ((edit as? DocumentEdit.InsertPages)?.file as? SharedFile)?.let { inserted += it.share() }
            changed(made.result) {
                EditStep.Edit(edit, it.added, made.answers, it.pages?.copiedIds.orEmpty())
            }
        }
    }

    /**
     * Takes back the last change; with [ifLast], only if it is still the one that made [steps] what it was then, and
     * null if it is not. An offer to take a change back gives it, as an edit on its way when the reader chooses Undo is
     * made first.
     */
    suspend fun undo(ifLast: Int? = null): EditResult? = marks.changing {
        if (ifLast != null && steps != ifLast) return@changing null
        pageMoves.during { refused.told { changed(session.undo()) { EditStep.Undo } } }.also { missing.stepped() }
    }

    suspend fun redo(): EditResult = marks.changing {
        pageMoves.during { refused.told { changed(session.redo()) { EditStep.Redo } } }.also { missing.stepped() }
    }

    /**
     * Makes again the edits kept from last time, which the reader chose to restore; editing a signed document was accepted
     * then, as it had to be. Throws [EngineDiedException] if the engine stopped.
     */
    suspend fun restore() = marks.changing {
        consent.allowAgain()
        val again: suspend (EditStep.Edit) -> EditResult = { step -> editNow(step.edit) { scripts.makeAgain(step) } }
        pageMoves.during { keeper.restore(again) { savedDocument() != null } }
    }

    private fun changed(result: EditResult, step: (EditResult) -> EditStep): EditResult {
        keeper.record(step(result))
        steps++
        val moved = result.pages
        when {
            // Where the pages are, what was read by their numbers is of others.
            // Hidden data is also what fields do, which shows on no page.
            moved != null || result.hiddenDataRemoved -> pageVersions.changed(emptyList(), steps)
            // A step that names no page, but for one of the outline or the details, is one MuPDF made itself: it may have changed any.
            result.changes.isNotEmpty() || !(result.outlineChanged || result.detailsChanged) ->
                pageVersions.changed(result.changes.map { it.page.value }, steps)
        }
        if (result.outlineChanged || moved != null) outlineVersion++
        if (result.detailsChanged) detailsVersion++
        if (result.hiddenDataRemoved) linksVersion++
        everEdited = true
        editState = result.state
        moved?.let(pageMoves::moved)
        shows.redraw(result)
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
            return turns.withLock {
                val saved = savedDocument(again) ?: return@withLock false
                // A file whose content was not known when it opened counts as changed since.
                written(document) { files.replace(document, saved, fingerprint ?: throw OriginalChangedException()) }
            }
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
            return turns.withLock {
                val saved = savedDocument(again) ?: return@withLock false
                if (!written(copy) { files.copy(saved, copy) }) return@withLock false
                uri = copy
                writable = files.canWrite(copy)
                true
            }
        } finally {
            saving = false
        }
    }

    /**
     * The document with every change, written and checked in private storage: the one kept from a save that did not
     * reach the reader's file if nothing changed since, else a new one the engine writes, from which the session reads
     * then, as the reader's file has to wait. Null if it cannot be written, and the reader is told why; with [again], also
     * if writing it waits for the reader to accept that it breaks the signatures, and [again] runs once they do. Throws
     * [EngineDiedException] if the engine stopped.
     */
    private suspend fun savedDocument(again: (() -> Unit)? = null): File? {
        if (again != null && consent.saveWaits(again)) return null
        if (pending.file == null || editState.hasUnsavedChanges) {
            val report = pending.write()
            if (report != null) {
                keeper.record(EditStep.SavedAside)
                if (report.settled.isNotEmpty()) {
                    steps++
                    pageVersions.changed(report.settled.map { it.value }, steps)
                    settledText.settled()
                }
                editState = session.editState()
            } else {
                val _ = prompts.failed(SaveProblem.NotWritten)
            }
        }
        return pending.file?.takeIf { !editState.hasUnsavedChanges }
    }

    /**
     * Writes the [pending] document into the reader's file or a copy, [target], through [write], and returns whether it
     * got there. Once it did, its name goes, while the engine still reads it, the edits kept until then go, and the reader
     * leaves if they were leaving; otherwise they are told why it did not.
     */
    private suspend fun written(target: String, write: suspend () -> FileFingerprint): Boolean {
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
        pageMoves.saved(target)
        saves++
        pending.drop()
        prompts.settled()
        return true
    }

    /**
     * A signed document with every change is in [target], which holds what [written] says, and is opened in this one's place:
     * nothing is left to save or to keep (docs/adr/0061-signing-flow.md).
     */
    suspend fun reached(target: String, written: FileFingerprint) {
        fingerprint = written
        keeper.saved(target, written)
        pageMoves.saved(target)
        pending.drop()
        editState = EditState.Unchanged
    }

    /** Drops the changes the reader's file does not have, and leaves if the reader was leaving. */
    fun discard() {
        pending.drop()
        editState = EditState.Unchanged
        keeper.discarded()
        prompts.settled()
    }

    /**
     * The document closes: a saved document that never reached the reader's file is no longer needed, as the kept edits
     * make it again.
     */
    fun close() {
        scripts.close()
        pending.drop()
        keeper.close()
        inserted.forEach { it.close() }
        inserted.clear()
    }
}

/** What shows the document, which is told of each change made to it, on the main thread and at once. */
internal fun interface ShowsChanges {
    /** Draws again what [result] changed. */
    fun redraw(result: EditResult)

    /** The pages [before] are the ones [now], as [change] says; told before [redraw]. */
    fun pagesMoved(change: PagesChange, before: PageIds, now: PageIds) = Unit

    /** The file [target] has every change now, and the pages [now]. */
    suspend fun saved(target: String, now: PageIds) = Unit
}

/** Runs [then] now if the file has every change, otherwise once the reader saved or discarded them. */
internal fun DocumentChanges.leave(then: () -> Unit) {
    if (hasUnsavedChanges) prompts.leave(then) else then()
}

/**
 * What edits are made on: [edits] keeps those not saved, [formScripts] is whether the scripts of a form run while it is
 * filled in (docs/adr/0053-form-scripts.md), and [fonts] are the reader's own to write in.
 */
internal class EditTerms(
    val edits: UnsavedEdits = UnsavedEdits.None,
    val formScripts: Flow<Boolean> = flowOf(true),
    val fonts: AddedFonts = AddedFonts.None,
)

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

/** Whether text added to a page became part of it (docs/adr/0079-text-on-pages.md). */
internal class SettledText {
    private var isNew = false

    fun settled() {
        isNew = true
    }

    /** Whether some did since this was last asked. */
    fun take(): Boolean = isNew.also { isNew = false }
}
