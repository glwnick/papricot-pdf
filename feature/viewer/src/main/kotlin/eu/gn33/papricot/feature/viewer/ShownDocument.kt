// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import eu.gn33.papricot.feature.viewer.canvas.DocumentFields
import eu.gn33.papricot.feature.viewer.canvas.DocumentNotes
import eu.gn33.papricot.feature.viewer.canvas.PageLinksSource
import eu.gn33.papricot.feature.viewer.canvas.PageMarks
import eu.gn33.papricot.feature.viewer.canvas.PagePicturesSource
import eu.gn33.papricot.feature.viewer.canvas.PagePreviews
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import eu.gn33.papricot.feature.viewer.canvas.PageTextSource
import eu.gn33.papricot.feature.viewer.canvas.SessionLinks
import eu.gn33.papricot.feature.viewer.canvas.SessionPictures
import eu.gn33.papricot.feature.viewer.canvas.SessionTexts
import eu.gn33.papricot.feature.viewer.canvas.TextBlocks
import eu.gn33.papricot.feature.viewer.canvas.TextBlocksSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/**
 * An open document as the canvas sees it. [pageSizes] has an entry for every page from the start: pages whose size has
 * not been read yet (beyond the first 64, until the first view is drawn) count as the size of the last page read, and
 * pages too damaged to be loaded as the size of the page before them. [pageLabels] are page numbers until the
 * document's own labels are read, right after the first view is drawn. It opens at [openedAt]; from then on [place] is
 * where the reader is. Its [file] is what the properties sheet shows (ADR 0027), the edits made to the document and
 * how they are saved (docs/adr/0036-saving.md).
 */
@Stable
class ShownDocument internal constructor(
    val file: ShownFile,
    val renderer: PageRenderer<ImageBitmap>,
    val previews: PagePreviews<ImageBitmap>,
    pageSizes: List<PageSize>,
    internal val contents: DocumentContents,
    openedAt: ReadingPlace = ReadingPlace.START,
) {
    /** What the properties sheet shows; a save changes the file's size, a saved copy its name too. */
    val properties: DocumentProperties get() = file.properties

    internal val changes: DocumentChanges get() = file.changes

    val pageCount: Int get() = pageSizes.size

    /** The name of the document's file. */
    val name: String get() = properties.name

    /** Whether the document has fields to fill in: not once its form was flattened (docs/adr/0054-reset-flatten-xfa.md). */
    internal val hasForm: Boolean get() = properties.info.fillableWidgetCount > 0 && !changes.editState.formFlattened

    /** Whether the document has fields to fill in or sign. */
    internal val hasFields: Boolean get() = hasForm || properties.info.signableWidgetCount > 0

    /** New pages on their way into the document. */
    internal val insertion: PageInsertion get() = file.insertion

    internal val livePlace = LivePlace(openedAt)

    /** The picture picked to stamp with, kept while the document is open, in memory only. */
    internal val pickedStamp = PickedStampPicture()

    /** Where the reader is, now or when the document was last on screen. */
    val place: ReadingPlace get() = livePlace.now

    /**
     * Where that is in the reader's file, which may not have the pages as they are here yet: on a page it does not have, the
     * start of the one before.
     */
    internal val filedPlace: ReadingPlace
        get() {
            val place = place
            val page = changes.pageIds.inFile(place.anchor.page)
            val nearest = changes.pageIds.nearestInFile(place.anchor.page)
            return place.copy(anchor = if (page == null) CameraAnchor(nearest, 0.0) else place.anchor.copy(page = page))
        }

    var pageSizes: List<PageSize> by mutableStateOf(pageSizes)
        internal set

    /** Told as pages move ([FollowPages]). */
    internal val followers = mutableListOf<PagesFollower>()

    var pageLabels: PageLabels by mutableStateOf(PageLabels.numbers(pageCount))
        internal set

    /**
     * The page sizes read from the document so far, unlike the estimates in [pageSizes]: null for a page not read yet,
     * or too damaged to be loaded. For telling the reader a page's size (ADR 0027), never for laying pages out.
     */
    var readSizes: List<PageSize?> by mutableStateOf(List(pageCount) { null })
        internal set

    /**
     * The pages moved as [pages] says, and are of the sizes [sizes] knows now: everything kept by a page's number follows
     * (docs/adr/0065-following-pages.md). The labels are numbers until they are read again.
     */
    internal fun pagesMoved(pages: MovedPages, sizes: PageSizeReader) {
        // First where the reader is, which the screen says by the layout it still has.
        livePlace.pagesMoved(pages)
        pageSizes = sizes.estimated()
        readSizes = sizes.known()
        pageLabels = PageLabels.numbers(pageCount)
        contents.pagesMoved(pages)
        for (follower in followers.toList()) follower.pagesMoved(pages)
    }

    /** Whether the reader still has to be told that the file is damaged and was repaired to open it ([RepairNotice]). */
    var repairUntold: Boolean by mutableStateOf(false)
        internal set

    /** Whether the reader still has to be told what came of checking the document's signatures ([SignatureNotice]). */
    var signaturesUntold: Boolean by mutableStateOf(false)
        internal set

    /** What the reader still has to be told of how the document came to be, or null ([ReopenedNotice]). */
    internal var newsUntold: News? by mutableStateOf(null)
        internal set

    /** Whether the reader still has to be told that the file was only lent to the app ([LentNotice]). */
    var lentUntold: Boolean by mutableStateOf(false)
        internal set

    /** Whether the reader still has to be told that the document has a form to fill in, or one not shown ([FormNotice]). */
    var formUntold: Boolean by mutableStateOf(false)
        internal set
}

/**
 * What is read of a document only when the reader asks for it: its table of contents, a search, the lists of its
 * annotations, of its marks for redaction and of its form's fields; and its signatures, which are checked as it opens.
 */
internal class AskedContents(
    val outline: DocumentOutline,
    val search: DocumentSearch,
    val annotations: DocumentAnnotationList,
    val redactions: MarkedForRedaction,
    val fieldList: DocumentFieldList,
    val signatures: DocumentSignatures,
)

/** The marks for redaction the document has, as a [list], and what [finder] finds to mark (docs/adr/0080-redaction.md). */
internal class MarkedForRedaction(val list: DocumentAnnotationList, val finder: RedactionFinder) {
    /** The mark the reader went to. */
    val marks: PageMarks get() = list.marks
}

/**
 * What the viewer reads of a document besides its pages' images, each when it is first needed, from [session] in
 * [scope] ([work] for reading text), and how it prints it.
 */
internal class DocumentContents(
    private val session: DocumentSession,
    private val scope: CoroutineScope,
    private val work: CoroutineDispatcher,
    asked: AskedContents,
    val prints: DocumentPrints,
    private val versions: PageVersions,
) {
    val outline: DocumentOutline = asked.outline
    val search: DocumentSearch = asked.search
    val annotations: DocumentAnnotationList = asked.annotations
    val redactions: MarkedForRedaction = asked.redactions
    val fieldList: DocumentFieldList = asked.fieldList
    val signatures: DocumentSignatures = asked.signatures

    /** What the document says of itself, as it was read last. */
    var details: DocumentMetadata by mutableStateOf(session.info.metadata)
        private set

    /** Reads what the document says of itself now; what was read last if that is no longer possible. */
    suspend fun readDetails(): DocumentMetadata {
        try {
            details = session.metadata()
        } catch (expected: EngineException) {
            // The viewer says so: the engine stopped.
        }
        return details
    }

    /** What the document holds besides what its pages show; null if it can no longer be read. */
    suspend fun readHiddenData(): Map<HiddenData, Int>? = try {
        session.hiddenData()
    } catch (expected: EngineException) {
        // If the engine stopped, the viewer says so.
        null
    }

    /** How many marks for redaction there are, and what they are on; null if that can no longer be read. */
    suspend fun readPendingRedactions(): PendingRedactions? = try {
        session.pendingRedactions(withTitles = true)
    } catch (expected: EngineException) {
        // If the engine stopped, the viewer says so.
        null
    }

    /** What was read of the pages, by number: started anew once they move. */
    private var pages by mutableStateOf(PageContents(session, scope, work, versions))

    val textBlocks: TextBlocksSource get() = pages.textBlocks
    val links: PageLinksSource get() = pages.links
    val texts: PageTextSource get() = pages.texts
    val pictures: PagePicturesSource get() = pages.pictures
    val notes: DocumentNotes get() = pages.notes
    val fields: DocumentFields get() = pages.fields
    val formPages: FormPages get() = pages.formPages

    /** The pages moved, or what they say changed: what was read of them is let go, and searched for again. */
    fun pagesMoved(moved: MovedPages) {
        pages = PageContents(session, scope, work, versions)
        search.pagesMoved(moved)
        redactions.finder.forget()
        redactions.list.forgetPages()
        annotations.forgetPages()
        fieldList.forgetPages()
    }
}

/** What the viewer reads of each page, by its number, for as long as no page moves. */
private class PageContents(session: DocumentSession, scope: CoroutineScope, work: CoroutineDispatcher, versions: PageVersions) {
    val textBlocks: TextBlocksSource = TextBlocks(session, scope)
    val links: PageLinksSource = SessionLinks(session)
    val texts: PageTextSource = SessionTexts(session, scope, work)
    val pictures: PagePicturesSource = SessionPictures(session, scope)
    val notes: DocumentNotes = DocumentNotes(session)
    val fields: DocumentFields = DocumentFields(session)

    /** The form's fields in the order a reader goes through them, as the [versions] of their pages are. */
    val formPages: FormPages = FormPages(session.pageCount, session.info.run { fillableWidgetCount + signableWidgetCount }) { page ->
        fields.on(page, versions.of(page))
    }
}
