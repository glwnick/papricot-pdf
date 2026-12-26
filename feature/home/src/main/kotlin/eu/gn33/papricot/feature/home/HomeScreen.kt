// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import android.net.Uri
import androidx.activity.compose.ReportDrawnWhen
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.storage.RecentDocument
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.core.ui.MessageHost
import eu.gn33.papricot.core.ui.focusRing
import eu.gn33.papricot.core.ui.rememberPdfPicker
import kotlinx.coroutines.launch
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The home screen (ADR 0017): recent documents, or without them what the app is; and "Open PDF", through the system
 * picker. [onPickerLaunching] runs as the picker opens, so the app can start the engine while the user chooses a file;
 * [onOpenDocument] receives the file the user picked or a recent one that can still be read. The bar leads to the
 * tools ([onOpenTools]), and its menu to the settings ([onOpenSettings]).
 */
@Composable
fun HomeRoute(
    viewModel: HomeViewModel,
    onOpenDocument: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    onPickerLaunching: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenTools: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Complete once the list (or the welcome) is on screen, for Android and the startup benchmarks.
    ReportDrawnWhen { state is HomeUiState.Ready }
    val snackbars = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val openPicker = rememberPdfPicker(
        onLaunching = onPickerLaunching,
        onMissing = { scope.launch { snackbars.replaceWith(resources.getString(UiR.string.ui_no_picker)) } },
        onPicked = onOpenDocument,
    )

    /** Says [message] about a recent that cannot be opened, and offers to take it off the list. */
    suspend fun sayCannotOpen(document: RecentDocument, @StringRes message: Int) {
        val text = resources.getString(message, document.displayName)
        if (snackbars.replaceWith(text, resources.getString(R.string.home_remove))) viewModel.confirmRemove(document)
    }
    LaunchedEffect(viewModel) {
        viewModel.homeEvents.collect { event ->
            when (event) {
                is HomeEvent.Open -> onOpenDocument(event.uri.toUri())
                is HomeEvent.Missing -> launch { sayCannotOpen(event.document, R.string.home_missing) }
                is HomeEvent.AccessEnded -> launch { sayCannotOpen(event.document, R.string.home_access_ended) }
                HomeEvent.NotSaved -> launch { snackbars.replaceWith(resources.getString(R.string.home_not_saved)) }
                is HomeEvent.Removed -> launch {
                    var undone = false
                    try {
                        val message = resources.getString(R.string.home_removed, event.document.displayName)
                        undone = snackbars.replaceWith(message, resources.getString(R.string.home_undo))
                    } finally {
                        // Leaving home, or a newer message, makes the removal final.
                        if (undone) viewModel.undoRemove(event.document) else viewModel.confirmRemove(event.document)
                    }
                }
            }
        }
    }
    HomeScreen(
        state = state,
        actions = HomeActions(
            openPicker = openPicker,
            search = viewModel::search,
            history = HistoryActions(
                clear = viewModel::clear,
                setHistoryOff = viewModel::setHistoryOff,
                setIncognito = viewModel::setIncognito,
            ),
            openSettings = onOpenSettings,
            openTools = onOpenTools,
            recents = RecentActions(
                open = viewModel::open,
                setFavorite = viewModel::setFavorite,
                remove = viewModel::remove,
                thumbnail = viewModel::thumbnail,
            ),
        ),
        snackbars = snackbars,
        modifier = modifier,
    )
}

/** What the user can do on home. */
internal class HomeActions(
    val openPicker: () -> Unit,
    val search: (String) -> Unit = {},
    val history: HistoryActions = HistoryActions(),
    val openSettings: () -> Unit = {},
    val openTools: () -> Unit = {},
    val recents: RecentActions = RecentActions(),
)

/** What the user can do with the history as a whole: clear it, turn it off, or not add to it (incognito). */
internal class HistoryActions(
    val clear: () -> Unit = {},
    val setHistoryOff: (Boolean) -> Unit = {},
    val setIncognito: (Boolean) -> Unit = {},
)

/** What the user can do with one recent document, and where its thumbnail comes from. */
internal class RecentActions(
    val open: (RecentDocument) -> Unit = {},
    val setFavorite: (RecentDocument, Boolean) -> Unit = { _, _ -> },
    val remove: (RecentDocument) -> Unit = {},
    val thumbnail: suspend (RecentDocument) -> File? = { null },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    state: HomeUiState,
    actions: HomeActions,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() }
) {
    val ready = state as? HomeUiState.Ready
    val showsList = ready != null && ready.hasRecents && !ready.historyOff
    var confirming by rememberSaveable { mutableStateOf<Confirmation?>(null) }
    // The bar takes the surface tone while the list is scrolled under it, so cut-off rows never touch the title.
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            HomeTopBar(showsList, ready, actions, scrollBehavior, confirm = { confirming = it })
        },
        floatingActionButton = {
            if (showsList) {
                // Without elevation: a shadow would cost the first frame a GPU program of its own (docs/adr/0010).
                ExtendedFloatingActionButton(
                    onClick = actions.openPicker,
                    modifier = Modifier.focusRing(FloatingActionButtonDefaults.extendedFabShape, MaterialTheme.colorScheme.primary),
                    elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp)
                ) {
                    Text(stringResource(R.string.home_open_pdf))
                }
            }
        },
        snackbarHost = { MessageHost(snackbars) },
    ) { padding ->
        when {
            ready == null -> Unit
            // The list scrolls under the navigation bar and clear of the action button (docs/design.md section 2.3).
            showsList -> RecentList(ready, actions, listPadding(padding))
            else -> Box(Modifier.padding(padding)) { Welcome(actions.openPicker) }
        }
    }
    confirming?.let { confirmation ->
        ConfirmDialog(confirmation, onConfirm = {
            confirming = null
            if (confirmation == Confirmation.Clear) actions.history.clear() else actions.history.setHistoryOff(true)
        }, onDismiss = { confirming = null })
    }
}

/** Home's bar: the title while the list shows, the incognito sign, the tools and the menu; [confirm] asks before a deletion. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeTopBar(
    showsList: Boolean,
    ready: HomeUiState.Ready?,
    actions: HomeActions,
    scrollBehavior: TopAppBarScrollBehavior,
    confirm: (Confirmation) -> Unit,
) {
    val history = actions.history
    TopAppBar(
        title = { if (showsList) Text(stringResource(R.string.home_title)) },
        actions = {
            IncognitoIndicator()
            if (ready != null) {
                IconButtonWithTooltip(UiR.drawable.ic_handyman_24, stringResource(UiR.string.ui_tools), actions.openTools)
                HomeMenu(
                    historyOn = !ready.historyOff,
                    incognito = ready.incognito,
                    canClear = ready.hasRecents,
                    onHistoryChange = { on ->
                        // Turning history off deletes the list: confirmed only when there is one to lose.
                        if (on || !ready.hasRecents) history.setHistoryOff(!on) else confirm(Confirmation.HistoryOff)
                    },
                    onIncognitoChange = history.setIncognito,
                    onClear = { confirm(Confirmation.Clear) },
                    onSettings = actions.openSettings,
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        scrollBehavior = scrollBehavior,
    )
}

/** What the app is, and the way to open a PDF: home without recent documents. Centered, or scrolling where it does not fit. */
@Composable
private fun Welcome(onOpenClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Short centered text stays readable on wide screens (docs/design.md, section 2.2).
        Column(modifier = Modifier.widthIn(max = 400.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CenteredText(
                text = stringResource(R.string.home_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            CenteredText(stringResource(R.string.home_tagline), MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(4.dp))
            CenteredText(stringResource(R.string.home_promise), MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(32.dp))
            FilledButton(onClick = onOpenClick) { Text(stringResource(R.string.home_open_pdf)) }
        }
    }
}

@Composable
private fun CenteredText(text: String, style: TextStyle, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text = text, style = style.copy(lineBreak = LineBreak.Heading), color = color, textAlign = TextAlign.Center)
}

/** Shows [message], with [action] if there is one, in place of any message showing; true if the user chose [action]. */
private suspend fun SnackbarHostState.replaceWith(message: String, action: String? = null): Boolean {
    currentSnackbarData?.dismiss()
    return showSnackbar(message, action, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed
}

@Composable
private fun listPadding(scaffold: PaddingValues): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = scaffold.calculateStartPadding(direction),
        top = scaffold.calculateTopPadding(),
        end = scaffold.calculateEndPadding(direction),
        bottom = scaffold.calculateBottomPadding() + FAB_ROOM,
    )
}

/** The action button's 56 dp and 16 dp above it, so the last row is not under it. */
private val FAB_ROOM = 72.dp
