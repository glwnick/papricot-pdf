// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.storage.Bookmark
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.HistoryFiles
import eu.gn33.papricot.core.storage.HistoryMode
import eu.gn33.papricot.core.storage.PapricotDatabase
import eu.gn33.papricot.core.storage.RecentDocuments
import eu.gn33.papricot.core.storage.StoredBookmarks
import eu.gn33.papricot.core.storage.UriPermissions
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Bookmarks from the top bar, the bookmarks panel and Ctrl+D (ADR 0026), kept by the real history in a database. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BookmarksTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()

    /** The fake engine, keeping the sessions it opens, so the tests can read what was written into the document. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private val database = Room.inMemoryDatabaseBuilder(context, PapricotDatabase::class.java).build()
    private val folder = File(context.cacheDir, "bookmarks-ui-test").also { it.deleteRecursively() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mode = MutableStateFlow(HistoryMode.Recording)
    private val recents = RecentDocuments(database, NoPermissions, HistoryFiles.inFolder(folder), mode, scope)
    private lateinit var viewModel: ViewerViewModel

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

    private val request = object : DocumentRequest {
        override val uri: String = URI

        override suspend fun open() = FakeDocument(List(PAGES) { FakePage() }).asSource("bookmarks.pdf")
    }

    /** A viewer that opens the document at [URI], with the [history] given. */
    private fun opening(history: DocumentHistory = recents): ViewerViewModel {
        val opening = ViewerViewModel(
            engine,
            DocumentSources { error("Opened by request") },
            ReadOnlyFiles,
            history,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES)
        )
        composeRule.runOnIdle { opening.open(request) }
        return opening
    }

    @Composable
    private fun Viewer(viewModel: ViewerViewModel) {
        PapricotTheme {
            val state by viewModel.state.collectAsState()
            ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
        }
    }

    /** Opens the document at [URI], which the history keeps unless it is off, and waits until it knows the document. */
    private fun open() {
        viewModel = opening()
        composeRule.setContent { Viewer(viewModel) }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
        if (mode.value == HistoryMode.Recording) {
            composeRule.waitUntil(TIMEOUT_MS) { runBlocking { recents.bookmarks(URI).first() } is StoredBookmarks.Kept }
        }
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
        scope.cancel()
        database.close()
        folder.deleteRecursively()
    }

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page, PAGES)

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    /** Adds the bookmarks to the document's contents from the panel, which a phone then closes, for the message to show. */
    private fun addToContents() {
        if (composeRule.onAllNodes(hasTestTag(BOOKMARKS_TO_CONTENTS_TAG)).fetchSemanticsNodes().isEmpty()) openPanel()
        composeRule.waitUntilExactlyOneExists(hasTestTag(BOOKMARKS_TO_CONTENTS_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(BOOKMARKS_TO_CONTENTS_TAG).performClick()
    }

    private fun contents(): List<OutlineItem> = runBlocking { sessions.last().outline() }

    private fun kept(): List<Bookmark> = (runBlocking { recents.bookmarks(URI).first() } as StoredBookmarks.Kept).bookmarks

    private fun click(label: String) {
        composeRule.waitUntilExactlyOneExists(hasContentDescription(label) or hasText(label), TIMEOUT_MS)
        composeRule.onNode(hasContentDescription(label) or hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openPanel() {
        click(string(R.string.viewer_more_options))
        click(string(R.string.viewer_bookmarks))
        composeRule.waitForIdle()
    }

    private fun inPanel(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(BOOKMARKS_TAG)))

    private fun shownPage() = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun waitUntilOn(page: Int) = try {
        composeRule.waitUntil(TIMEOUT_MS) { shownPage() == pageOf(page) }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("The document is on ${shownPage()}, not on ${pageOf(page)}", e)
    }

    @Test
    fun theBarBookmarksThePageAndTheMessageOffersToNameIt() {
        open()
        click(string(R.string.viewer_bookmark_add))
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_bookmark_remove)), TIMEOUT_MS)
        assertThat(kept().map { it.page }).containsExactly(0)

        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_bookmark_added, "1")), TIMEOUT_MS)
        click(string(R.string.viewer_bookmark_name_action))
        composeRule.waitUntilExactlyOneExists(hasTestTag(BOOKMARK_NAME_FIELD_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(BOOKMARK_NAME_FIELD_TAG).performTextReplacement("  Introduction ")
        click(string(R.string.viewer_bookmark_save))
        composeRule.waitUntil(TIMEOUT_MS) { kept().single().name == "Introduction" }

        openPanel()
        inPanel("Introduction").assertExists()
        // A named bookmark shows its page too.
        inPanel("1").assertExists()
    }

    @Test
    fun theBarRemovesThePagesBookmarkAndTheMessageBringsItBack() {
        open()
        runBlocking { recents.addBookmark(URI, Bookmark(0, "Cover", createdAt = 5)) }
        click(string(R.string.viewer_bookmark_remove))
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_bookmark_add)), TIMEOUT_MS)
        assertThat(kept()).isEmpty()

        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_bookmark_removed, "1")), TIMEOUT_MS)
        click(string(R.string.viewer_undo))
        composeRule.waitUntil(TIMEOUT_MS) { kept() == listOf(Bookmark(0, "Cover", createdAt = 5)) }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_bookmark_remove)), TIMEOUT_MS)
    }

    @Test
    fun thePanelListsBookmarksByPageAndGoesToTheOneChosen() {
        open()
        runBlocking {
            recents.addBookmark(URI, Bookmark(TARGET - 1, "Results"))
            recents.addBookmark(URI, Bookmark(2))
        }
        openPanel()
        // Bookmarks, after the button that adds them to the document's contents.
        val rows = composeRule.onNodeWithTag(BOOKMARKS_TAG).fetchSemanticsNode().children
        assertThat(rows.first().config.getOrNull(SemanticsProperties.TestTag)).isEqualTo(BOOKMARKS_TO_CONTENTS_TAG)
        assertThat(rows.drop(1)).hasSize(2)
        inPanel(pageOf(3)).assertExists()

        inPanel("Results").performClick()
        waitUntilOn(TARGET)
        // On a phone the panel closes, and the bar shows the page is bookmarked.
        composeRule.waitUntilDoesNotExist(hasTestTag(BOOKMARKS_TAG), TIMEOUT_MS)
        canvas.performClick()
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_bookmark_remove)), TIMEOUT_MS)
    }

    @Test
    fun thePanelAddsTheBookmarksToTheDocumentsContentsOnceAndOneUndoTakesThemOut() {
        open()
        runBlocking {
            recents.addBookmark(URI, Bookmark(0, "Cover"))
            recents.addBookmark(URI, Bookmark(2))
        }
        openPanel()
        val heading = string(R.string.viewer_bookmarks)
        composeRule.waitUntilExactlyOneExists(hasText("Cover") and hasAnyAncestor(hasTestTag(BOOKMARKS_TAG)), TIMEOUT_MS)
        addToContents()

        click(string(R.string.viewer_undo))
        composeRule.waitUntil(TIMEOUT_MS) { contents().isEmpty() }

        addToContents()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_bookmarks_added_to_contents, heading)), TIMEOUT_MS)
        val added = contents().single()
        assertThat(added.title).isEqualTo(heading)
        assertThat(added.children.map { it.title to it.target })
            .containsExactly(
                "Cover" to LinkTarget.Page(PageIndex(0), Point(0f, 0f)),
                string(R.string.viewer_bookmarks_entry_page, "3") to LinkTarget.Page(PageIndex(2), Point(0f, 0f))
            )
            .inOrder()

        // Those already there are not added again.
        addToContents()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_bookmarks_in_contents)), TIMEOUT_MS)
        assertThat(contents()).hasSize(1)

        // The contents shows them at once.
        click(string(R.string.viewer_more_options))
        click(string(R.string.viewer_outline))
        composeRule.waitUntilExactlyOneExists(hasText(heading) and hasAnyAncestor(hasTestTag(OUTLINE_TAG)), TIMEOUT_MS)
    }

    @Test
    fun thePanelRenamesAndRemovesWithAWayBack() {
        open()
        runBlocking { recents.addBookmark(URI, Bookmark(2)) }
        openPanel()
        click(string(R.string.viewer_bookmark_options, pageOf(3)))
        click(string(R.string.viewer_bookmark_rename_menu))
        composeRule.onNodeWithTag(BOOKMARK_NAME_FIELD_TAG).performTextReplacement("Methods")
        click(string(R.string.viewer_bookmark_save))
        composeRule.waitUntilExactlyOneExists(hasText("Methods") and hasAnyAncestor(hasTestTag(BOOKMARKS_TAG)), TIMEOUT_MS)

        click(string(R.string.viewer_bookmark_options, "Methods"))
        click(string(R.string.viewer_bookmark_remove_menu))
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_bookmark_removed_row, "Methods")), TIMEOUT_MS)
        assertThat(kept()).isEmpty()
        click(string(R.string.viewer_undo))
        composeRule.waitUntilExactlyOneExists(hasText("Methods") and hasAnyAncestor(hasTestTag(BOOKMARKS_TAG)), TIMEOUT_MS)
        assertThat(kept().single().name).isEqualTo("Methods")
    }

    @Test
    fun restoredAfterAndroidEndedTheAppTheNamingDialogStartsFromTheName() {
        runBlocking {
            recents.record(URI, "bookmarks.pdf")
            recents.addBookmark(URI, Bookmark(0, "Cover"))
        }
        val restoration = StateRestorationTester(composeRule)
        viewModel = opening()
        var shown = viewModel
        restoration.setContent { Viewer(shown) }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
        openPanel()
        click(string(R.string.viewer_bookmark_options, "Cover"))
        click(string(R.string.viewer_bookmark_rename_menu))
        composeRule.waitUntilExactlyOneExists(hasTestTag(BOOKMARK_NAME_FIELD_TAG), TIMEOUT_MS)

        // Android ends the app; started again, it opens the document anew, and its bookmarks take a moment to be read.
        val read = CompletableDeferred<Unit>()
        val slow = object : DocumentHistory by recents {
            override fun bookmarks(uri: String): Flow<StoredBookmarks> = flow {
                read.await()
                emitAll(recents.bookmarks(uri))
            }
        }
        val ended = viewModel
        viewModel = opening(slow)
        shown = viewModel
        restoration.emulateSavedInstanceStateRestore()
        composeRule.runOnIdle { ended.closeDocument() }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
        composeRule.onNodeWithTag(BOOKMARK_NAME_FIELD_TAG).assertDoesNotExist()

        read.complete(Unit)
        composeRule.waitUntilExactlyOneExists(hasTestTag(BOOKMARK_NAME_FIELD_TAG) and hasText("Cover"), TIMEOUT_MS)
    }

    @Test
    fun withoutBookmarksThePanelSaysHowToMakeOne() {
        open()
        openPanel()
        composeRule.onNodeWithText(string(R.string.viewer_bookmarks_none)).assertExists()
    }

    @Test
    fun withHistoryOffTheReaderIsToldWhyNothingIsKept() {
        mode.value = HistoryMode.Off
        open()
        click(string(R.string.viewer_bookmark_add))
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_bookmarks_not_kept)), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_bookmark_add)).assertExists()

        openPanel()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(string(R.string.viewer_bookmarks_not_kept))).fetchSemanticsNodes().size == 2
        }
    }

    @Test
    fun ctrlDBookmarksThePageAndRemovesItAgain() {
        open()
        ctrlD()
        composeRule.waitUntil(TIMEOUT_MS) { kept().map { it.page } == listOf(0) }
        ctrlD()
        composeRule.waitUntil(TIMEOUT_MS) { kept().isEmpty() }
    }

    /** Through Android's input, as a keyboard sends it (Compose's own key input skips the switch out of touch mode). */
    private fun ctrlD() {
        composeRule.waitForIdle()
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(KeyEvent(0, 0, action, KeyEvent.KEYCODE_D, 0, meta))
        }
    }

    private object NoPermissions : UriPermissions {
        override fun take(uri: String): Boolean = true

        override fun release(uri: String) = Unit

        override fun held(): Set<String> = emptySet()
    }

    private companion object {
        const val URI = "content://test/bookmarks.pdf"
        const val PAGES = 12
        const val TARGET = 9
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
    }
}
