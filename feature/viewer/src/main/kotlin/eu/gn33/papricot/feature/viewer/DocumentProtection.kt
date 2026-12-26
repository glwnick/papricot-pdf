// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.OriginalChangedException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Why a document was not protected, or its protection not removed. */
internal enum class ProtectionProblem {
    /** The document allows its owner only, and the password given is not the owner's. */
    WrongOwner,

    /** Another app changed the file since it was opened; nothing was written. */
    FileChanged,

    /** The file could not be written. */
    NotWritten,

    /** The document could not be written at all. */
    NotProtected,
}

/** What the reader asked for: [protection], as the owner of the document if [owner] is given. */
internal class ProtectionRequest(val protection: Protection, val owner: DocumentPassword?)

/** Opens the document shown again, from [copy] or its own file if null, with [password], and says the [news] once it shows. */
internal fun interface Reopening {
    fun reopen(copy: String?, password: DocumentPassword?, news: Int)
}

/**
 * Gives the document of [changes] another protection (docs/adr/0074-password-protection.md): it is written with every change into a
 * file of its own that the [tools] make, then into the reader's file or a copy, and opened again from there.
 * The passwords are held in memory only, and no longer than that takes. [engineStopped] is told if the engine stopped.
 *
 * Only used on the main thread; its state is Compose state the dialog reads.
 */
@Stable
internal class DocumentProtection(
    private val changes: DocumentChanges,
    private val tools: DocumentTools,
    private val scope: CoroutineScope,
    private val engineStopped: () -> Unit,
) {
    private val files: DocumentFiles get() = tools.files

    var isWorking: Boolean by mutableStateOf(false)
        private set

    /** What went wrong last, until something else is tried. */
    var problem: ProtectionProblem? by mutableStateOf(null)
        private set

    /** The document written with its new protection, waiting for the copy it goes into. */
    var readyForCopy: Boolean by mutableStateOf(false)
        private set

    /** What was written, until it reached a file or was given up, and how it opens. */
    private var made: Made? = null

    private class Made(val file: File, val protection: Protection)

    /** Writes the document as [request] says, into its own file, or, [asCopy], ready for the one the reader is asked for. */
    fun start(request: ProtectionRequest, asCopy: Boolean) = work {
        forget()
        problem = write(request)
        if (problem == null && asCopy) readyForCopy = true
        if (problem == null && !asCopy) saveAsFile()
    }

    /** The reader chose [copy], a new document, or gave up if null. */
    fun chose(copy: String?) {
        readyForCopy = false
        when {
            copy == null -> forget()
            // Android stopped the app behind its picker, and nothing of the password was kept.
            made == null -> problem = ProtectionProblem.NotProtected
            else -> work { save(copy, copy) { files.copy(it, copy) } }
        }
    }

    /** There is no app to choose a file with. */
    fun noPicker() {
        readyForCopy = false
        forget()
        problem = ProtectionProblem.NotWritten
    }

    fun dismiss() {
        problem = null
    }

    /** What was written goes, unless it reached a file. */
    fun forget() {
        made?.let { files.remove(it.file) }
        made = null
    }

    private fun work(block: suspend () -> Unit) {
        if (isWorking) return
        isWorking = true
        problem = null
        scope.launch {
            try {
                block()
            } catch (expected: EngineDiedException) {
                engineStopped()
            } finally {
                isWorking = false
            }
        }
    }

    private suspend fun write(request: ProtectionRequest): ProtectionProblem? = changes.turns.withLock {
        var allowed = false
        try {
            val file = files.written(changes.work) { allowed = changes.session.protect(request.protection, it, request.owner) }
            if (allowed) made = Made(file, request.protection) else files.remove(file)
            ProtectionProblem.WrongOwner.takeUnless { allowed }
        } catch (expected: DocumentDamagedException) {
            ProtectionProblem.NotProtected
        } catch (expected: IllegalStateException) {
            // Not a document the engine writes.
            ProtectionProblem.NotProtected
        } catch (expected: IOException) {
            ProtectionProblem.NotProtected
        }
    }

    private suspend fun saveAsFile() {
        val document = changes.uri
        if (document == null) {
            forget()
            problem = ProtectionProblem.NotWritten
        } else {
            save(copy = null, document) { files.replace(document, it, changes.fingerprint ?: throw OriginalChangedException()) }
        }
    }

    /** Has [write] put what was made into [target], and opens it from there. */
    private suspend fun save(copy: String?, target: String, write: suspend (File) -> FileFingerprint) {
        val ready = made ?: return
        problem = changes.turns.withLock {
            try {
                changes.reached(target, write(ready.file))
                null
            } catch (expected: OriginalChangedException) {
                ProtectionProblem.FileChanged
            } catch (expected: IOException) {
                ProtectionProblem.NotWritten
            } catch (expected: SecurityException) {
                ProtectionProblem.NotWritten
            }
        }
        forget()
        if (problem != null) return
        val passwords = ready.protection as? Protection.Passwords
        val news = if (passwords == null) R.string.viewer_protect_removed else R.string.viewer_protect_done
        // Whoever protects a document is its owner; one that opens without a password is opened so.
        tools.reopening.reopen(copy, passwords?.owner?.takeIf { passwords.open != null }, news)
    }
}

/** A new private file with what [write] wrote; whatever stops it, no file is left behind. */
internal suspend fun DocumentFiles.written(work: CoroutineDispatcher, write: suspend (FileDescriptorFile) -> Unit): File {
    val made = withContext(work) { newSaveFile() }
    var isWritten = false
    try {
        val access = withContext(work) { RandomAccessFile(made, "rw") }
        FileDescriptorFile(made.name, access.fd, access).use { write(it) }
        isWritten = true
        return made
    } finally {
        if (!isWritten) remove(made)
    }
}
