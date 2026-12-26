// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ComponentCallbacks2
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.XfaForm
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.signing.SignatureChecks
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.feature.viewer.canvas.DocumentFields
import eu.gn33.papricot.feature.viewer.canvas.DocumentNotes
import eu.gn33.papricot.feature.viewer.canvas.ImageFactory
import eu.gn33.papricot.feature.viewer.canvas.PageLinksSource
import eu.gn33.papricot.feature.viewer.canvas.PagePicturesSource
import eu.gn33.papricot.feature.viewer.canvas.PagePreviews
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import eu.gn33.papricot.feature.viewer.canvas.PageTextSource
import eu.gn33.papricot.feature.viewer.canvas.SessionLinks
import eu.gn33.papricot.feature.viewer.canvas.SessionPictures
import eu.gn33.papricot.feature.viewer.canvas.SessionTexts
import eu.gn33.papricot.feature.viewer.canvas.TextBlocks
import eu.gn33.papricot.feature.viewer.canvas.TextBlocksSource
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What the viewer shows. */
sealed interface ViewerUiState {
    /** Nothing open yet. */
    data object Empty : ViewerUiState

    data object Opening : ViewerUiState

    /**
     * The document is encrypted. [attempt] counts wrong passwords so far (a new prompt starts empty);
     * [checking] is true while a password is being tried.
     */
    data class NeedsPassword(val name: String, val attempt: Int = 0, val checking: Boolean = false) : ViewerUiState {
        val wrongPassword: Boolean get() = attempt > 0
    }

    /** The [document], and the [bookmarks] the history keeps of it (ADR 0026). */
    data class Showing(val document: ShownDocument, val bookmarks: DocumentBookmarks) : ViewerUiState

    data class Failed(val reason: Reason) : ViewerUiState {
        enum class Reason { Unreadable, ReadError, EngineStopped }
    }
}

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

    val pageCount: Int = pageSizes.size

    /** The name of the document's file. */
    val name: String get() = properties.name

    /** Whether the document has fields to fill in: not once its form was flattened (docs/adr/0054-reset-flatten-xfa.md). */
    internal val hasForm: Boolean get() = properties.info.fillableWidgetCount > 0 && !changes.editState.formFlattened

    /** Whether the document has fields to fill in or sign. */
    internal val hasFields: Boolean get() = hasForm || properties.info.signableWidgetCount > 0

    internal val livePlace = LivePlace(openedAt)

    /** The picture picked to stamp with, kept while the document is open, in memory only. */
    internal val pickedStamp = PickedStampPicture()

    /** Where the reader is, now or when the document was last on screen. */
    val place: ReadingPlace get() = livePlace.now

    var pageSizes: List<PageSize> by mutableStateOf(pageSizes)
        internal set

    var pageLabels: PageLabels by mutableStateOf(PageLabels.numbers(pageCount))
        internal set

    /**
     * The page sizes read from the document so far, unlike the estimates in [pageSizes]: null for a page not read yet,
     * or too damaged to be loaded. For telling the reader a page's size (ADR 0027), never for laying pages out.
     */
    var readSizes: List<PageSize?> by mutableStateOf(List(pageCount) { null })
        internal set

    /** Whether the reader still has to be told that the file is damaged and was repaired to open it ([RepairNotice]). */
    var repairUntold: Boolean by mutableStateOf(false)
        internal set

    /** Whether the reader still has to be told what came of checking the document's signatures ([SignatureNotice]). */
    var signaturesUntold: Boolean by mutableStateOf(false)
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
 * annotations and of its form's fields; and its signatures, which are checked as it opens.
 */
internal class AskedContents(
    val outline: DocumentOutline,
    val search: DocumentSearch,
    val annotations: DocumentAnnotationList,
    val fieldList: DocumentFieldList,
    val signatures: DocumentSignatures,
)

/**
 * What the viewer reads of a document besides its pages' images, each when it is first needed, from [session] in
 * [scope] ([work] for reading text), and how it prints it.
 */
internal class DocumentContents(
    session: DocumentSession,
    scope: CoroutineScope,
    work: CoroutineDispatcher,
    asked: AskedContents,
    val print: DocumentPrint,
    versions: PageVersions,
) {
    val outline: DocumentOutline = asked.outline
    val search: DocumentSearch = asked.search
    val annotations: DocumentAnnotationList = asked.annotations
    val fieldList: DocumentFieldList = asked.fieldList
    val signatures: DocumentSignatures = asked.signatures

    val textBlocks: TextBlocksSource = TextBlocks(session, scope)
    val links: PageLinksSource = SessionLinks(session)
    val texts: PageTextSource = SessionTexts(session, scope, work)
    val pictures: PagePicturesSource = SessionPictures(session, scope)
    val notes: DocumentNotes = DocumentNotes(session)
    val fields: DocumentFields = DocumentFields(session)

    /** The form's fields in the order a reader goes through them, as the [versions] of their pages are. */
    val formPages: FormPages =
        FormPages(
            session.info.pageCount,
            session.info.run { fillableWidgetCount + signableWidgetCount }
        ) { page -> fields.on(page, versions.of(page)) }
}

/**
 * Runs [then], which leaves the shown document (back, another document), at once if the reader's file has every change,
 * otherwise once the reader saved or discarded them (docs/adr/0036-saving.md); not at all if they keep editing.
 */
fun ViewerViewModel.leave(then: () -> Unit) {
    val changes = (state.value as? ViewerUiState.Showing)?.document?.changes
    if (changes == null) then() else changes.leave(then)
}

/** Whether the screen shows its final content, rather than work in progress (opening, or rendering the pages on screen). */
val ViewerUiState.isComplete: Boolean
    get() = when (this) {
        ViewerUiState.Opening -> false
        is ViewerUiState.Showing -> document.renderer.isViewComplete
        else -> true
    }

/** The shown document on its way to be signed digitally, once the reader chose to (docs/adr/0061-signing-flow.md). */
val ViewerUiState.toSign: DocumentToSign? get() = (this as? ViewerUiState.Showing)?.document?.file?.signing

/** Opens one document; one with a [uri] goes on the recent documents and opens again where the reader left it. */
fun interface DocumentRequest {
    val uri: String? get() = null

    suspend fun open(): DocumentSource
}

/**
 * Opens documents and keeps the open one: its session, its page sizes and its [PageRenderer], whose images survive
 * configuration changes. Its [runtime] bounds the rendered images it keeps.
 *
 * Opening (reading the file, opening it in the engine, reading the first page sizes) runs on the [runtime]'s work
 * dispatcher, never waiting for the main thread, which is busy drawing the first frame when the app starts with a
 * document (docs/adr/0010-startup.md); only showing the result happens on the main thread.
 */
@HiltViewModel
class ViewerViewModel internal constructor(
    private val engine: DocumentEngine,
    private val sources: DocumentSources,
    private val files: DocumentFiles,
    private val history: DocumentHistory,
    private val images: ImageFactory<ImageBitmap>,
    private val runtime: ViewerRuntime,
) : ViewModel() {
    @Inject
    constructor(
        engine: DocumentEngine,
        sources: DocumentSources,
        files: DocumentFiles,
        history: DocumentHistory,
        images: ImageFactory<ImageBitmap>,
        settings: ViewerSettings,
    ) : this(engine, sources, files, history, images, ViewerRuntime.app(settings))

    private val imageDispatcher = runtime.imageDispatcher
    private val workDispatcher = runtime.workDispatcher
    private val trace = runtime.trace

    private val mutableState = MutableStateFlow<ViewerUiState>(ViewerUiState.Empty)
    val state: StateFlow<ViewerUiState> = mutableState.asStateFlow()

    private val opener = DocumentOpener(engine, trace)
    private val places = PlaceMemory(history)
    private val openHistory = OpenHistory(history, runtime.thumbnails, workDispatcher, imageDispatcher)

    private val editTerms = EditTerms(history.unsavedEdits, runtime.settings.formScripts)

    /** Whether the open document needed a password: its content then stays out of the history (no thumbnail). */
    private var passwordGiven = false
    private var lastRequest: DocumentRequest? = null

    /** Whether the app has left the screen. */
    private var hidden = false
    private var resources: OpenResources? = null
    private var renderer: PageRenderer<ImageBitmap>? = null
    private var previews: PagePreviews<ImageBitmap>? = null
    private var search: DocumentSearch? = null
    private var bookmarks: DocumentBookmarks? = null
    private var file: ShownFile? = null
    private var documentJob: Job? = null

    /** Where the document being opened will show. */
    private var openingPlace: Deferred<ReadingPlace> = CompletableDeferred(ReadingPlace.START)

    /** Where the reader was when the document failed, for trying again. */
    private var placeAtFailure: ReadingPlace? = null

    /** The copies the document shown was saved into. */
    val copies: SavedCopies = SavedCopies()

    /**
     * Shows the document at [uri]: opens it, unless it is the document already open (the viewer screen asks again
     * after it was recreated). Once it shows, it is on the recent documents.
     */
    fun show(uri: Uri) {
        if (uri.toString() != lastRequest?.uri) open(UriRequest(uri, sources))
    }

    /**
     * Closes the document at [uri] when the user has left it, so it holds no memory meanwhile; does nothing if another
     * document is shown by now.
     */
    fun close(uri: Uri) {
        if (uri.toString() != lastRequest?.uri) return
        closeDocument()
        mutableState.value = ViewerUiState.Empty
    }

    /**
     * Opens the signed version of the document shown, where the reader is in it: [copy], or its own file if null. Returns
     * where that is, or null if there is no document any more.
     */
    fun showSigned(copy: Uri?): Uri? {
        val uri = copy ?: lastRequest?.uri?.toUri() ?: return null
        val place = (mutableState.value as? ViewerUiState.Showing)?.document?.place
        val request = UriRequest(uri, sources)
        lastRequest = request
        placeAtFailure = place
        open(request)
        return uri
    }

    /** Opens a document where the reader left it. */
    fun open(request: DocumentRequest) {
        // Trying again after a failure returns to the place even of a document the history does not know.
        val failedAt = placeAtFailure.takeIf { request === lastRequest }
        closeDocument()
        lastRequest = request
        placeAtFailure = failedAt
        passwordGiven = false
        mutableState.value = ViewerUiState.Opening
        val opening = OpenResources().also { resources = it }
        // Read while the document opens, which takes longer, so it costs no time.
        val place = viewModelScope.async(workDispatcher) { failedAt ?: places.of(request.uri) }
        openingPlace = place
        documentJob = viewModelScope.launch {
            apply(withContext(workDispatcher) { opener.readAndOpen(opening, request, place) })
        }
    }

    /** Tries [password] on the document waiting for one. It is held only for this call, never stored. */
    fun submitPassword(password: String) {
        val opening = resources ?: return
        val opened = opening.source ?: return
        val prompt = mutableState.value as? ViewerUiState.NeedsPassword ?: return
        if (prompt.checking) return
        // The prompt stays on screen while the password is tried, so a quick check does not flash another screen.
        mutableState.value = prompt.copy(checking = true)
        passwordGiven = true
        val place = openingPlace
        documentJob = viewModelScope.launch {
            apply(withContext(workDispatcher) { opener.openInEngine(opening, opened, DocumentPassword(password), place) })
        }
    }

    /** Gives up on the document waiting for a password. */
    fun cancelPassword() {
        closeDocument()
        mutableState.value = ViewerUiState.Empty
    }

    /** Opens the last document again, after a failure, where the reader was. */
    fun retry() {
        lastRequest?.let(::open)
    }

    /**
     * The viewer came on screen (again), or left it. Android may stop a hidden app any time, so the history is told where
     * the reader is.
     */
    fun onShownChange(shown: Boolean) {
        hidden = !shown
        if (shown) renderer?.resume() else keepPlace()
    }

    private fun keepPlace() {
        val document = (mutableState.value as? ViewerUiState.Showing)?.document ?: return
        lastRequest?.uri?.let { places.keep(it, document.place) }
    }

    /**
     * Gives memory back when the system asks ([ComponentCallbacks2] levels): everything rendered once the app is in
     * the background, everything but the pages on screen before that. While the app is hidden, nothing is rendered
     * again until it is shown ([onShownChange]).
     */
    fun onTrimMemory(level: Int) {
        val background = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        renderer?.trimMemory(everything = background, pause = hidden)
        previews?.clear()
    }

    override fun onCleared() = closeDocument()

    /** On the main thread: shows what opening came to. */
    private suspend fun apply(outcome: OpenOutcome) {
        when (outcome) {
            is OpenOutcome.Ready -> show(outcome)
            is OpenOutcome.NeedsPassword -> {
                val attempts = (mutableState.value as? ViewerUiState.NeedsPassword)?.attempt ?: 0
                mutableState.value = ViewerUiState.NeedsPassword(outcome.name, attempt = if (outcome.wrongPassword) attempts + 1 else 0)
            }
            is OpenOutcome.Failed -> fail(outcome.reason)
            OpenOutcome.Abandoned -> Unit
        }
    }

    /**
     * Shows the document; once its first view is drawn, reads its page labels and the sizes of the rest of the pages
     * (those sooner if the reader goes on to them before), so a long document does not delay its first view.
     */
    private suspend fun show(ready: OpenOutcome.Ready) {
        val session = ready.session
        try {
            val onEngineDied = { fail(ViewerUiState.Failed.Reason.EngineStopped) }
            val renderer = PageRenderer(session, images, viewModelScope, runtime.settings.imageBudgetBytes, imageDispatcher, onEngineDied)
            this.renderer = renderer
            val previews = PagePreviews(session, images, viewModelScope, imageDispatcher).also { this.previews = it }
            val sizes = PageSizeReader(session, renderer, ready.firstSizes)
            // A document closed meanwhile has nothing left to fail.
            val onDiedReading = { if (this.renderer === renderer) onEngineDied() }
            val search = DocumentSearch(session, viewModelScope, renderer::awaitView, onDiedReading).also { this.search = it }
            val bookmarks = DocumentBookmarks(lastRequest?.uri, history, viewModelScope, workDispatcher).also { this.bookmarks = it }
            val redraw = { result: EditResult -> renderer.redrawTraced(result, viewModelScope) }
            val changes = DocumentChanges(session, redraw, files, lastRequest?.uri, workDispatcher, editTerms)
            val outline = DocumentOutline(session, workDispatcher, { changes.outlineVersion }, onDiedReading)
            val properties = DocumentProperties(ready.name, ready.fileSize, session.info)
            val file = ShownFile(properties, changes, viewModelScope, files, onEngineDied) { copy, name ->
                // The copy is the shown document now, on the recent documents under its own name.
                copies.saved(lastRequest?.uri, copy)
                lastRequest = UriRequest(copy.toUri(), sources)
                (mutableState.value as? ViewerUiState.Showing)?.document?.lentUntold = false
                openHistory.record(copy, name, session, thumbnail = !passwordGiven)
                (mutableState.value as? ViewerUiState.Showing)?.let { places.keep(copy, it.document.place) }
            }.also { this.file = it }
            val print = printOf(ready.name, session, resources, changes)
            val annotations = DocumentAnnotationList(session, viewModelScope, renderer::awaitView, changes.pageVersions, onDiedReading)
            val fieldList = DocumentFieldList(session, viewModelScope, renderer::awaitView, changes.pageVersions, onDiedReading)
            val signatures = DocumentSignatures(changes, viewModelScope, runtime.settings.signatures, renderer::awaitView, onDiedReading)
            val asked = AskedContents(outline, search, annotations, fieldList, signatures)
            val contents = DocumentContents(session, viewModelScope, workDispatcher, asked, print, changes.pageVersions)
            val document = ShownDocument(file, renderer, previews, sizes.estimated(), contents, ready.place)
            document.haveYetToTell(session.info)
            document.readSizes = sizes.known()
            places.has(ready.place)
            mutableState.value = ViewerUiState.Showing(document, bookmarks)
            coroutineScope {
                launch { trace.section(TRACE_FIRST_VIEW) { renderer.awaitFirstView() } }
                launch {
                    renderer.awaitSizesWanted()
                    sizes.readRest {
                        document.pageSizes = it
                        document.readSizes = sizes.known()
                    }
                }
                renderer.awaitFirstView()
                // Recorded once the reader sees the document, so it never competes with the first page.
                lastRequest?.uri?.let { uri ->
                    launch {
                        openHistory.recordOpen(uri, document, ready, places, thumbnail = !passwordGiven)
                        val lent = openHistory.isLent(uri)
                        // Unless the reader saved a copy meanwhile, which is the document now.
                        if (lastRequest?.uri == uri) document.lentUntold = lent
                        places.keepSettled(uri, document)
                    }
                }
                document.pageLabels = session.pageLabelsOrNumbers()
            }
        } catch (expected: DocumentDamagedException) {
            fail(ViewerUiState.Failed.Reason.Unreadable)
        } catch (expected: EngineDiedException) {
            fail(ViewerUiState.Failed.Reason.EngineStopped)
        }
    }

    private fun fail(reason: ViewerUiState.Failed.Reason) {
        val place = (mutableState.value as? ViewerUiState.Showing)?.document?.place
        closeDocument(keepRequest = true)
        if (place != null) placeAtFailure = place
        mutableState.value = ViewerUiState.Failed(reason)
    }

    /**
     * Cancels work on the current document and releases it. Also called from inside that work (through [fail]);
     * cancelling the calling coroutine is harmless there, because nothing suspends after it. Internal so JVM tests can
     * do what [onCleared] does without Android.
     */
    internal fun closeDocument(keepRequest: Boolean = false) {
        keepPlace()
        documentJob?.cancel()
        documentJob = null
        // The search and renders stop before the session closes under them.
        search?.stop()
        search = null
        bookmarks?.close()
        bookmarks = null
        renderer?.close()
        renderer = null
        previews?.close()
        previews = null
        file?.close()
        file = null
        resources?.close()
        resources = null
        if (!keepRequest) {
            copies.clear()
            lastRequest = null
            placeAtFailure = null
        }
    }

    internal companion object {
        /** Trace sections of opening a document (docs/adr/0010-startup.md). */
        const val TRACE_FIRST_VIEW = "Papricot.firstView"
    }
}

/** What the reader is told once of a document with this [info]: that it was repaired, what its signatures are, and that it is a form. */
private fun ShownDocument.haveYetToTell(info: DocumentInfo) {
    repairUntold = info.repaired
    signaturesUntold = contents.signatures.hasAny
    contents.signatures.start()
    formUntold = info.fillableWidgetCount > 0 || info.xfa == XfaForm.Dynamic
}

/** The document's page labels; page numbers if they cannot be read, since they are only a convenience. */
private suspend fun DocumentSession.pageLabelsOrNumbers(): PageLabels = try {
    pageLabels()
} catch (expected: DocumentDamagedException) {
    PageLabels.numbers(info.pageCount)
}

/**
 * How the viewer runs: [imageDispatcher] turns rendered pixels into images, [workDispatcher] opens documents, [trace]
 * names the steps in system traces, [thumbnails] encodes the recent documents' thumbnails, and [settings] is what the
 * app gives it. JVM tests run everything on their test dispatcher, trace nothing and encode without Android.
 */
internal class ViewerRuntime(
    val imageDispatcher: CoroutineDispatcher,
    val workDispatcher: CoroutineDispatcher,
    val trace: TraceSections,
    val thumbnails: ThumbnailEncoder,
    val settings: ViewerSettings,
) {
    companion object {
        fun app(settings: ViewerSettings) = ViewerRuntime(Dispatchers.Default, Dispatchers.IO, OpenTrace, ThumbnailEncoder.Jpeg, settings)
    }
}

/** A document opened by its URI: picked, tapped on home, or sent by another app. */
private class UriRequest(private val document: Uri, private val sources: DocumentSources) : DocumentRequest {
    override val uri: String = document.toString()

    override suspend fun open(): DocumentSource = sources.open(document)
}

/**
 * What the app gives the viewer: [imageBudgetBytes] bounds the rendered images it keeps (`PLAN.md` section 7: about 40% of
 * the app's memory class), [formScripts] is whether the scripts of forms run (docs/adr/0053-form-scripts.md), and
 * [signatures] checks signatures (docs/adr/0062-signature-validation.md), of which nothing is said without it.
 */
class ViewerSettings(
    val imageBudgetBytes: Long,
    val formScripts: Flow<Boolean> = flowOf(true),
    val signatures: SignatureChecks? = null,
)

/**
 * Prints the document [name] open in [session]: its original file, read through [opened], if it can go as it is, else
 * its pages rendered (docs/adr/0028-print.md).
 */
private fun printOf(name: String, session: DocumentSession, opened: OpenResources?, changes: DocumentChanges): DocumentPrint {
    val original = opened?.takeIf { PrintPlan.sendsOriginal(session.info) }?.let { OriginalFile(it::readSource) }
    // An edited document no longer is its original file (docs/adr/0036-saving.md).
    return DocumentPrint(PrintPlan.jobName(name), session.info.pageCount, session, original, JpegStripEncoder) { !changes.everEdited }
}
