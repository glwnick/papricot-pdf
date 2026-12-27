// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * The file of a shown document: what the properties sheet shows of it (ADR 0027), and the [changes] made to the
 * document, saved in [scope] into the file or into a copy the reader creates, named through the files of
 * [tools] (docs/adr/0036-saving.md). [engineStopped] is told when the engine stopped during a save, [becameCopy] when a copy
 * saved is the shown document, under its new name.
 */
@Stable
class ShownFile internal constructor(
    properties: DocumentProperties,
    internal val changes: DocumentChanges,
    private val scope: CoroutineScope,
    private val tools: DocumentTools,
    private val engineStopped: () -> Unit,
    private val becameCopy: suspend (copy: String, name: String) -> Unit,
) {
    private val files = tools.files

    /** What the properties sheet shows; a save changes the file's size, a saved copy its name too. */
    var properties: DocumentProperties by mutableStateOf(properties)
        private set

    /** What the reader can do with the changes, for the screen. */
    internal val actions = ChangeActions(
        save = ::save,
        saveCopy = ::saveCopy,
        discard = changes::discard,
        dismiss = changes.prompts::dismiss,
        allowEditing = changes.consent::allow,
        keepSignatures = changes.consent::dismiss,
    )

    /** Whether the document can be saved into its own file, rather than only into a copy. Known shortly after it opens. */
    val canSave: Boolean get() = changes.writable

    /**
     * Makes [edit] in the document and draws again what it changed, after the changes and saves before it
     * ([DocumentChanges]). Called on the main thread; throws as [DocumentChanges.edit] does, and if the engine stopped,
     * the viewer says so too.
     */
    suspend fun edit(edit: DocumentEdit): EditResult = change { changes.edit(edit) }

    /**
     * Starts making [edit], as [edit] does, in the document's own scope, so it is made even if the screen that asked
     * goes away at once (a field closed as the activity is recreated); the result holds what [edit] returns or throws.
     */
    fun startEdit(edit: DocumentEdit): Deferred<EditResult> = scope.async { this@ShownFile.edit(edit) }

    /** Takes back the last edit, as [edit] makes one; throws [IllegalStateException] if there is none. */
    suspend fun undo(): EditResult = change { checkNotNull(changes.undo()) }

    /** Makes again the last edit taken back, as [edit] makes one; throws [IllegalStateException] if there is none. */
    suspend fun redo(): EditResult = change { changes.redo() }

    /** Takes back the last edit if it is still the one made at [step] ([DocumentChanges.undo]); returns whether it did. */
    suspend fun undoIfLast(step: Int): Boolean = change { changes.undo(ifLast = step) != null }

    private suspend fun <T> change(change: suspend () -> T): T = try {
        change()
    } catch (e: EngineDiedException) {
        engineStopped()
        throw e
    }

    /** Makes again the edits kept from last time (docs/adr/0037-unsaved-edits.md), which the reader chose to restore. */
    fun restore() {
        scope.launch {
            try {
                changes.restore()
            } catch (expected: EngineDiedException) {
                engineStopped()
            }
        }
    }

    /** New pages on their way into the document. */
    internal val insertion = PageInsertion(changes, tools, scope, ::edit)

    /** Pages on their way into files of their own. */
    internal val export = PageExport(changes, tools, scope, engineStopped)

    /** The document on its way to another protection. */
    internal val protection = DocumentProtection(changes, DocumentRewrite(changes, tools, scope, engineStopped))

    /** The document on its way to become smaller. */
    internal val compression = DocumentCompression(
        changes,
        tools,
        DocumentRewrite(changes, tools, scope, engineStopped),
        scope,
        fileSize = { this.properties.fileSize },
        engineStopped,
    )

    /** The document on its way to be signed digitally, for the screen that signs it. */
    internal var signing: DigitalSigning? = null
        private set

    /**
     * Runs [goOn], by which the document leaves the app other than by a save, once the reader knows of marks for redaction that
     * were not applied, if there are any. What the screen does must be [goOn] of that screen: another one asks again.
     */
    internal fun beforeItLeaves(goOn: () -> Unit) {
        scope.launch {
            val waits = try {
                changes.marks.waits(goOn)
            } catch (expected: EngineDiedException) {
                engineStopped()
                true
            }
            if (!waits) goOn()
        }
    }

    /**
     * Starts signing the document digitally at [place], and [show]s the screen that does (docs/adr/0061-signing-flow.md).
     * One with signatures that writing it breaks, as it is damaged, asks the reader first.
     */
    internal suspend fun startSigning(place: SigningPlace, show: () -> Unit) {
        val waits = try {
            changes.consent.saveWaits { scope.launch { startSigning(place, show) } }
        } catch (expected: EngineDiedException) {
            engineStopped()
            true
        }
        if (waits) return
        signing?.forget()
        signing = DigitalSigning(changes, files, properties.name, place, engineStopped)
        show()
    }

    /** The document closes, and what it was signed into goes. */
    internal fun close() {
        insertion.close()
        export.stop()
        signing?.forget()
        protection.rewrite.forget()
        compression.close()
        changes.close()
    }

    /** Saves the document's changes into the reader's file. */
    fun save() {
        scope.launch { saving { !changes.saveWaits(copy = false) && changes.save(again = ::save) } }
    }

    /** Whether saving a copy waits for the reader to read about something first, or the engine stopped. */
    internal suspend fun copyWaits(): Boolean = try {
        changes.saveWaits(copy = true)
    } catch (expected: EngineDiedException) {
        engineStopped()
        true
    }

    /** Saves the document into [copy], a document the reader just created, which then is the shown document's file. */
    fun saveCopy(copy: String) {
        scope.launch {
            if (!saving { changes.saveCopy(copy, again = { saveCopy(copy) }) }) return@launch
            val name = files.nameOf(copy) ?: properties.name
            properties = DocumentProperties(name, properties.fileSize, properties.info)
            becameCopy(copy, name)
        }
    }

    /** Runs [save]; once it saved, the properties show the file's new size. */
    private suspend fun saving(save: suspend () -> Boolean): Boolean = try {
        save().also { saved ->
            val size = changes.fileSize
            if (saved && size != null) properties = DocumentProperties(properties.name, size, properties.info)
        }
    } catch (expected: EngineDiedException) {
        engineStopped()
        false
    }
}

/** Whether a save waits for the reader to read about marks not applied or missing fields. */
private suspend fun DocumentChanges.saveWaits(copy: Boolean): Boolean = marks.saveWaits(copy) || missing.saveWaits(copy)
