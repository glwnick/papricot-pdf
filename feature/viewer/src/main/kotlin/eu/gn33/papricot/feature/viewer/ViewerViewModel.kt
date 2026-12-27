// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ComponentCallbacks2
import android.net.Uri
import androidx.compose.runtime.getValue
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
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.XfaForm
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.signing.SignatureChecks
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentFolders
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.PictureWriter
import eu.gn33.papricot.core.storage.SharedFiles
import eu.gn33.papricot.feature.viewer.canvas.ImageFactory
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import eu.gn33.papricot.feature.viewer.canvas.PagePreviews
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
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

    /** Opens the document shown where the reader is in it, once it is written anew. */
    private val reopening = Reopening { copy, password, news ->
        val shown = lastRequest?.uri ?: return@Reopening
        val request = UriRequest((copy ?: shown).toUri(), sources)
        val place = (mutableState.value as? ViewerUiState.Showing)?.document?.place
        if (copy != null) copies.saved(shown, copy)
        lastRequest = request
        placeAtFailure = place
        reopened = Reopened(password, news)
        open(request)
    }

    /** How [open] opens the document shown again; taken by it at once, so the password stays nowhere. */
    private var reopened: Reopened? = null

    private class Reopened(val password: DocumentPassword?, val news: News)

    private val tools = DocumentTools(engine, sources, files, runtime.settings, workDispatcher, reopening)
    private val editTerms = EditTerms(history.unsavedEdits, runtime.settings.formScripts, runtime.settings.fonts)

    /** Whether the open document needed a password: its content then stays out of the history (no thumbnail). */
    private var passwordGiven = false
    private var lastRequest: DocumentRequest? = null

    /** What the reader is told once the document being opened shows, or null. */
    private var newsOnceShown: News? = null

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

    /** Opens a document where the reader left it; the one shown, if it was written anew, as [reopening] says. */
    fun open(request: DocumentRequest) {
        val again = reopened.also { reopened = null }
        // Trying again after a failure returns to the place even of a document the history does not know.
        val failedAt = placeAtFailure.takeIf { request === lastRequest }
        closeDocument(keepRequest = again != null)
        newsOnceShown = again?.news
        lastRequest = request
        placeAtFailure = failedAt
        passwordGiven = again?.password != null
        mutableState.value = ViewerUiState.Opening
        val opening = OpenResources().also { resources = it }
        // Read while the document opens, which takes longer, so it costs no time.
        val place = viewModelScope.async(workDispatcher) { failedAt ?: places.of(request.uri) }
        openingPlace = place
        documentJob = viewModelScope.launch {
            apply(withContext(workDispatcher) { opener.readAndOpen(opening, request, again?.password, place) })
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
        lastRequest?.uri?.let { places.keep(it, document.filedPlace) }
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
            val shows = ShownChanges(viewModelScope, runtime.trace)
            val reading = shows.settled(session)
            val budget = runtime.settings.imageBudgetBytes
            val renderer = PageRenderer(reading, images, viewModelScope, budget, imageDispatcher, onEngineDied)
            this.renderer = renderer
            val previews = PagePreviews(reading, images, viewModelScope, imageDispatcher).also { this.previews = it }
            val sizes = PageSizeReader(reading, renderer, ready.firstSizes)
            // A document closed meanwhile has nothing left to fail.
            val late = LateReading(reading, viewModelScope, renderer::awaitView) { if (this.renderer === renderer) onEngineDied() }
            val pages = PageIds.opened(session.pageCount)
            val bookmarks = DocumentBookmarks(lastRequest?.uri, history, viewModelScope, workDispatcher, pages)
            this.bookmarks = bookmarks
            val changes = DocumentChanges(session, shows, files, lastRequest?.uri, workDispatcher, editTerms)
            val properties = DocumentProperties(ready.name, ready.fileSize, session.info)
            val file = ShownFile(properties, changes, viewModelScope, tools, onEngineDied) { copy, name ->
                // The copy is the shown document now, on the recent documents under its own name.
                copies.saved(lastRequest?.uri, copy)
                lastRequest = UriRequest(copy.toUri(), sources)
                (mutableState.value as? ViewerUiState.Showing)?.document?.lentUntold = false
                openHistory.record(copy, name, session, thumbnail = !passwordGiven)
                bookmarks.became(copy, changes.pageIds)
                (mutableState.value as? ViewerUiState.Showing)?.let { places.keep(copy, it.document.filedPlace) }
            }.also { this.file = it }
            val asked = askedOf(late, changes, runtime).also { this.search = it.search }
            val prints = printsOf(ready.name, reading, resources, changes, PrintFiles(tools.files, workDispatcher))
            val contents = DocumentContents(reading, viewModelScope, workDispatcher, asked, prints, changes.pageVersions)
            val document = ShownDocument(file, renderer, previews, sizes.estimated(), contents, ready.place)
            shows.start(ShownPages(document, renderer, previews, sizes, bookmarks, KeptThumbnail(openHistory, session, ::thumbnailUri)))
            document.haveYetToTell(session.info, newsOnceShown)
            places.has(ready.place)
            mutableState.value = ViewerUiState.Showing(document, bookmarks)
            coroutineScope {
                launch { trace.section(TRACE_FIRST_VIEW) { renderer.awaitFirstView() } }
                launch {
                    renderer.awaitSizesWanted()
                    sizes.readRest {
                        document.pageSizes = sizes.estimated()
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
                shows.readLabels()
            }
        } catch (expected: DocumentDamagedException) {
            fail(ViewerUiState.Failed.Reason.Unreadable)
        } catch (expected: EngineDiedException) {
            fail(ViewerUiState.Failed.Reason.EngineStopped)
        }
    }

    /** The document whose thumbnail the history keeps, which is none that opened with a password. */
    private val thumbnailUri: String? get() = lastRequest?.uri.takeUnless { passwordGiven }

    private fun fail(reason: ViewerUiState.Failed.Reason) {
        val place = (mutableState.value as? ViewerUiState.Showing)?.document?.filedPlace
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

/**
 * What the reader is told once of a document with this [info]: the [news], if it was opened again, that it was repaired, what its
 * signatures are, and that it is a form.
 */
private fun ShownDocument.haveYetToTell(info: DocumentInfo, news: News?) {
    newsUntold = news
    repairUntold = info.repaired
    signaturesUntold = contents.signatures.hasAny
    contents.signatures.start()
    formUntold = info.fillableWidgetCount > 0 || info.xfa == XfaForm.Dynamic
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
 * the app's memory class), [formScripts] is whether the scripts of forms run (docs/adr/0053-form-scripts.md),
 * [signatures] checks signatures (docs/adr/0062-signature-validation.md), of which nothing is said without it, [pictures]
 * makes pages of pictures (docs/adr/0068-inserting-pages.md), none of which can be read without it, [files] is where new ones
 * are made, and [fonts] are those the reader added for text on pages (docs/adr/0079-text-on-pages.md).
 */
class ViewerSettings(
    val imageBudgetBytes: Long,
    val formScripts: Flow<Boolean> = flowOf(true),
    val signatures: SignatureChecks? = null,
    val pictures: PictureWriter = PictureWriter.None,
    val files: NewFiles = NewFiles(),
    val fonts: AddedFonts = AddedFonts.None,
)

/**
 * Where the viewer makes new files: in [folders] (docs/adr/0069-extracting-and-splitting.md), which nothing can without it, and
 * as [shared] ones for other apps (docs/adr/0072-pdf-to-pictures.md).
 */
class NewFiles(val folders: DocumentFolders = DocumentFolders.None, val shared: SharedFiles = SharedFiles.None)

/**
 * Prints the document [name] open in [session]: its original file, read through [opened], if it can go as it is, else a copy
 * made in [files] (docs/adr/0028-print.md).
 */
private fun printsOf(
    name: String,
    session: DocumentSession,
    opened: OpenResources?,
    changes: DocumentChanges,
    files: PrintFiles,
): DocumentPrints {
    val original = opened?.takeIf { PrintPlan.sendsOriginal(session.info) }?.let { PrintableFile(it::readSource) }
    // An edited document no longer is its original file (docs/adr/0036-saving.md).
    return DocumentPrints(PrintPlan.jobName(name), session, original, files, JpegStripEncoder) { !changes.everEdited }
}

/** Reads [session] in [scope] once the pages on screen are drawn ([untilIdle]), telling [onDied] if the engine stops. */
private class LateReading(
    val session: DocumentSession,
    val scope: CoroutineScope,
    val untilIdle: suspend () -> Unit,
    val onDied: () -> Unit,
)

/** What is read, by [late], of the document of [changes] only once it is asked for. */
private fun askedOf(late: LateReading, changes: DocumentChanges, runtime: ViewerRuntime): AskedContents = with(late) {
    AskedContents(
        DocumentOutline(session, runtime.workDispatcher, { changes.outlineVersion }, onDied),
        DocumentSearch(session, scope, untilIdle, onDied),
        DocumentAnnotationList(session, scope, untilIdle, changes.pageVersions, onEngineDied = onDied),
        MarkedForRedaction(
            DocumentAnnotationList(session, scope, untilIdle, changes.pageVersions, AnnotationKind.Redact, onDied),
            RedactionFinder(session, scope, runtime.workDispatcher, untilIdle, onDied),
        ),
        DocumentFieldList(session, scope, untilIdle, changes.pageVersions, onDied),
        DocumentSignatures(changes, scope, runtime.settings.signatures, untilIdle, onDied),
    )
}
