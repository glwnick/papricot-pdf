// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.EngineDiedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** How far writing files is: [done] of [total]. */
internal data class ExportProgress(val done: Int, val total: Int)

/** What came of writing files: [written] of [total], and why not all if it was not the reader who stopped it. */
internal data class ExportResult(val written: Int, val total: Int, val problem: ExportProblem? = null) {
    /** Whether the reader stopped it. */
    val wasStopped: Boolean get() = written < total && problem == null
}

internal enum class ExportProblem {
    /** The document cannot give the pages. */
    Damaged,

    /** The file, or its folder, cannot be written. */
    NotWritten,

    /** The file chosen is the document's own. */
    OwnFile,

    /** Which pages were chosen is not known any more, as they changed since. */
    PagesLost,

    /** The device has no app to pick a place with. */
    NoPicker,
}

/** A file with the [pages] of the document, from 0; [place] gives its address, where an empty one is if it [isMadeHere]. */
private class NewFile(val pages: List<Int>, val isMadeHere: Boolean, val place: suspend () -> String)

/** The document's own file was chosen to be written over. */
private class OwnFileException : IOException("The document cannot be written over by some of its pages")

/** There are no pages to write. */
private class PagesLostException : IOException("The pages chosen are not known any more")

/**
 * Writes pages of the document of [changes], as it is now, into new files (docs/adr/0069-extracting-and-splitting.md),
 * and never changes the document or a file that was there. It lives as long as the document is open, so the screen may turn
 * meanwhile. Works in [scope] with [tools]; [engineStopped] is told when the engine stopped.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class PageExport(
    private val changes: DocumentChanges,
    private val tools: DocumentTools,
    private val scope: CoroutineScope,
    private val engineStopped: () -> Unit,
) {
    /** How far it is; null while nothing is written. */
    var progress: ExportProgress? by mutableStateOf(null)
        private set

    /** What came of the last files, until that is [told]. */
    var result: ExportResult? by mutableStateOf(null)
        private set

    private var job: Job? = null

    /** Writes [pages] into [target], which the reader just made, or chose to have written over. Without any, the new file goes again. */
    fun extract(pages: List<Int>, target: String) = write(listOf(NewFile(pages, isMadeHere = false) { target }))

    /** There was nothing to pick a place with. */
    fun noPicker() {
        if (progress == null) result = ExportResult(0, 1, ExportProblem.NoPicker)
    }

    /** Writes each of [parts] into a file in [folder], called as the one at its place in [names]. */
    fun split(parts: List<DocumentPart>, names: List<String>, folder: String) = write(
        parts.zip(names) { part, name -> NewFile(part.pages, isMadeHere = true) { tools.folders.create(folder, name, PDF_TYPE) } },
    )

    /** Stops where it is: the file being written goes, those before it stay. */
    fun stop() {
        job?.cancel()
    }

    /** The reader knows of the [result]. */
    fun told() {
        result = null
    }

    private fun write(files: List<NewFile>) {
        if (progress != null) return
        result = null
        progress = ExportProgress(0, files.size)
        job = scope.launch {
            var problem: ExportProblem? = null
            try {
                for ((index, file) in files.withIndex()) {
                    write(file)
                    progress = ExportProgress(index + 1, files.size)
                }
            } catch (expected: DocumentDamagedException) {
                problem = ExportProblem.Damaged
            } catch (expected: OwnFileException) {
                problem = ExportProblem.OwnFile
            } catch (expected: PagesLostException) {
                problem = ExportProblem.PagesLost
            } catch (expected: IOException) {
                problem = ExportProblem.NotWritten
            } catch (expected: SecurityException) {
                problem = ExportProblem.NotWritten
            } catch (expected: EngineDiedException) {
                engineStopped()
            } catch (e: CancellationException) {
                throw e
            } catch (expected: IllegalStateException) {
                // The document closed meanwhile, which stops it too.
            } finally {
                // Also once the reader stopped it.
                result = ExportResult(progress?.done ?: 0, files.size, problem)
                progress = null
            }
        }
    }

    private suspend fun write(file: NewFile) {
        // An address that got lost on its way here would leave an empty file.
        val target = withContext(NonCancellable) { file.place() }
        var isEmpty = file.isMadeHere
        var isWhole = false
        var saved: File? = null
        try {
            if (!file.isMadeHere) isEmpty = chosen(target)
            if (file.pages.isEmpty()) throw PagesLostException()
            saved = tools.files.newSaveFile()
            changes.turns.withLock { withContext(tools.work) { changes.session.extractInto(saved, file.pages) } }
            val _ = tools.files.copy(saved, target)
            isWhole = true
        } finally {
            saved?.let(tools.files::remove)
            if (!isWhole && isEmpty) withContext(NonCancellable) { tools.folders.discard(target) }
        }
    }

    /**
     * Whether [target], which the reader chose, is empty. One that holds something is written over once its pages are ready,
     * and never deleted; the document's own is refused.
     */
    private suspend fun chosen(target: String): Boolean {
        val before = withContext(NonCancellable) { tools.files.fingerprintOrNull(target) }
        if (before?.size == 0L) return true
        if (target == changes.uri || before != null && before == changes.fingerprint) throw OwnFileException()
        return false
    }
}
