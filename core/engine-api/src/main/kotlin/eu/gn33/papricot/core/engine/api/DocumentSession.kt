// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout

/**
 * One open document.
 *
 * Every function may be called from any coroutine, also concurrently; the implementation serializes access to the
 * document as the engine requires.
 * Every suspending function is cancellable.
 *
 * Errors:
 * - A page outside `0 until pageCount`, or an invalid argument, throws [IllegalArgumentException].
 * - Any call after [close] throws [IllegalStateException].
 * - [DocumentDamagedException] when the content needed for the call is broken, or went with an edit made while the call was
 *   on its way, such as the page it reads.
 * - [EngineDiedException] when the engine process stopped; the session is unusable and the document must be reopened.
 *
 * How a session reads annotations and edits the document is [DocumentEditing]; how it reads its form, [DocumentForms];
 * how it saves it, [DocumentSaving]; how it signs it, [DocumentSigning]; what it says of the signatures it has,
 * [DocumentSignatureReading].
 */
interface DocumentSession :
    DocumentEditing,
    DocumentForms,
    DocumentSaving,
    DocumentSigning,
    DocumentSignatureReading,
    AutoCloseable {
    /** Read when the document was opened; available without suspending. */
    val info: DocumentInfo

    /** How many pages the document has now: as many as when it was opened, until an edit adds or deletes some. */
    val pageCount: Int

    /** Size of [page] as displayed (rotation and crop box applied), in points. */
    suspend fun pageSize(page: PageIndex): PageSize

    /**
     * Sizes of [count] pages starting at [first], each as [pageSize] reports it, or null for a page so damaged that it
     * cannot be loaded (where [pageSize] throws [DocumentDamagedException]).
     * Lets a viewer lay out a whole document in a few calls; [count] is 1 to [MAX_PAGE_SIZES].
     */
    suspend fun pageSizes(first: PageIndex, count: Int): List<PageSize?>

    /**
     * Renders the region of a page described by [request].
     * The caller must close the result when it has copied the pixels.
     */
    suspend fun render(request: RenderRequest): RenderedPixels

    /** Plain text of [page] in reading order, with lines separated by `\n`. */
    suspend fun text(page: PageIndex): String

    /**
     * The areas of [page] of one [kind], such as its text blocks, in points from the page's top left; the first
     * [PageAreaKind.max] if there are more.
     */
    suspend fun areas(page: PageIndex, kind: PageAreaKind): List<Rect>

    /**
     * The text of [page] with the place of each character, column by column, for selecting it; the first
     * [TextLayout.MAX_LENGTH] characters if there are more.
     */
    suspend fun textLayout(page: PageIndex): TextLayout

    /** Every occurrence of [query] on [page], in reading order; the first [SearchHit.MAX_ON_PAGE] if there are more. */
    suspend fun search(page: PageIndex, query: SearchQuery): List<SearchHit>

    /** Links on [page] that lead somewhere, in the order the file lists them: where two overlap, the later one is on top. */
    suspend fun links(page: PageIndex): List<Link>

    /** The document outline; empty if the document has none. */
    suspend fun outline(): List<OutlineItem>

    /**
     * The labels the document gives its pages, such as "iv" or "A-3"; page numbers ([PageLabels.numbers]) where it
     * gives none. Labels the engine cannot read are left out, never reported as damage: pages are still numbered.
     */
    suspend fun pageLabels(): PageLabels

    /** Releases the document. Idempotent, never blocks, never throws. */
    override fun close()

    companion object {
        /** Most page sizes one [pageSizes] call returns. */
        const val MAX_PAGE_SIZES: Int = 1024

        /** Throws [IllegalArgumentException] unless [pages] can be extracted from a document of [pageCount]. */
        fun requireExtractable(pages: List<PageIndex>, pageCount: Int) {
            require(pages.size in 1..DocumentEdit.MAX_PAGES) { "1 to ${DocumentEdit.MAX_PAGES} pages are extracted: ${pages.size}" }
            require(pages.toSet().size == pages.size) { "A page is extracted once" }
            require(pages.all { it.value < pageCount }) { "A page outside the document ($pageCount pages)" }
        }

        /** Throws [IllegalArgumentException] unless [first] and [count] describe pages of a document with [pageCount] pages. */
        fun requirePageRange(first: PageIndex, count: Int, pageCount: Int) {
            require(count in 1..MAX_PAGE_SIZES) { "Count must be in 1..$MAX_PAGE_SIZES: $count" }
            require(first.value.toLong() + count <= pageCount) { "Pages $first + $count are outside the document ($pageCount pages)" }
        }
    }
}

/** Base class of the failures an engine reports while a session is open. */
sealed class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The engine process stopped, or there is no memory left to share with it. The session is unusable; open the document again. */
class EngineDiedException(cause: Throwable? = null) : EngineException("The document engine stopped", cause)

/** The content needed for a call is broken, for example a page whose content stream cannot be parsed. */
class DocumentDamagedException(val page: PageIndex?, cause: Throwable? = null) :
    EngineException(if (page == null) "The document is damaged" else "Page ${page.number} is damaged", cause)
