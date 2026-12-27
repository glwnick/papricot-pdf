// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.HiddenDocument
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR

/** Finding what a document holds besides its pages, and removing it (docs/adr/0075-removing-hidden-data.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HiddenDataDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "hidden-data-dialog-test"))
    private lateinit var viewModel: ViewerViewModel

    private val restoration = StateRestorationTester(composeRule)

    private val shown get() = (viewModel.state.value as ViewerUiState.Showing).document

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
        files.directory.deleteRecursively()
    }

    private fun open(document: FakeDocument = HiddenDocument.fake, tool: Tool? = null) {
        files.documents[FILE] = byteArrayOf(1)
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("Opened by request") },
            files,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        val request = object : DocumentRequest {
            override val uri = FILE
            override suspend fun open(): DocumentSource = document.asSource("report.pdf")
        }
        composeRule.runOnIdle { viewModel.open(request) }
        // The screen's own, which Android keeps as it does what the screen saves.
        val kept = SavedStateHandle()
        restoration.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    changeActions = (state as? ViewerUiState.Showing)?.document?.file?.actions ?: ChangeActions.None,
                    startWith = remember { StartingTool(tool, kept) },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitUntil(TIMEOUT_MS) { shown.changes.writable }
    }

    private fun string(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun click(id: Int) {
        val label = hasContentDescription(string(id)) or hasText(string(id))
        composeRule.waitUntilExactlyOneExists(label, TIMEOUT_MS)
        composeRule.onNode(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openTools() {
        click(R.string.viewer_more_options)
        click(UiR.string.ui_tools)
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOLS_SHEET_TAG), TIMEOUT_MS)
    }

    private fun openDialog() {
        openTools()
        click(Tool.HiddenData.title)
        composeRule.waitUntilExactlyOneExists(hasTestTag(HIDDEN_DATA_DIALOG_TAG), TIMEOUT_MS)
    }

    private fun kind(name: String) = composeRule.onNode(hasText(name) and isToggleable())

    private fun kind(name: Int) = kind(string(name))

    private fun comments() = context.resources.getQuantityString(R.plurals.viewer_hidden_comments, COMMENTS, COMMENTS)

    private fun links() = context.resources.getQuantityString(R.plurals.viewer_hidden_links, LINKS, LINKS)

    private fun left() = runBlocking(Dispatchers.Main) { checkNotNull(shown.contents.readHiddenData()).keys }

    @Test
    fun whatIsFoundIsListedAndWhatIsSeenOnThePagesStays() {
        open()
        openDialog()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_scripts)), TIMEOUT_MS)
        kind(R.string.viewer_hidden_scripts).performScrollTo().assertIsOn()
        kind(comments()).performScrollTo().assertIsOff()
        kind(links()).performScrollTo().assertIsOff()
        // Goes with the others, whatever the reader says.
        kind(R.string.viewer_hidden_versions).performScrollTo().assertIsOn().assertIsNotEnabled()

        click(R.string.viewer_hidden_remove)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_removed)), TIMEOUT_MS)
        assertThat(left()).containsExactly(HiddenData.Comments, HiddenData.Links)
        composeRule.onNodeWithTag(HIDDEN_DATA_DIALOG_TAG).assertDoesNotExist()

        click(R.string.viewer_undo)
        composeRule.waitUntil(TIMEOUT_MS) { left() == HiddenData.entries.toSet() }
    }

    @Test
    fun onlyWhatIsChosenGoesAndTheChoiceStaysWhenTheScreenTurns() {
        open()
        openDialog()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_scripts)), TIMEOUT_MS)
        for (name in listOf(R.string.viewer_hidden_scripts, R.string.viewer_hidden_details, R.string.viewer_hidden_private)) {
            kind(name).performScrollTo().performClick().assertIsOff()
        }
        kind(links()).performScrollTo().performClick().assertIsOn()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_scripts)), TIMEOUT_MS)
        kind(R.string.viewer_hidden_scripts).assertIsOff()
        kind(links()).assertIsOn()

        click(R.string.viewer_hidden_remove)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_removed)), TIMEOUT_MS)
        assertThat(left())
            .containsExactly(HiddenData.Scripts, HiddenData.Details, HiddenData.PrivateData, HiddenData.Comments)
    }

    @Test
    fun aRemovedLinkIsNoLongerOnThePage() {
        open()
        val link = hasContentDescription(string(R.string.viewer_link_to_page, "2"))
        composeRule.waitUntilExactlyOneExists(link, TIMEOUT_MS)
        runBlocking(Dispatchers.Main) { val _ = shown.file.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.Links))) }
        composeRule.waitUntilDoesNotExist(link, TIMEOUT_MS)
        runBlocking(Dispatchers.Main) { val _ = shown.file.undo() }
        composeRule.waitUntilExactlyOneExists(link, TIMEOUT_MS)
    }

    /** Fields read before may be dates or calculated because of scripts that are gone. */
    @Test
    fun everyPageIsReadAgainOnceScriptsAreGone() {
        open()
        runBlocking(Dispatchers.Main) { val _ = shown.file.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.Scripts))) }
        composeRule.runOnIdle {
            val changes = shown.changes
            assertThat(List(2, changes.pageVersions::of)).containsExactly(changes.steps, changes.steps)
        }
    }

    @Test
    fun aDocumentWithNothingHiddenSaysSo() {
        open(FakeDocument(listOf(FakePage())))
        openDialog()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_none)), TIMEOUT_MS)
        composeRule.onNode(hasText(string(R.string.viewer_hidden_remove))).assertDoesNotExist()
        click(R.string.viewer_close)
        composeRule.waitUntilDoesNotExist(hasTestTag(HIDDEN_DATA_DIALOG_TAG), TIMEOUT_MS)
    }

    /** As a comment deleted a moment ago, which would stay in the file under what the save adds. */
    @Test
    fun whatAnUnsavedEditReplacedIsFoundAsAnEarlierVersion() {
        open(FakeDocument(listOf(FakePage())))
        runBlocking(Dispatchers.Main) { val _ = shown.file.edit(DocumentEdit.SetDetails("", "", "", "bees")) }
        runBlocking(Dispatchers.Main) { val _ = shown.file.edit(DocumentEdit.SetDetails("", "", "", "")) }
        openDialog()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_versions)), TIMEOUT_MS)
        kind(R.string.viewer_hidden_versions).assertIsOn().assertIsEnabled()
        click(R.string.viewer_hidden_remove)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_hidden_removed)), TIMEOUT_MS)
        assertThat(runBlocking { shown.contents.readHiddenData() }).isEmpty()
    }

    private companion object {
        const val FILE = "content://documents/hidden"
        const val BUDGET_BYTES = 32L * 1024 * 1024
        const val TIMEOUT_MS = 30_000L
        const val COMMENTS = 3
        const val LINKS = 3
    }
}
