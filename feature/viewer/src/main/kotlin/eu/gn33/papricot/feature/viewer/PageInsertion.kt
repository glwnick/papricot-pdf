// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentFolders
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.PickedPdf
import eu.gn33.papricot.core.storage.PicturePage
import eu.gn33.papricot.core.storage.PictureWriter
import eu.gn33.papricot.core.storage.SharedFile
import eu.gn33.papricot.core.storage.UnreadablePictureException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * What the changes of a document need of the app: [engine] opens other documents, read through [sources], [files] writes
 * the reader's and has room for those on their way, [pictures] makes pages of pictures, and [folders] makes new files; [work]
 * is for all of that.
 */
internal class DocumentTools(
    val engine: DocumentEngine,
    val sources: DocumentSources,
    val files: DocumentFiles,
    val pictures: PictureWriter,
    val folders: DocumentFolders,
    val work: CoroutineDispatcher,
)

/** What the reader chose to insert. */
internal sealed interface NewPages {
    data object Blank : NewPages

    /** Pages of the PDF [name], which has [count]. */
    data class OfPdf(val name: String, val count: Int) : NewPages

    data class Pictures(val uris: List<Uri>) : NewPages
}

/** How large a new blank page is, turned as the page next to it is. */
internal enum class BlankSize(private val paper: PageSize?) {
    AsNeighbor(null),
    A4(PageSize(width = 595.276f, height = 841.89f)),
    Letter(PageSize(width = 612f, height = 792f)),
    ;

    fun beside(neighbor: PageSize): PageSize = when {
        paper == null -> PageSize(neighbor.width.asSide(), neighbor.height.asSide())
        neighbor.width > neighbor.height -> PageSize(paper.height, paper.width)
        else -> paper
    }

    /** A page read may be larger or smaller than one can be made. */
    private fun Float.asSide() = coerceIn(DocumentEdit.MIN_PAGE_SIDE, DocumentEdit.MAX_PAGE_SIDE)
}

/** Where new pages go, [before] a page or after all of them, and what they are: [pages] of the PDF chosen, or a [blank] one. */
internal data class InsertChoice(val before: Int, val pages: List<Int> = emptyList(), val blank: BlankSize = BlankSize.AsNeighbor)

/** How far inserting pages is. */
internal sealed interface InsertionStep {
    /** A document is being opened, or pages made ready; [canStop] until they are on their way into the document. */
    data class Working(val canStop: Boolean = true) : InsertionStep

    /** The document [name] asks for its password, as in [ViewerUiState.NeedsPassword]. */
    data class Locked(val prompt: ViewerUiState.NeedsPassword) : InsertionStep

    /** The reader is asked where [pages] go. */
    data class Asking(val pages: NewPages) : InsertionStep
}

/** Why no pages came in. */
internal sealed interface InsertionProblem {
    /** The document chosen is no PDF, or damaged. */
    data class Damaged(val name: String) : InsertionProblem

    /** The document chosen cannot be read. */
    data object Unreadable : InsertionProblem

    /** Picture [number], from 1, of those chosen is none, or cannot be read. */
    data class Picture(val number: Int) : InsertionProblem

    /** The document would have more pages than one can. */
    data object TooMany : InsertionProblem

    /** The device has no room for the pages. */
    data object NoSpace : InsertionProblem

    /** The device has no app to pick files with. */
    data object NoPicker : InsertionProblem
}

/**
 * Puts new pages into the document of [changes] (docs/adr/0068-inserting-pages.md): a blank one, those of another PDF, or
 * pictures. It lives as long as the document is open, so the screen may turn meanwhile. Works in [scope] with [tools];
 * [edit] makes the edit.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class PageInsertion(
    private val changes: DocumentChanges,
    private val tools: DocumentTools,
    private val scope: CoroutineScope,
    private val edit: suspend (DocumentEdit) -> EditResult,
) {
    /** What the reader is asked or waits for; null when nothing is being inserted. */
    var step: InsertionStep? by mutableStateOf(null)
        private set

    /** What went wrong, until it is [told]. */
    var problem: InsertionProblem? by mutableStateOf(null)
        private set

    /** The ids of the pages just inserted, until that is [told]. */
    var inserted: List<Int> by mutableStateOf(emptyList())
        private set

    private var chosen: PickedPdf? = null
    private var job: Job? = null

    /** Asks where [pages], a blank one or pictures, go. */
    fun start(pages: NewPages) = begin { step = InsertionStep.Asking(pages) }

    /** Opens the PDF at [uri], asking for its password if it has one, and asks which of its pages go where. */
    fun startPdf(uri: Uri) = begin {
        val pdf = PickedPdf(tools.engine, tools.sources, tools.work).also { chosen = it }
        run {
            pdf.read(uri)
            open(pdf, password = null, attempt = 0)
        }
    }

    /** There was nothing to pick files with. */
    fun noPicker() = begin { problem = InsertionProblem.NoPicker }

    /** Tries [password] on the PDF chosen. It is held only for this call, never stored. */
    fun unlock(password: String) {
        val prompt = (step as? InsertionStep.Locked)?.prompt?.takeIf { !it.checking } ?: return
        val pdf = chosen ?: return
        step = InsertionStep.Locked(prompt.copy(checking = true))
        run { open(pdf, DocumentPassword(password), prompt.attempt + 1) }
    }

    private suspend fun open(pdf: PickedPdf, password: DocumentPassword?, attempt: Int) {
        step = if (pdf.open(password)) {
            InsertionStep.Asking(NewPages.OfPdf(pdf.name, checkNotNull(pdf.session).pageCount))
        } else {
            InsertionStep.Locked(ViewerUiState.NeedsPassword(pdf.name, attempt))
        }
    }

    /** Puts what the reader was asked about where [choice] says; the page there is of the size [beside]. */
    fun insert(choice: InsertChoice, beside: PageSize) {
        val pages = (step as? InsertionStep.Asking)?.pages ?: return
        step = InsertionStep.Working()
        run(writing = true) {
            val count = pages.countIn(choice)
            when {
                changes.pageIds.pageCount + count > DocumentEdit.MAX_PAGES -> problem = InsertionProblem.TooMany
                pages == NewPages.Blank -> putIn(DocumentEdit.InsertBlankPage(choice.before, choice.blank.beside(beside)))
                else -> ReadyPages(tools).use { ready ->
                    ready.write(pages, choice, beside, chosen?.session)
                    putIn(DocumentEdit.InsertPages(checkNotNull(ready.file), count, choice.before))
                }
            }
            finish()
        }
    }

    private suspend fun putIn(pages: DocumentEdit) {
        step = InsertionStep.Working(canStop = false)
        val order = edit(pages).pages?.order ?: return
        val now = changes.pageIds
        // Something else changed them again meanwhile, and which these are is not known any more.
        if (order.pageCount != now.pageCount) return
        inserted = (0 until now.pageCount).filter { order.originOf(PageIndex(it)) == null }.map(now::idOf)
    }

    /** Gives up on what is being inserted, unless it is on its way into the document already. */
    fun cancel() {
        if ((step as? InsertionStep.Working)?.canStop != false) close()
    }

    /** The reader knows of the [problem], or of the pages [inserted]. */
    fun told() {
        problem = null
        inserted = emptyList()
    }

    /** The document closes, or the reader gave up. */
    fun close() {
        val running = job
        val pdf = chosen
        job = null
        chosen = null
        step = null
        // It may be reading the PDF still.
        if (running == null) pdf?.close() else running.invokeOnCompletion { pdf?.close() }
        running?.cancel()
    }

    private fun begin(asking: () -> Unit) {
        if (step != null) return
        told()
        asking()
    }

    private fun finish() {
        step = null
        job = null
        chosen?.close()
        chosen = null
    }

    /** Runs [work], after which the reader is asked something else, or everything is done. */
    private fun run(writing: Boolean = false, work: suspend () -> Unit) {
        if (step == null) step = InsertionStep.Working()
        job = scope.launch {
            val failure = try {
                work()
                null
            } catch (unreadable: UnreadablePictureException) {
                InsertionProblem.Picture(unreadable.index + 1)
            } catch (expected: IOException) {
                if (writing) InsertionProblem.NoSpace else InsertionProblem.Unreadable
            } catch (expected: SecurityException) {
                InsertionProblem.Unreadable
            } catch (expected: EngineException) {
                problemOf(expected)
            }
            // What went wrong once the reader gave up is no news, and something else may be inserted by now.
            ensureActive()
            if (failure != null) {
                finish()
                problem = failure
            }
        }
    }

    /** What the reader is told of [failure]; the viewer itself says that the engine stopped, or that this document is damaged. */
    private fun problemOf(failure: EngineException): InsertionProblem? {
        val ofThisDocument = (step as? InsertionStep.Working)?.canStop == false
        if (failure !is EngineDiedException && !ofThisDocument) return InsertionProblem.Damaged(chosen?.name.orEmpty())
        finish()
        return null
    }
}

/** How many pages these are, chosen as in [choice]. */
private fun NewPages.countIn(choice: InsertChoice): Int = when (this) {
    NewPages.Blank -> 1
    is NewPages.OfPdf -> choice.pages.size
    is NewPages.Pictures -> uris.size
}

/**
 * Pages in a [file] of their own, on their way into a document, made with [tools]. The document and the log of unsaved
 * edits keep it open for as long as they read it, though its name goes.
 */
private class ReadyPages(private val tools: DocumentTools) : AutoCloseable {
    // Kept here rather than returned, as what a cancelled step returns is lost.
    private var written: File? = null
    var file: SharedFile? = null
        private set

    /** Writes the [pages] chosen: those of [other], or pictures as large as fits a page like the one [beside] them. */
    suspend fun write(pages: NewPages, choice: InsertChoice, beside: PageSize, other: DocumentSession?) = withContext(tools.work) {
        val target = tools.files.newSaveFile().also { written = it }
        when (pages) {
            NewPages.Blank -> error("A blank page needs no file")
            is NewPages.Pictures -> tools.pictures.write(pages.uris, target, goesOn = { isActive }) { width, height ->
                PicturePage.fitted(width, height, beside)
            }
            is NewPages.OfPdf -> checkNotNull(other) { "No document to take pages of" }.extractInto(target, choice.pages)
        }
        file = SharedFile(target)
    }

    override fun close() {
        file?.close()
        written?.let(tools.files::remove)
    }
}

/** Writes [pages], from 0, into [target] as a document of their own. Throws as [DocumentSession.extractPages] does. */
internal suspend fun DocumentSession.extractInto(target: File, pages: List<Int>) =
    RandomAccessFile(target, "rw").use { extractPages(pages.map(::PageIndex), FileDescriptorFile(target.name, it.fd, it)) }
