// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.rememberPdfPicker
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvas
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.LocalInkLayer
import eu.gn33.papricot.feature.viewer.canvas.LocalPageColors
import eu.gn33.papricot.feature.viewer.canvas.PageColors
import eu.gn33.papricot.feature.viewer.canvas.PageMarks
import eu.gn33.papricot.feature.viewer.canvas.PageScroller
import eu.gn33.papricot.feature.viewer.canvas.PageView
import eu.gn33.papricot.feature.viewer.canvas.defaultLayoutMode
import eu.gn33.papricot.feature.viewer.canvas.documentKeys
import eu.gn33.papricot.feature.viewer.canvas.rememberDocumentCanvasState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The viewer of the document [viewModel] holds (it is opened by the app, before this screen exists).
 * "Open another" picks a file through the system picker and hands it to [onOpenAnother]; [onClose] leaves the
 * viewer, as the top bar's back button does and as giving up on a password does. [onLeft] runs once this screen is
 * gone for good (its navigation entry left the back stack; not when the activity is recreated), so the app can close
 * the document. [onPickerLaunching] runs as the picker opens, so the app can start the engine while the user chooses a
 * file. Pages are drawn in the colors [reading] holds (ADR 0025), with the reading [options] (ADR 0029), and annotated
 * as [annotating] says (docs/adr/0038-annotate-mode.md). [signingScreens] are the app's screens to
 * choose a signature with and to sign digitally (docs/adr/0061-signing-flow.md). [startWith] is the tool the document was picked for.
 */
@Composable
fun ViewerRoute(
    viewModel: ViewerViewModel,
    reading: ReadingColorsViewModel,
    options: ReadingOptionsViewModel,
    annotating: AnnotatingViewModel,
    onOpenAnother: (Uri) -> Unit,
    onClose: () -> Unit,
    onLeft: () -> Unit,
    modifier: Modifier = Modifier,
    onPickerLaunching: () -> Unit = {},
    signingScreens: SigningScreens = SigningScreens(),
    startWith: StartingTool? = null,
) {
    // Owned by the screen's navigation entry, unlike the document's ViewModel, which belongs to the activity.
    viewModel<ViewerScreenViewModel>().onLeft = onLeft
    val state by viewModel.state.collectAsStateWithLifecycle()
    val readingColors by reading.colors.collectAsStateWithLifecycle()
    val readingOptions by options.options.collectAsStateWithLifecycle()
    val annotatingNow by annotating.annotating.collectAsStateWithLifecycle()
    // Tells Android (and startup benchmarks) when the screen is complete: the pages on screen drawn.
    ReportDrawnWhen { state.isComplete }
    GiveMemoryBack(viewModel)
    // Android may stop the app any time from here on.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onShownChange(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onShownChange(true) }
    val messages = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    // Back with unsaved changes asks first (docs/adr/0036-saving.md); without, it is Navigation's own. Composed before
    // the screen, so back closes what the screen opened (search, a selection) first.
    val shown = (state as? ViewerUiState.Showing)?.document
    BackHandler(enabled = shown?.changes?.hasUnsavedChanges == true) { viewModel.leave(onClose) }
    ViewerScreen(
        state = state,
        onOpenClick = rememberPdfPicker(
            onLaunching = onPickerLaunching,
            onMissing = {
                scope.launch {
                    messages.currentSnackbarData?.dismiss()
                    messages.showSnackbar(resources.getString(UiR.string.ui_no_picker), duration = SnackbarDuration.Long)
                }
            },
            onPicked = { another -> viewModel.leave { onOpenAnother(another) } },
        ),
        onPasswordSubmit = viewModel::submitPassword,
        onPasswordCancel = {
            viewModel.cancelPassword()
            onClose()
        },
        onRetry = viewModel::retry,
        modifier = modifier,
        onBack = { viewModel.leave(onClose) },
        messages = messages,
        readingColors = readingColors,
        onReadingColorsChange = reading::choose,
        readingOptions = readingOptions,
        onReadingOptionsChange = options::change,
        changeActions = shown?.file?.actions ?: ChangeActions.None,
        annotating = annotatingNow,
        onAnnotatingChange = annotating::change,
        signingScreens = signingScreens,
        startWith = startWith,
    )
}

/** Hands Android's requests to use less memory to [viewModel] while the viewer is shown. */
@Composable
private fun GiveMemoryBack(viewModel: ViewerViewModel) {
    val context = LocalContext.current
    DisposableEffect(context, viewModel) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = viewModel.onTrimMemory(level)

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(callbacks)
        onDispose { context.unregisterComponentCallbacks(callbacks) }
    }
}

@Composable
internal fun ViewerScreen(
    state: ViewerUiState,
    onOpenClick: () -> Unit,
    onPasswordSubmit: (String) -> Unit,
    onPasswordCancel: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    messages: SnackbarHostState = remember { SnackbarHostState() },
    readingColors: ReadingColors? = ReadingColors(),
    onReadingColorsChange: ((ReadingColors) -> ReadingColors) -> Unit = {},
    readingOptions: ReadingOptions = ReadingOptions(),
    onReadingOptionsChange: (change: (ReadingOptions) -> ReadingOptions) -> Unit = {},
    changeActions: ChangeActions = ChangeActions.None,
    annotating: Annotating = Annotating(),
    onAnnotatingChange: ((Annotating) -> Annotating) -> Unit = {},
    signingScreens: SigningScreens = SigningScreens(),
    startWith: StartingTool? = null,
) {
    // UI Automator finds the canvas by its test tag (benchmarks fling it).
    Surface(modifier = modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
        Box {
            when (state) {
                // Only for a moment, before the app hands the viewer its document.
                ViewerUiState.Empty -> Unit
                ViewerUiState.Opening -> AfterShortDelay {
                    Centered {
                        CircularProgressIndicator()
                        Message(stringResource(R.string.viewer_opening), Modifier.padding(top = 16.dp))
                    }
                }
                is ViewerUiState.NeedsPassword -> PasswordPrompt(state, onPasswordSubmit, onPasswordCancel)
                // Pages are drawn in the reading colors from the first, so a document waits for them, which takes a moment at most.
                is ViewerUiState.Showing -> if (readingColors != null) {
                    DocumentView(
                        state.document,
                        state.bookmarks,
                        onBack,
                        onOpenClick,
                        messages,
                        Reading(readingColors, onReadingColorsChange, readingOptions, onReadingOptionsChange),
                        changeActions,
                        AnnotatingSettings(annotating, onAnnotatingChange),
                        signingScreens,
                        startWith,
                    )
                    RepairNotice(state.document, messages)
                }
                is ViewerUiState.Failed -> Failure(state.reason, onOpenClick, onRetry)
            }
            // The document shows them itself, clear of a panel beside it.
            if (state !is ViewerUiState.Showing || readingColors == null) ViewerMessages(messages)
        }
    }
}

@Composable
private fun Failure(reason: ViewerUiState.Failed.Reason, onOpenClick: () -> Unit, onRetry: () -> Unit) {
    Centered {
        Message(
            text = stringResource(
                when (reason) {
                    ViewerUiState.Failed.Reason.Unreadable -> R.string.viewer_error_unreadable
                    ViewerUiState.Failed.Reason.ReadError -> R.string.viewer_error_read
                    ViewerUiState.Failed.Reason.EngineStopped -> R.string.viewer_error_engine
                },
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // One below the other when large text leaves no room for both.
        FlowRow(
            modifier = Modifier.padding(top = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            if (reason == ViewerUiState.Failed.Reason.Unreadable) {
                // Trying the same file again cannot help, so opening another one is the main action.
                FilledButton(onClick = onOpenClick) { Text(stringResource(R.string.viewer_open_another)) }
            } else {
                PlainButton(onClick = onOpenClick) { Text(stringResource(R.string.viewer_open_another)) }
                FilledButton(onClick = onRetry) { Text(stringResource(R.string.viewer_try_again)) }
            }
        }
    }
}

/**
 * The document under the viewer's bars, which a tap shows or hides (with the system bars); they hide by themselves
 * once the reader moves the document, so reading is immersive. The canvas leaves room for the bars whether they are
 * shown or not, so the page never moves when they come or go.
 *
 * Pages are reached by scrolling, the page scroller on the end edge, "Go to page" in the bar's menu, and the keys
 * Page Up, Page Down, Home and End (ADR 0014), by their thumbnails, over the document or beside it (ADR 0020), by the
 * table of contents in the same place, by the links on the pages, with a way back (ADR 0021), and by searching (ADR 0022),
 * while which the bars stay. A long press selects text (ADR 0023). Pages are bookmarked from the top bar, and found again
 * in a panel like the table of contents (ADR 0026).
 */
@Composable
private fun DocumentView(
    document: ShownDocument,
    bookmarkList: DocumentBookmarks,
    onBack: () -> Unit,
    onOpenClick: () -> Unit,
    messages: SnackbarHostState,
    reading: Reading,
    changeActions: ChangeActions,
    annotating: AnnotatingSettings,
    signingScreens: SigningScreens,
    startWith: StartingTool?,
) {
    val canvas = rememberDocumentCanvasState(document, DocumentCanvasState.Saver.whilePagesStay(document)) { document.place.anchor }
    val scope = rememberCoroutineScope()
    var barsShown by rememberSaveable(document) { mutableStateOf(true) }
    var panel by rememberSaveable(document) { mutableStateOf(Panel.None) }
    var sidePanel by rememberSaveable(document) { mutableStateOf(Panel.None) }
    // The reader's choice for this document; null until they make one, for the default of the screen (ADR 0015).
    var chosenLayout by rememberSaveable(document, stateSaver = LayoutWords.ChosenSaver) { mutableStateOf(document.place.layout) }
    // For the window, not for what a panel beside the document leaves of it, so opening one never changes the mode.
    val layout = chosenLayout ?: LocalDensity.current.defaultLayoutMode(LocalWindowInfo.current.containerSize)
    TellPlace(document) { ReadingPlace(canvas.anchor(), chosenLayout) }
    val room = BarRoom.current()
    // Going to a page moves the document, which hides the bars, as reading on from there does.
    val goTo = rememberJumps(canvas, document.renderer) { barsShown = false }
    val goToPage = { page: Int -> goTo(page, PageView.Top) }
    val links = rememberLinkFollower(document, canvas, goTo)
    val search = rememberSearchMode(document, canvas, links.wayBack, goTo)
    val selection = rememberSelectionMode(document, messages)
    val bookmarks = rememberBookmarkCommands(document, bookmarkList, messages)
    val modes = rememberEditModes(document, annotating, selection, canvas, search.canvasFocus, messages) { search.isOpen }
    val notes = rememberNoteCommands(document, messages, annotating.value)
    val tools = rememberTools(document, modes, startWith, messages) { panel = it }
    FollowPages(document, canvas, listOf(links.wayBack::pagesMoved, modes::pagesMoved, notes::pagesMoved, bookmarks::pagesMoved))
    WhileReading(reading.options, canvas) { barsShown = false }
    val closeSearch = {
        search.close()
        if (sidePanel == Panel.SearchResults) sidePanel = Panel.None
    }
    val controlsShown = barsShown || search.isOpen || modes.isOn
    val side = rememberSidePanel(sidePanel, document, canvas, links, search, modes.tour, bookmarks, goToPage, goingTo(document, goTo))
    LaunchedEffect(modes.fill.isOn) { if (!modes.fill.isOn && sidePanel == Panel.FormFields) sidePanel = Panel.None }
    val togglePanel = { chosen: Panel -> sidePanel = if (sidePanel == chosen) Panel.None else chosen }
    val saveCopy = rememberSaving(document, changeActions, messages, modes) { sidePanel = Panel.FormFields }
    // Keys go to the field being typed in first: search's, or a form's.
    val typing = { search.isTyping || modes.fill.open != null }
    val keys = Modifier.selectionKeys(selection, canvas, typing).searchKeys(search, closeSearch).modeKeys(modes)
        .bookmarkKey(bookmarks) { canvas.currentPage }.documentKeys(canvas, scope, typing) { barsShown = false }
    // The thumbnails beside the document and the page scroller's previews show pages in the reading colors too.
    CompositionLocalProvider(LocalPageColors provides PageColors.of(reading.colors), LocalInkLayer provides modes.annotate.ink) {
        WithSidePanel(side, onClose = { sidePanel = Panel.None }, keys) {
            TopBarOverDocument(controlsShown) {
                ModeTopBar(modes, search, document, canvas, room.rowHeight, closeSearch) {
                    val actions = rememberDocumentBarActions(onBack, onOpenClick, search::open, canvas, document, modes)
                    val onPanel = { chosen: Panel -> if (chosen.isAtSide) togglePanel(chosen) else panel = chosen }
                    DocumentTopBar(document, canvas, bookmarks, room.rowHeight, actions, onPanel, changeActions, saveCopy)
                }
            }
            Document(
                document, canvas, layout, reading.colors, room, links, search, selection, modes, notes, signingScreens, barsShown, goToPage,
            ) { barsShown = it }
            SearchResultsBar(search, document.pageLabels) { togglePanel(Panel.SearchResults) }
            BackHandlers(search, closeSearch, selection)
            EditControls(modes, canvas, annotating, signingScreens, messages) { togglePanel(Panel.FormFields) }
            ReadingBottom(modes, document, reads = !search.isOpen && !modes.isOn, barsShown, messages) { cover ->
                BackToPlace(links.wayBack, canvas, barsShown, document.pageLabels, cover, goTo)
            }
        }
    }
    OrganizerOver(modes.organize, document, canvas, reading.colors, OrganizerLook(messages, room.rowHeight) { sidePanel = Panel.None })
    AndroidBars(controlsShown, modes.annotate.ink)
    OpenPanel(panel, document, { canvas.currentPage }, layout, { chosenLayout = it }, reading, goToPage, tools, messages) { panel = it }
    DocumentNotices(document, messages, busy = { modes.isOn || search.isOpen }, saveCopy) { sidePanel = Panel.Signatures }
    DocumentDialogs(document, bookmarks, links, messages, notes, modes.annotate, tools.wholeEdits, modes.fill)
}

/**
 * The pages and the page scroller; a tap calls [showBars], as moving the document does to hide them. While the reader
 * searches, both only put the keyboard away, and with text selected, a tap gives the selection up.
 */
@Composable
private fun Document(
    document: ShownDocument,
    canvas: DocumentCanvasState,
    layout: LayoutMode,
    reading: ReadingColors,
    room: BarRoom,
    links: LinkFollower,
    search: SearchMode,
    selection: SelectionMode,
    modes: EditModes,
    notes: NoteCommands,
    signingScreens: SigningScreens,
    barsShown: Boolean,
    goToPage: (page: Int) -> Unit,
    showBars: (Boolean) -> Unit,
) {
    val horizontalInsets = Modifier.windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Horizontal))
    val annotate = modes.annotate
    val fill = modes.fill
    // Also while the bars are hidden, so the end of the document does not move as they come and go.
    val toolBarCover = if (readingModes(modes, document).isEmpty() || modes.isOn) room.underToolBar(modes) else BOTTOM_BAR_COVER
    val editing = modes.isOn
    DocumentCanvas(
        pageSizes = document.pageSizes,
        renderer = document.renderer,
        state = canvas,
        modifier = Modifier
            .fillMaxSize()
            .then(horizontalInsets)
            .tellsFocus(fill)
            .then(if (modes.organize.isOn) Modifier.covered() else Modifier),
        pageLabels = document.pageLabels,
        layoutMode = layout,
        textBlocks = document.contents.textBlocks,
        topInset = room.top,
        bottomInset = room.bottom,
        tap = canvasTap(modes, selection, search, barsShown, showBars),
        onMove = { if (search.isOpen) search.leaveField() else showBars(false) },
        links = rememberCanvasLinks(document, links).takeUnless { editing },
        marks = remember(search, document) {
            val found = document.contents.annotations.marks
            val redactions = document.contents.redactions.marks
            PageMarks { page -> search.marks.on(page) + found.on(page) + redactions.on(page) }
        },
        selection = selection.selection.takeUnless { editing },
        texts = document.contents.texts,
        bottomCover = if (search.isOpen || fill.isOn) room.underPill() else toolBarCover,
        focus = search.canvasFocus,
        colors = PageColors.of(reading),
        pictures = document.contents.pictures,
        drawing = modes.drawing(notes, signingScreens),
        notes = rememberCanvasNotes(notes),
        fields = fill.canvasFields(),
        filling = fill.filling(stringResource(R.string.viewer_fill_text_field)) { modes.tour.go(forward = true) },
        stamps = if (fill.isOn) fill.signing.stamps(LocalResources.current) else modes.pageEdit.marksToTap(),
    )
    SelectionMenu(selection, rememberTextMarker(document, annotate.annotating), canvas, horizontalInsets)
    PageScroller(
        state = canvas,
        labels = document.pageLabels,
        previews = document.previews,
        // Annotate mode's bars stay, and the scroller with its page counter would stay over the page's edge with them:
        // there it shows only while the document moves (docs/adr/0038-annotate-mode.md).
        shown = (barsShown || search.isOpen) && !editing,
        label = stringResource(R.string.viewer_page_scroller),
        onGoTo = goToPage,
        modifier = horizontalInsets,
        pictures = document.contents.pictures,
        topInset = room.top,
        bottomInset = room.bottom + toolBarCover,
    )
}

/**
 * The reading [colors] the reader chose, which [onChange] changes (ADR 0025), and the reading [options], which
 * [onOptionsChange] changes from the ones kept (ADR 0029).
 */
internal class Reading(
    val colors: ReadingColors,
    val onChange: ((ReadingColors) -> ReadingColors) -> Unit,
    val options: ReadingOptions,
    val onOptionsChange: (change: (ReadingOptions) -> ReadingOptions) -> Unit,
)

/** How the reader annotates, as the settings say, and [change] to change that. */
internal class AnnotatingSettings(val value: Annotating, val change: ((Annotating) -> Annotating) -> Unit)

/** Lets [document] know the [place] on screen, for as long as this screen shows it (ADR 0018). */
@Composable
private fun TellPlace(document: ShownDocument, place: () -> ReadingPlace) {
    val currentPlace by rememberUpdatedState(place)
    DisposableEffect(document) {
        val screen = { currentPlace() }
        document.livePlace.follow(screen)
        onDispose { document.livePlace.unfollow(screen) }
    }
}

/**
 * The room the canvas keeps for the bars: the status bar, the top bar's row ([rowHeight]) and its hairline at the
 * [top], the navigation bar at the [bottom] (ADR 0013).
 */
private class BarRoom(val top: Dp, val bottom: Dp, val rowHeight: Dp) {
    /**
     * What else covers the document at the bottom while the reader searches or fills in a form: the keyboard, once it is all
     * there, and the bar to go through what was found, or the fields.
     */
    @Composable
    fun underPill(): Dp = keyboard() + SearchResultsBar.HEIGHT + SearchResultsBar.MARGIN * 2

    /**
     * What covers the document at the bottom while one of the [modes] with a tool bar is on: the bar along the bottom and the
     * one for redaction over it, which the end of the document can scroll clear of, and while a text box is written, the
     * keyboard the tool bar rides on.
     */
    @Composable
    fun underToolBar(modes: EditModes): Dp {
        if (!modes.hasToolBar) return 0.dp
        val toolBar = if (ToolBarPlace.current() == ToolBarPlace.Bottom) TOOL_BAR_COVER else 0.dp
        val redactionBar = if (modes.pageEdit.isRedacting) SearchResultsBar.HEIGHT + SearchResultsBar.MARGIN * 2 else 0.dp
        return keyboard() + toolBar + redactionBar
    }

    /** How much of the document the keyboard covers above the navigation bar, once it is all there. */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun keyboard(): Dp {
        val keyboard = with(LocalDensity.current) { WindowInsets.imeAnimationTarget.getBottom(this).toDp() }
        return max(0.dp, keyboard - bottom)
    }

    companion object {
        @Composable
        fun current(): BarRoom {
            val insets = ViewerBars.insets
            val rowHeight = ViewerBars.rowHeight
            val density = LocalDensity.current
            val top = with(density) { insets.getTop(this).toDp() } + rowHeight + DividerDefaults.Thickness
            return BarRoom(top, with(density) { insets.getBottom(this).toDp() }, rowHeight)
        }
    }
}

/** Shows [content] only if it is still in the composition after a moment, so fast operations show no spinner flash. */
@Composable
internal fun AfterShortDelay(content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(PROGRESS_DELAY_MS)
        visible = true
    }
    if (visible) content()
}

/** [content] in the middle of the screen; where it does not fit (large text, the keyboard open), it scrolls. */
@Composable
internal fun Centered(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Messages and forms stay readable on wide screens (docs/design.md, section 2.2).
        Column(modifier = Modifier.widthIn(max = MAX_MESSAGE_WIDTH), horizontalAlignment = Alignment.CenterHorizontally) {
            content()
        }
    }
}

@Composable
private fun Message(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

private const val PROGRESS_DELAY_MS = 400L

private val MAX_MESSAGE_WIDTH = 400.dp
