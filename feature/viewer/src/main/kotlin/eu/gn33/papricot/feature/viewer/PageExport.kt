// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.WholeFiles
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
internal data class ExportProgress(val done: Int, val total: Int, val kind: ExportKind = ExportKind.Pages)

/** What is written, for the words about it. */
internal enum class ExportKind {
    /** Documents of some of the pages. */
    Pages,

    /** Pictures of pages, for the reader's folder. */
    Pictures,

    /** Pictures of pages, for another app. */
    SharedPictures,
}

/** Pictures at [uris], of one type, ready for another app. */
internal data class PicturesToShare(val uris: List<Uri>, val mimeType: String)

/**
 * What came of writing files: [written] of [total], and why not all if it was not the reader who stopped it. Those made
 * [toShare] have yet to be handed over.
 */
internal data class ExportResult(
    val written: Int,
    val total: Int,
    val problem: ExportProblem? = null,
    val kind: ExportKind = ExportKind.Pages,
    val toShare: PicturesToShare? = null,
) {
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

/** Writes one file, whole or not at all. */
private typealias NewFile = suspend () -> Unit

/** The document's own file was chosen to be written over. */
private class OwnFileException : IOException("The document cannot be written over by some of its pages")

/** There are no pages to write. */
private class PagesLostException : IOException("The pages chosen are not known any more")

/**
 * Writes pages of the document of [changes], as it is now, into new files (docs/adr/0069-extracting-and-splitting.md), also as
 * pictures (docs/adr/0072-pdf-to-pictures.md), and never changes the document or a file that was there. It lives as long as the
 * document is open, so the screen may turn meanwhile. Works in [scope] with [tools]; [engineStopped] is told when the engine stopped.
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

    private val whole = WholeFiles(tools.files, tools.settings.files.folders)
    private var job: Job? = null

    /** Writes [pages] into [target], which the reader just made, or chose to have written over. Without any, the new file goes again. */
    fun extract(pages: List<Int>, target: String) = write(
        ExportKind.Pages,
        listOf { whole.fill(target, { refuseOwn(target, it) }) { extract(pages, it) } },
    )

    /** There was nothing to pick a place with. */
    fun noPicker() {
        if (progress == null) result = ExportResult(0, 1, ExportProblem.NoPicker)
    }

    /** Writes each of [parts] into a file in [folder], called as the one at its place in [names]. */
    fun split(parts: List<DocumentPart>, names: List<String>, folder: String) = write(
        ExportKind.Pages,
        parts.zip(names) { part, name -> { whole.create(folder, name, PDF_TYPE) { extract(part.pages, it) } } },
    )

    /** Writes a picture of each of [pages], which looks like [look], into [folder], called as the one at its place in [names]. */
    fun savePictures(pages: List<Int>, look: PictureLook, names: List<String>, folder: String) = write(
        ExportKind.Pictures,
        pages.zip(names) { page, name -> { whole.create(folder, name, look.format.mimeType) { draw(page, look, it) } } },
    )

    /** Makes the same pictures for another app; they are ready once the [result] has them. */
    fun sharePictures(pages: List<Int>, look: PictureLook, names: List<String>) {
        val shared = tools.settings.files.shared
        var folder: File? = null
        val files = pages.zip(names) { page, name ->
            suspend {
                val into = folder ?: shared.newFolder().also { folder = it }
                draw(page, look, File(into, name))
            }
        }
        write(ExportKind.SharedPictures, files) { isWhole ->
            val made = folder
            if (isWhole && made != null) {
                PicturesToShare(names.map { shared.addressOf(File(made, it)) }, look.format.mimeType)
            } else {
                null.also { made?.deleteRecursively() }
            }
        }
    }

    /** Stops where it is: the file being written goes, those before it stay. */
    fun stop() {
        job?.cancel()
    }

    /** The reader knows of the [result]. */
    fun told() {
        result = null
    }

    /** Writes [files] one after another; [finish] is told whether all are there, and gives what is to be shared of them. */
    private fun write(kind: ExportKind, files: List<NewFile>, finish: (isWhole: Boolean) -> PicturesToShare? = { null }) {
        if (progress != null) return
        result = null
        progress = ExportProgress(0, files.size, kind)
        job = scope.launch {
            var problem: ExportProblem? = null
            try {
                for ((index, file) in files.withIndex()) {
                    file()
                    progress = ExportProgress(index + 1, files.size, kind)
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
                val written = progress?.done ?: 0
                // One inside the other: changing threads in one go loses the result of a job that was stopped.
                val toShare = withContext(NonCancellable) { withContext(tools.work) { finish(written == files.size) } }
                result = ExportResult(written, files.size, problem, kind, toShare)
                progress = null
            }
        }
    }

    private suspend fun extract(pages: List<Int>, made: File) {
        if (pages.isEmpty()) throw PagesLostException()
        changes.turns.withLock { withContext(tools.work) { changes.session.extractInto(made, pages) } }
    }

    /** Edits wait, or a picture could show half of one. */
    private suspend fun draw(page: Int, look: PictureLook, made: File) =
        changes.turns.withLock { withContext(tools.work) { changes.session.draw(PageIndex(page), look, made) } }

    /** Throws if [target], which holds [before], is the document's own file. */
    private fun refuseOwn(target: String, before: FileFingerprint?) {
        if (target == changes.uri || before != null && before == changes.fingerprint) throw OwnFileException()
    }
}
