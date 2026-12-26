// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.SharedFiles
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
import java.io.File
import java.io.IOException
import eu.gn33.papricot.core.ui.R as UiR

/** Pages saved and shared as pictures (docs/adr/0072-pdf-to-pictures.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SavePicturesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files by lazy { MemoryFiles(folder.newFolder()) }
    private lateinit var viewModel: ViewerViewModel

    /** What was handed to Android to have the reader choose an app for it. */
    private val sent = mutableListOf<Intent>()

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

    private val shared = object : SharedFiles {
        override suspend fun newFolder(): File = folder.newFolder()

        override fun addressOf(file: File): Uri = Uri.parse("content://test/shared/${file.name}")
    }

    private val pickers = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check(contract is ActivityResultContracts.OpenDocumentTree) { "Not a picker of folders: $contract" }
                @Suppress("UNCHECKED_CAST")
                val _ = dispatchResult(requestCode, FOLDER as O)
            }
        }
    }

    private fun open(pages: Int = PAGES) {
        show(FakeDocument(List(pages) { FakePage() }))
        composeRule.setContent {
            val activity = LocalContext.current
            val chooser = object : ContextWrapper(activity) {
                override fun startActivity(intent: Intent) {
                    sent += intent
                }
            }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers, LocalContext provides chooser) {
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
            ViewerSettings(BUDGET_BYTES, folders = MemoryFolders(files), shared = shared),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("report.pdf") } }
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.Showing }
    }

    private fun string(id: Int, vararg arguments: Any) = context.getString(id, *arguments)

    private fun click(text: Int, vararg arguments: Any) =
        composeRule.onNodeWithText(string(text, *arguments)).performScrollTo().performClick()

    private fun start() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_more_options)).performClick()
        click(UiR.string.ui_tools)
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOLS_SHEET_TAG), TIMEOUT_MS)
        click(UiR.string.ui_tool_save_pictures)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_pictures_title)), TIMEOUT_MS)
    }

    private fun button(text: Int) = composeRule.onNodeWithText(string(text))

    private fun assertTold(message: String) = composeRule.waitUntilExactlyOneExists(hasText(message), TIMEOUT_MS)

    private fun written() = files.documents.keys.map { it.removePrefix("$FOLDER/") }

    /** How many pixels the picture called [name] has across. */
    private fun widthOf(name: String) =
        files.documents.getValue("$FOLDER/$name").let { BitmapFactory.decodeByteArray(it, 0, it.size) }.width

    @Test
    fun thePageOnScreenIsSavedOrThoseChosen() {
        open()
        start()
        button(R.string.viewer_pictures_save).performClick()
        assertTold(string(R.string.viewer_pictures_one_done))
        assertThat(written()).containsExactly("report - 1.jpg")
        assertThat(widthOf("report - 1.jpg")).isEqualTo(FakePage.A4.pixelWidth(150 / 72f))

        files.documents.clear()
        start()
        click(R.string.viewer_split_ranges)
        button(R.string.viewer_pictures_save).assertIsNotEnabled()
        composeRule.onNodeWithTag(PICTURES_FIELD_TAG).performTextReplacement("4-6")
        button(R.string.viewer_pictures_save).assertIsNotEnabled()
        composeRule.onNodeWithTag(PICTURES_FIELD_TAG).performTextReplacement("4-5, 2")
        click(R.string.viewer_pictures_png)
        click(R.string.viewer_pictures_print, 300)
        button(R.string.viewer_pictures_save).performClick()
        assertTold(context.resources.getQuantityString(R.plurals.viewer_export_done, 3, 3))
        assertThat(written()).containsExactly("report - 4.png", "report - 5.png", "report - 2.png")
        assertThat(widthOf("report - 4.png")).isEqualTo(FakePage.A4.pixelWidth(300 / 72f))
    }

    @Test
    fun picturesAreSharedWithTheRightToReadThem() {
        open()
        start()
        button(R.string.viewer_pictures_share).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { sent.size == 1 }
        start()
        click(R.string.viewer_pictures_all_pages)
        click(R.string.viewer_pictures_png)
        button(R.string.viewer_pictures_share).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { sent.size == 2 }
        val (one, several) = sent.map { checkNotNull(IntentCompat.getParcelableExtra(it, Intent.EXTRA_INTENT, Intent::class.java)) }
        assertThat(one.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(one.type).isEqualTo("image/jpeg")
        assertThat(several.action).isEqualTo(Intent.ACTION_SEND_MULTIPLE)
        val uris = checkNotNull(IntentCompat.getParcelableArrayListExtra(several, Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uris.map { it.lastPathSegment }).isEqualTo(List(PAGES) { "report - ${it + 1}.png" })
        val lent = checkNotNull(several.clipData)
        assertThat(List(lent.itemCount) { lent.getItemAt(it).uri }).isEqualTo(uris)
        assertThat(several.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(files.documents).isEmpty()
    }

    @Test
    fun morePicturesThanAndroidHandsOverAreOnlySaved() {
        open(pages = 501)
        start()
        button(R.string.viewer_pictures_share).assertIsEnabled()
        click(R.string.viewer_pictures_all_pages)
        button(R.string.viewer_pictures_share).assertIsNotEnabled()
        button(R.string.viewer_pictures_save).assertIsEnabled()
        composeRule.onNodeWithText(string(R.string.viewer_pictures_too_many)).assertExists()
        composeRule.onNodeWithText(string(R.string.viewer_cancel)).performClick()
    }

    private companion object {
        const val PAGES = 5
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val TIMEOUT_MS = 20_000L
        val FOLDER: Uri = Uri.parse("content://test/folder")
    }
}
