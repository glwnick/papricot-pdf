// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.testing.storage.MemoryFolders
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import eu.gn33.papricot.core.ui.R as UiR

/** Splitting a document into files and extracting pages from it (docs/adr/0069-extracting-and-splitting.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SplitDocumentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files by lazy { MemoryFiles(folder.newFolder()) }
    private lateinit var viewModel: ViewerViewModel

    /** What the system's pickers give next, and the name they were last asked for a file with. */
    private var picked: Uri? = FOLDER
    private var hasPicker = true
    private var askedName: String? = null

    /** Whether the picker stays open, to answer with [answer]. */
    private var waits = false
    private lateinit var answer: () -> Unit
    private val restoration = StateRestorationTester(composeRule)

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
        assertThat(files.directory.list().orEmpty()).isEmpty()
    }

    private val pickers = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                if (!hasPicker) throw ActivityNotFoundException()
                when (contract) {
                    is ActivityResultContracts.OpenDocumentTree -> Unit
                    is ActivityResultContracts.CreateDocument -> askedName = input as String
                    else -> error("Not a picker of folders: $contract")
                }
                answer = {
                    @Suppress("UNCHECKED_CAST")
                    val _ = dispatchResult(requestCode, picked as O)
                }
                if (!waits) answer()
            }
        }
    }

    private fun open(outline: List<OutlineItem> = emptyList()) {
        show(FakeDocument(List(PAGES) { FakePage() }, outline = outline))
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                PapricotTheme {
                    val state by viewModel.state.collectAsState()
                    ViewerScreen(
                        state = state,
                        onOpenClick = {},
                        onPasswordSubmit = {},
                        onPasswordCancel = {},
                        onRetry = {},
                        changeActions = (state as? ViewerUiState.Showing)?.document?.file?.actions ?: ChangeActions.None,
                    )
                }
            }
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    /** What the app holds once it started and opened [document]. */
    private fun show(document: FakeDocument) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { throw IOException("No $it") },
            files,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES, files = NewFiles(MemoryFolders(files))),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("report.pdf") } }
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.Showing }
    }

    private val showing get() = (viewModel.state.value as ViewerUiState.Showing).document

    private fun string(id: Int, vararg arguments: Any) = context.getString(id, *arguments)

    private fun page(number: Int) = composeRule.onNode(
        hasContentDescription(string(R.string.viewer_page_of, number, showing.pageCount)) and
            hasAnyAncestor(hasTestTag(ORGANIZE_GRID_TAG)),
    )

    private fun startSplitting() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(string(UiR.string.ui_tools)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOLS_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithText(string(UiR.string.ui_tool_split)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(SPLIT_CONFIRM_TAG), TIMEOUT_MS)
    }

    private fun assertTold(message: String) = composeRule.waitUntilExactlyOneExists(hasText(message), TIMEOUT_MS)

    private fun written() = files.documents.keys.map { it.removePrefix("$FOLDER/") }

    @Test
    fun everySoManyPagesAreShownByNameAndWritten() {
        open()
        startSplitting()
        composeRule.onNodeWithText("report - 1.pdf").assertExists()
        composeRule.onNodeWithTag(SPLIT_FIELD_TAG).performTextReplacement("0")
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(SPLIT_FIELD_TAG).performTextReplacement("2")
        composeRule.onNodeWithText("report - 1-2.pdf").assertExists()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.viewer_split_files, 3, 3)).assertExists()
        // There is no table of contents.
        composeRule.onNodeWithText(string(R.string.viewer_split_chapters)).assertDoesNotExist()
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).assertIsEnabled().performClick()
        assertTold(context.resources.getQuantityString(R.plurals.viewer_export_done, 3, 3))
        assertThat(written()).containsExactly("report - 1-2.pdf", "report - 3-4.pdf", "report - 5.pdf")
    }

    @Test
    fun rangesAndChaptersAreFiles() {
        open(listOf(OutlineItem("One", LinkTarget.Page(PageIndex(0))), OutlineItem("Two", LinkTarget.Page(PageIndex(3)))))
        startSplitting()
        composeRule.onNodeWithText(string(R.string.viewer_split_ranges)).performClick()
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(SPLIT_FIELD_TAG).performTextReplacement("2-3, 5")
        // Nothing is written until a folder is chosen, and the question stays.
        picked = null
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).performClick()
        assertThat(files.documents).isEmpty()
        picked = FOLDER
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).performClick()
        assertTold(context.resources.getQuantityString(R.plurals.viewer_export_done, 2, 2))
        assertThat(written()).containsExactly("report - 2-3.pdf", "report - 5.pdf")

        files.documents.clear()
        startSplitting()
        composeRule.onNodeWithText(string(R.string.viewer_split_chapters)).performClick()
        composeRule.onNodeWithTag(SPLIT_FIELD_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { files.documents.values.count { it.isNotEmpty() } == 2 }
        assertThat(written()).containsExactly("report - 1 One.pdf", "report - 2 Two.pdf")
    }

    @Test
    fun selectedPagesAreExtractedUnderANameOfTheirs() {
        open()
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        page(2).performClick()
        page(4).performClick()
        picked = Uri.parse("content://test/new.pdf")
        files.documents[picked.toString()] = ByteArray(0)
        composeRule.onNodeWithTag(ORGANIZE_EXTRACT_TAG).performClick()
        assertTold(string(R.string.viewer_export_one_done))
        assertThat(askedName).isEqualTo("report - 2+1.pdf")
        assertThat(files.documents.getValue(picked.toString())).isNotEmpty()
    }

    @Test
    fun pagesChosenBeforeAndroidStoppedTheAppAreNotTakenForOthers() {
        open()
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        page(1).performClick()
        composeRule.onNodeWithTag(ORGANIZE_DUPLICATE_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { showing.changes.editState.canUndo }
        waits = true
        picked = Uri.parse("content://test/new.pdf")
        files.documents[picked.toString()] = ByteArray(0)
        composeRule.onNodeWithTag(ORGANIZE_EXTRACT_TAG).performClick()

        // The document opened again does not have the copy yet, so its pages are not the ones chosen.
        composeRule.runOnIdle { viewModel.closeDocument() }
        show(FakeDocument(List(PAGES) { FakePage() }))
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_GRID_TAG), TIMEOUT_MS)
        composeRule.runOnIdle { answer() }
        assertTold(string(R.string.viewer_export_pages_lost))
        assertThat(files.documents).isEmpty()
    }

    @Test
    fun aFolderChosenAsTheAppWasStoppedWaitsForTheChapters() {
        val outline = listOf(OutlineItem("One", LinkTarget.Page(PageIndex(0))), OutlineItem("Two", LinkTarget.Page(PageIndex(3))))
        open(outline)
        startSplitting()
        composeRule.onNodeWithText(string(R.string.viewer_split_chapters)).performClick()
        waits = true
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).performClick()
        composeRule.runOnIdle { viewModel.closeDocument() }
        show(FakeDocument(List(PAGES) { FakePage() }, outline = outline))
        restoration.emulateSavedInstanceStateRestore()
        composeRule.runOnIdle { answer() }
        assertTold(context.resources.getQuantityString(R.plurals.viewer_export_done, 2, 2))
        assertThat(written()).containsExactly("report - 1 One.pdf", "report - 2 Two.pdf")
    }

    @Test
    fun aDeviceWithoutAPickerSaysSo() {
        open()
        hasPicker = false
        startSplitting()
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).performClick()
        assertTold(string(eu.gn33.papricot.core.ui.R.string.ui_no_picker))
        composeRule.onNodeWithTag(SPLIT_CONFIRM_TAG).assertDoesNotExist()
    }

    private companion object {
        const val PAGES = 5
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val TIMEOUT_MS = 10_000L
        val FOLDER: Uri = Uri.parse("content://test/folder")
    }
}
