// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Makes the document of [changes] smaller (docs/adr/0076-compressing.md): a copy of it with every change is made in private storage, how
 * large it will be at each level is told as soon as it is known, and [rewrite] puts it into the reader's file, which has
 * [fileSize] bytes, or into a copy. [engineStopped] is told if the engine stopped.
 *
 * Only used on the main thread; its state is Compose state the dialog reads.
 */
@Stable
internal class DocumentCompression(
    private val changes: DocumentChanges,
    private val tools: DocumentTools,
    val rewrite: DocumentRewrite,
    private val scope: CoroutineScope,
    private val fileSize: () -> Long,
    private val engineStopped: () -> Unit,
) {
    private val sizes = mutableStateMapOf<CompressionLevel, Long>()

    /** About how large the document will be at each level, as far as that is known yet. */
    val estimates: Map<CompressionLevel, Long> get() = sizes

    /** How large the document is as it is now, with what is not saved yet. */
    var sizeNow: Long by mutableLongStateOf(0)
        private set

    /** Whether the document cannot be read well enough to tell how small it gets. */
    var isUnreadable: Boolean by mutableStateOf(false)
        private set

    private var estimating: Job? = null
    private var begun: Begun? = null

    /** A [compression] and the file it works in, which are there until it was written once. */
    private class Begun(val compression: Compression, val work: File)

    /** Finds out how large the document gets, unless that is known or on its way. */
    fun open() {
        if (estimating != null) return
        sizeNow = fileSize()
        estimating = scope.launch {
            try {
                val compression = changes.turns.withLock { begin() }
                for (level in CompressionLevel.entries) sizes[level] = compression.estimate(level)
            } catch (expected: EngineDiedException) {
                engineStopped()
            } catch (expected: DocumentDamagedException) {
                isUnreadable = true
            } catch (expected: IOException) {
                isUnreadable = true
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (expected: IllegalStateException) {
                // Not a document the engine writes.
                isUnreadable = true
            }
        }
    }

    /** Writes the document at [level], into its own file, or, [asCopy], into the one the reader is asked for. */
    fun start(level: CompressionLevel, asCopy: Boolean) = rewrite.start(asCopy) { target ->
        estimating?.cancelAndJoin()
        val size = try {
            begin().write(level, target)
        } finally {
            // One is good for one file.
            end()
        }
        if (size < sizeNow) {
            NewVersion(password = null, News(R.string.viewer_compress_done, sizeNow to size))
        } else {
            rewrite.refuse(RewriteProblem.NotSmaller)
            null
        }
    }

    /** The reader closed the dialog, or the document: nothing is kept. */
    fun close() {
        estimating?.cancel()
        estimating = null
        rewrite.stop()
        end()
        sizes.clear()
        isUnreadable = false
    }

    private suspend fun begin(): Compression {
        begun?.let { return it.compression }
        val work = withContext(changes.work) { tools.files.newSaveFile() }
        try {
            val file = withContext(changes.work) { RandomAccessFile(work, "rw") }
            // The engine works in the file through a descriptor of its own.
            val compression = FileDescriptorFile(work.name, file.fd, file).use { changes.session.startCompressing(it) }
            begun = Begun(compression, work)
            // What is not saved yet counts too, which the reader's file does not have.
            if (changes.hasUnsavedChanges) sizeNow = maxOf(sizeNow, withContext(changes.work) { work.length() })
            return compression
        } finally {
            if (begun?.work != work) tools.files.remove(work)
        }
    }

    private fun end() {
        val ended = begun ?: return
        begun = null
        ended.compression.close()
        tools.files.remove(ended.work)
    }
}
