// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.net.Uri
import androidx.core.net.toUri
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.NewDocument
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.PickedPdf
import eu.gn33.papricot.core.storage.PicturePage
import eu.gn33.papricot.core.storage.UnreadablePictureException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** What a file to merge is. */
internal sealed interface MergeContent {
    data object Picture : MergeContent

    /** A PDF of [pageCount] pages; [first] and [last] are the sizes of those, null for one that cannot be read. */
    data class Pdf(val pageCount: Int, val first: PageSize? = null, val last: PageSize? = null) : MergeContent
}

/** One file of those that become a document: at [uri], called [name], opened with [password] if it needs one. */
internal class MergePart(val uri: String, val name: String, val content: MergeContent, val password: DocumentPassword?)

/** The file [name], one of those to merge, cannot be read (any more). */
internal class UnreadableFileException(val name: String, cause: Throwable) : IOException("A file to merge cannot be read", cause)

/**
 * Reads the files a new document is made of and writes it (docs/adr/0070-merging.md), with [tools]. Only one of them is open at a
 * time, so any number takes no more memory than the largest.
 */
internal class MergeWriter(private val tools: FileTools) {
    /**
     * What is at [uri], a PDF or a picture, or [onlyPictures].
     * [askPassword] is asked for the password of a protected PDF, and again for each that is wrong, and gives
     * it back with what is there; null once it gives none. Throws [IOException], [SecurityException] or an
     * [eu.gn33.papricot.core.engine.api.EngineException] for what is none of that, or cannot be read.
     */
    suspend fun look(
        uri: Uri,
        onlyPictures: Boolean,
        askPassword: suspend (attempt: Int) -> DocumentPassword?,
    ): Pair<MergeContent, DocumentPassword?>? {
        if (withContext(tools.work) { tools.pictures.isPicture(uri) }) return MergeContent.Picture to null
        if (onlyPictures) throw IOException("Not a picture")
        return picked().use { pdf ->
            pdf.read(uri)
            var password: DocumentPassword? = null
            var attempt = 0
            while (!pdf.open(password)) password = askPassword(attempt++) ?: return null
            val session = checkNotNull(pdf.session)
            val count = session.pageCount
            val first = session.pageSizes(PageIndex(0), 1).single()
            MergeContent.Pdf(count, first, session.pageSizes(PageIndex(count - 1), 1).single()) to password
        }
    }

    /**
     * Writes a document of all [parts] into [target], each under its name in the outline; [onPart] is told how many are in, on
     * another thread. Throws [UnreadableFileException] for a part that cannot be read (any more), [IOException] if [target]
     * cannot be written, or an [eu.gn33.papricot.core.engine.api.EngineException].
     */
    suspend fun write(parts: List<MergePart>, target: File, onPart: (done: Int) -> Unit) = withContext(tools.work) {
        RandomAccessFile(target, "rw").use { access ->
            tools.engine.create(FileDescriptorFile(target.name, access.fd, access)).use { new ->
                parts.forEachIndexed { index, part ->
                    onPart(index)
                    if (part.content is MergeContent.Pdf) {
                        picked().use { pdf -> new.addPart(part, pdf, part.uri.toUri()) }
                    } else {
                        addPicture(new, part, paperFor(parts.map { it.content }, index))
                    }
                }
                onPart(parts.size)
                new.finish()
            }
        }
    }

    /**
     * Writes a document of a page for each of [parts], all pictures, into [target], laid out by [pageFor]; [onPart] is told as
     * [write] tells it. Throws as that does.
     */
    suspend fun writePictures(parts: List<MergePart>, pageFor: (Int, Int) -> PicturePage, target: File, onPart: (done: Int) -> Unit) =
        withContext(tools.work) {
            val goesOn = { done: Int ->
                onPart(done)
                isActive
            }
            try {
                tools.pictures.write(parts.map { it.uri.toUri() }, target, goesOn, pageFor)
            } catch (e: UnreadablePictureException) {
                throw UnreadableFileException(parts[e.index].name, e)
            }
            onPart(parts.size)
            // As for everything the app writes: nobody gets a file that does not open.
            picked(sourceOf(target)).use { pdf ->
                pdf.read(Uri.EMPTY)
                if (!pdf.open(null) || pdf.session?.pageCount != parts.size) throw DocumentDamagedException(null)
            }
        }

    /** Reads the app's own [file], whatever address is asked for. */
    private fun sourceOf(file: File) = DocumentSources { RandomAccessFile(file, "r").let { FileDescriptorSource(file.name, it.fd, it) } }

    private fun picked(sources: DocumentSources = tools.sources) = PickedPdf(tools.engine, sources, tools.work)

    /** Adds [part], which is what [pdf] finds at [uri]. */
    private suspend fun NewDocument.addPart(part: MergePart, pdf: PickedPdf, uri: Uri) {
        reading(part) {
            pdf.read(uri)
            if (!pdf.open(part.password)) throw IOException("The password changed")
        }
        try {
            add(checkNotNull(pdf.session), titleOf(part.name))
        } catch (e: DocumentDamagedException) {
            throw UnreadableFileException(part.name, e)
        }
    }

    /** Adds the picture [part] as a page like [paper]. */
    private suspend fun addPicture(new: NewDocument, part: MergePart, paper: PageSize) = withContext(tools.work) {
        val page = tools.files.newSaveFile()
        try {
            reading(part) {
                tools.pictures.write(listOf(part.uri.toUri()), page, goesOn = { isActive }) { width, height ->
                    PicturePage.fitted(width, height, paper)
                }
            }
            picked(sourceOf(page)).use { pdf -> new.addPart(part, pdf, Uri.EMPTY) }
        } finally {
            tools.files.remove(page)
        }
    }

    private inline fun reading(part: MergePart, block: () -> Unit) = try {
        block()
    } catch (e: IOException) {
        throw UnreadableFileException(part.name, e)
    } catch (e: SecurityException) {
        throw UnreadableFileException(part.name, e)
    } catch (e: DocumentDamagedException) {
        throw UnreadableFileException(part.name, e)
    }
}

/** What a file called [name] is called in the outline: that without its ending. */
internal fun titleOf(name: String): String = name.substringBeforeLast('.').ifBlank { name }

/** The page for the picture at [index] of [contents]: like the last one before it, else the first one after it, else [localPaper]. */
internal fun paperFor(contents: List<MergeContent>, index: Int, localPaper: () -> PageSize = ::localPaper): PageSize {
    val before = contents.subList(0, index).asReversed().firstNotNullOfOrNull { (it as? MergeContent.Pdf)?.last }
    val beside = before ?: contents.subList(index, contents.size).firstNotNullOfOrNull { (it as? MergeContent.Pdf)?.first }
    return beside?.let { PageSize(it.width.asSide(), it.height.asSide()) } ?: localPaper()
}

/** A page read may be larger or smaller than one can be made. */
private fun Float.asSide() = coerceIn(DocumentEdit.MIN_PAGE_SIDE, DocumentEdit.MAX_PAGE_SIDE)
