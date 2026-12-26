// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.OriginalChangedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Why a document was not written anew, or not into the reader's file. */
internal enum class RewriteProblem {
    /** The document allows its owner only, and the password given is not the owner's. */
    WrongOwner,

    /** It would be no smaller. */
    NotSmaller,

    /** Another app changed the file since it was opened; nothing was written. */
    FileChanged,

    /** The file could not be written. */
    NotWritten,

    /** The document could not be written at all. */
    NotMade,
}

/** What a reader is told once: the string resource [text], which tells the [sizes] of the file before and after, if given. */
internal class News(@StringRes val text: Int, val sizes: Pair<Long, Long>? = null)

/** Opens the document shown again, from [copy] or its own file if null, with [password], and says the [news] once it shows. */
internal fun interface Reopening {
    fun reopen(copy: String?, password: DocumentPassword?, news: News)
}

/** How a document written anew opens, and what is new about it. */
internal class NewVersion(val password: DocumentPassword?, val news: News)

/**
 * Writes the document of [changes] anew with every change, as a tool makes it: into a file of its own that the [tools] make, then
 * into the reader's file or a copy, and opens it again from there. [engineStopped] is told if the engine stopped.
 *
 * Only used on the main thread; its state is Compose state the tool's dialog reads.
 */
@Stable
internal class DocumentRewrite(
    private val changes: DocumentChanges,
    private val tools: DocumentTools,
    private val scope: CoroutineScope,
    private val engineStopped: () -> Unit,
) {
    private val files: DocumentFiles get() = tools.files

    var isWorking: Boolean by mutableStateOf(false)
        private set

    /** Whether it can still be stopped: the reader's file is not being written yet. */
    var canStop: Boolean by mutableStateOf(true)
        private set

    /** What went wrong last, until something else is tried. */
    var problem: RewriteProblem? by mutableStateOf(null)
        private set

    /** The document written, waiting for the copy it goes into. */
    var readyForCopy: Boolean by mutableStateOf(false)
        private set

    /** What was written, until it reached a file or was given up, and how it opens. */
    private var made: Made? = null
    private var job: Job? = null

    private class Made(val file: File, val version: NewVersion)

    /**
     * Has [write] write the document, and puts it into its own file, or, [asCopy], keeps it ready for the one the reader is asked
     * for. [write] returns what came of it, or sets a problem with [refuse] and returns null.
     */
    fun start(asCopy: Boolean, write: suspend (FileDescriptorFile) -> NewVersion?) = work {
        forget()
        make(write)
        if (made != null && asCopy) readyForCopy = true
        if (made != null && !asCopy) saveAsFile()
    }

    /** Says why nothing comes of the document being written. */
    fun refuse(why: RewriteProblem) {
        problem = why
    }

    /** The reader chose [copy], a new document, or gave up if null. */
    fun chose(copy: String?) {
        readyForCopy = false
        when {
            copy == null -> forget()
            // Android stopped the app behind its picker, and nothing of what was made is known.
            made == null -> problem = RewriteProblem.NotMade
            else -> work { save(copy, copy) { files.copy(it, copy) } }
        }
    }

    /** There is no app to choose a file with. */
    fun noPicker() {
        readyForCopy = false
        forget()
        problem = RewriteProblem.NotWritten
    }

    fun dismiss() {
        problem = null
    }

    /** Gives up writing, if [canStop]; what was written goes. */
    fun stop() {
        if (!canStop) return
        job?.cancel()
        readyForCopy = false
        forget()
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
        job = scope.launch {
            try {
                block()
            } catch (expected: EngineDiedException) {
                engineStopped()
            } finally {
                isWorking = false
                canStop = true
            }
        }
    }

    private suspend fun make(write: suspend (FileDescriptorFile) -> NewVersion?) = changes.turns.withLock {
        var version: NewVersion? = null
        try {
            val file = files.written(changes.work) { version = write(it) }
            val ready = version
            if (ready != null) made = Made(file, ready) else files.remove(file)
        } catch (expected: DocumentDamagedException) {
            problem = RewriteProblem.NotMade
        } catch (stopped: CancellationException) {
            throw stopped
        } catch (expected: IllegalStateException) {
            // Not a document the engine writes.
            problem = RewriteProblem.NotMade
        } catch (expected: IOException) {
            problem = RewriteProblem.NotMade
        }
    }

    private suspend fun saveAsFile() {
        val document = changes.uri
        if (document == null) {
            forget()
            problem = RewriteProblem.NotWritten
        } else {
            save(copy = null, document) { files.replace(document, it, changes.fingerprint ?: throw OriginalChangedException()) }
        }
    }

    /** Has [write] put what was made into [target], and opens it from there. */
    private suspend fun save(copy: String?, target: String, write: suspend (File) -> FileFingerprint) {
        val ready = made ?: return
        canStop = false
        problem = changes.turns.withLock {
            try {
                changes.reached(target, write(ready.file))
                null
            } catch (expected: OriginalChangedException) {
                RewriteProblem.FileChanged
            } catch (expected: IOException) {
                RewriteProblem.NotWritten
            } catch (expected: SecurityException) {
                RewriteProblem.NotWritten
            }
        }
        forget()
        if (problem == null) tools.reopening.reopen(copy, ready.version.password, ready.version.news)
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
