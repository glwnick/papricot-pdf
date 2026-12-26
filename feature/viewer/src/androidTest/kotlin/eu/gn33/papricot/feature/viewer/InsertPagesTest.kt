// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.PictureWriter
import eu.gn33.papricot.core.storage.UnreadablePictureException
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import eu.gn33.papricot.core.ui.R as UiR

/** Putting new pages in (docs/adr/0068-inserting-pages.md): blank ones, those of another PDF and pictures. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class InsertPagesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel
    private lateinit var saves: File

    /** What the system's picker gives next. */
    private var picked: Any? = null
    private val others = HashMap<Uri, () -> DocumentSource>()

    private val document get() = (viewModel.state.value as ViewerUiState.Showing).document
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
        assertThat(saves.list().orEmpty()).isEmpty()
    }

    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                val types = when (contract) {
                    is ActivityResultContracts.OpenDocument, is ActivityResultContracts.OpenMultipleDocuments -> input as Array<*>
                    else -> error("Not a picker of documents: $contract")
                }
                assertThat(types.single()).isEqualTo(if (picked is List<*>) "image/*" else "application/pdf")
                @Suppress("UNCHECKED_CAST")
                val _ = dispatchResult(requestCode, picked as O)
            }
        }
    }

    /** Makes a page of [paper] for each picture, but for one whose address ends in "broken". */
    private val pictures = PictureWriter { pictures, paper, target, _ ->
        val broken = pictures.indexOfFirst { it.toString().endsWith("broken") }
        if (broken >= 0) throw UnreadablePictureException(broken)
        runBlocking {
            val made = FakeDocument(pictures.map { FakePage(size = paper) })
            val session = (engine.open(made.asSource(), null) as OpenResult.Opened).session
            RandomAccessFile(target, "rw").use { file ->
                session.extractPages(pictures.indices.map(::PageIndex), FileDescriptorFile(target.name, file.fd, file))
            }
            session.close()
        }
    }

    private fun open(shown: FakeDocument = FakeDocument(List(PAGES) { FakePage(size = SIZE) })) {
        saves = folder.newFolder()
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { uri -> others[uri]?.invoke() ?: throw IOException("No $uri") },
            MemoryFiles(saves),
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES, pictures = pictures),
        )
        composeRule.runOnIdle { viewModel.open { shown.asSource("pages.pdf") } }
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.Showing }
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                PapricotTheme {
                    TestWindow(400.dp, 700.dp, exact = false) {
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
        }
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_BUTTON_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_BLANK_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
    }

    private fun string(id: Int, vararg arguments: Any) = context.getString(id, *arguments)

    private fun choose(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_CONFIRM_TAG), TIMEOUT_MS)
    }

    private fun insert() = composeRule.onNodeWithTag(INSERT_CONFIRM_TAG).performClick()

    /** The pages in their order now, by the numbers they were opened with; new ones have higher ones. */
    private fun order() = composeRule.runOnIdle { document.changes.pageIds.let { ids -> List(ids.pageCount) { ids.idOf(it) + 1 } } }

    private fun assertOrder(vararg pages: Int) {
        composeRule.waitUntil("The pages are ${pages.toList()}", TIMEOUT_MS) { order() == pages.toList() }
        composeRule.waitForIdle()
    }

    private fun page(number: Int) = composeRule.onNode(
        hasContentDescription(string(R.string.viewer_page_of, number, document.pageCount)) and
            hasAnyAncestor(hasTestTag(ORGANIZE_GRID_TAG)),
    )

    private fun assertTold(message: String) {
        composeRule.waitUntilExactlyOneExists(hasText(message), TIMEOUT_MS)
        assertOrder(1, 2, 3)
        composeRule.onNodeWithTag(INSERT_PDF_TAG).assertIsEnabled()
    }

    private fun pickPdf(other: FakeDocument, name: String = "other.pdf") {
        val uri = Uri.parse("content://test/$name")
        others[uri] = { other.asSource(name) }
        picked = uri
    }

    @Test
    fun aBlankPageComesInWhereAskedAndIsSelectedAndTakenBack() {
        open()
        choose(INSERT_BLANK_TAG)
        // At first after the page the reader was on.
        insert()
        assertOrder(1, PAGES + 1, 2, 3)
        page(2).assertIsSelected()
        assertThat(composeRule.runOnIdle { document.pageSizes[1] }).isEqualTo(SIZE)
        val said = context.resources.getQuantityString(R.plurals.viewer_pages_inserted, 1, 1)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(said), TIMEOUT_MS)
        // What is selected can be moved next.
        composeRule.onNodeWithTag(ORGANIZE_MOVE_TAG).assertIsEnabled()

        composeRule.onNode(hasContentDescription(string(R.string.viewer_undo))).performClick()
        assertOrder(1, 2, 3)
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_BLANK_TAG), TIMEOUT_MS)
        choose(INSERT_BLANK_TAG)
        composeRule.onNodeWithText(string(R.string.viewer_insert_size_a4)).performClick()
        composeRule.onNodeWithText(string(R.string.viewer_pages_before)).performScrollTo().performClick()
        insert()
        composeRule.waitUntil(TIMEOUT_MS) { document.pageCount == PAGES + 1 }
        val size = composeRule.runOnIdle { document.pageSizes[0] }
        // As wide as its neighbor is.
        assertThat(size.width).isWithin(1f).of(842f)
        assertThat(size.height).isWithin(1f).of(595f)
    }

    @Test
    fun someOrAllPagesOfAPdfComeIn() {
        open()
        pickPdf(FakeDocument(List(5) { FakePage(size = PageSize(100f + it, 100f)) }))
        choose(INSERT_PDF_TAG)
        composeRule.onNodeWithText(string(R.string.viewer_insert_pdf_title, "other.pdf")).assertIsDisplayed()
        composeRule.onNodeWithTag(INSERT_RANGE_TAG).performTextInput("4-6")
        composeRule.onNodeWithTag(INSERT_CONFIRM_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(INSERT_RANGE_TAG).performTextReplacement("5, 1-2")
        composeRule.onNodeWithTag(PAGE_PLACE_FIELD_TAG).performScrollTo().performTextReplacement("3")
        insert()
        assertOrder(1, 2, 3, PAGES + 1, PAGES + 2, PAGES + 3)
        assertThat(composeRule.runOnIdle { document.pageSizes.drop(PAGES).map { it.width } }).isEqualTo(listOf(104f, 100f, 101f))

        composeRule.onNode(hasContentDescription(string(R.string.viewer_undo))).performClick()
        assertOrder(1, 2, 3)
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_PDF_TAG), TIMEOUT_MS)
        choose(INSERT_PDF_TAG)
        insert()
        composeRule.waitUntil(TIMEOUT_MS) { document.pageCount == PAGES + 5 }
    }

    @Test
    fun aProtectedPdfAsksForItsPassword() {
        open()
        pickPdf(FakeDocument(listOf(FakePage()), password = "right"), "locked.pdf")
        composeRule.onNodeWithTag(INSERT_PDF_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(string(UiR.string.ui_password_body, "locked.pdf")), TIMEOUT_MS)
        composeRule.onNode(hasSetTextAction()).performTextInput("wrong")
        composeRule.onNodeWithText(string(UiR.string.ui_password_open)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(string(UiR.string.ui_password_wrong)), TIMEOUT_MS)
        composeRule.onNode(hasSetTextAction()).performTextInput("right")
        composeRule.onNodeWithText(string(UiR.string.ui_password_open)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_CONFIRM_TAG), TIMEOUT_MS)
        // Only one page, so nothing to choose.
        composeRule.onNodeWithTag(INSERT_RANGE_TAG).assertDoesNotExist()
        insert()
        assertOrder(1, PAGES + 1, 2, 3)
    }

    @Test
    fun picturesComeInAsPagesOfTheSameSize() {
        open()
        picked = listOf(Uri.parse("content://test/one"), Uri.parse("content://test/two"))
        choose(INSERT_PICTURES_TAG)
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.viewer_insert_pictures_title, 2, 2)).assertIsDisplayed()
        insert()
        assertOrder(1, PAGES + 1, PAGES + 2, 2, 3)
        page(2).assertIsSelected()
        page(3).assertIsSelected()
        assertThat(composeRule.runOnIdle { document.pageSizes.toSet() }).containsExactly(SIZE)
    }

    @Test
    fun whatCannotComeInIsSaidAndChangesNothing() {
        open()
        picked = Uri.parse("content://test/gone")
        composeRule.onNodeWithTag(INSERT_PDF_TAG).performClick()
        assertTold(string(R.string.viewer_insert_unreadable))

        // It opens, but is no PDF.
        pickPdf(FakeDocument(listOf(FakePage()), version = null), "book.epub")
        composeRule.onNodeWithTag(INSERT_PDF_TAG).performClick()
        assertTold(string(R.string.viewer_insert_damaged, "book.epub"))

        picked = listOf(Uri.parse("content://test/one"), Uri.parse("content://test/broken"))
        choose(INSERT_PICTURES_TAG)
        insert()
        assertTold(string(R.string.viewer_insert_picture_unreadable, 2))

        // Nor is it said again to a reader who left meanwhile and comes back.
        composeRule.onNodeWithContentDescription(string(R.string.viewer_organize_done)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ORGANIZE_BUTTON_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(ORGANIZE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_PDF_TAG), TIMEOUT_MS)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.viewer_insert_picture_unreadable, 2)).assertDoesNotExist()

        // Nothing picked is nothing to say.
        picked = emptyList<Uri>()
        composeRule.onNodeWithTag(INSERT_PICTURES_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(INSERT_CONFIRM_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(INSERT_PICTURES_TAG).assertIsEnabled()
    }

    @Test
    fun whatTheReaderIsAskedStaysAsTheScreenTurnsAndGoesWhenTheyGiveUp() {
        open()
        pickPdf(FakeDocument(List(5) { FakePage() }))
        choose(INSERT_PDF_TAG)
        composeRule.onNodeWithTag(INSERT_RANGE_TAG).performTextInput("2")
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilExactlyOneExists(hasTestTag(INSERT_RANGE_TAG) and hasText("2"), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_cancel)).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(INSERT_CONFIRM_TAG), TIMEOUT_MS)
        // The other document is closed.
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 1 }
        assertOrder(1, 2, 3)
    }

    private companion object {
        val SIZE = PageSize(700f, 500f)
        const val PAGES = 3
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
    }
}
