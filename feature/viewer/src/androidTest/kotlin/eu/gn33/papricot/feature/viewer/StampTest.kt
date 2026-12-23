// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.StampPictures
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** The stamp tool of annotate mode (docs/adr/0046-outline-stamps-flattening.md). */
@RunWith(AndroidJUnit4::class)
class StampTest {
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

    /** The fake engine, keeping the sessions it opens, so the tests can read their annotations. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private var annotating by mutableStateOf(Annotating(author = AUTHOR))
    private val hands = Hands(composeRule)

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        val document = FakeDocument(listOf(FakePage()))
        composeRule.runOnIdle { viewModel.open { document.asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    annotating = annotating,
                    onAnnotatingChange = { change -> annotating = change(annotating) },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(R.string.viewer_page_of, 1, 1)), TIMEOUT_MS)
    }

    @After
    fun release() {
        hands.liftAll()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aTapPlacesTheShippedStampThereUnderTheReadersName() {
        startStampTool()
        val page = pageBounds()
        val tap = Offset(page.left + page.width * 0.5f, page.top + page.height * 0.4f)
        hands.new().tap(FINGER, tap)

        val stamp = awaitStamp().content
        assertThat(stamp.text).isEqualTo(string(R.string.viewer_stamp_approved).uppercase(Locale.getDefault()))
        assertThat(stamp.color).isEqualTo(BuiltInStamp.Approved.color)
        assertThat(stamp.author).isEqualTo(AUTHOR)
        assertCenteredOn(stamp.bounds, tap, page)
        assertThat(stamp.bounds.right - stamp.bounds.left).isEqualTo(STAMP_WIDTH)
        // The hint stays: the tool places more.
        composeRule.onNodeWithText(string(R.string.viewer_stamp_hint)).assertExists()
    }

    @Test
    fun theStampChosenInTheSheetIsKeptAndPlacedWithTheDate() {
        startStampTool()
        openSheet()
        val draft = string(R.string.viewer_stamp_draft).uppercase(Locale.getDefault())
        composeRule.onNodeWithContentDescription(draft).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.viewer_stamp_with_date)).performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { annotating.stamp == BuiltInStamp.Draft.key && annotating.stampDate }
        composeRule.onNodeWithContentDescription(draft).assertIsSelected()
        closeSheet()

        val page = pageBounds()
        hands.new().tap(FINGER, Offset(page.left + page.width * 0.5f, page.top + page.height * 0.6f))

        val stamp = awaitStamp().content
        val today = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault()).format(Date())
        assertThat(stamp.text).isEqualTo("$draft\n$today")
        assertThat(stamp.color).isEqualTo(BuiltInStamp.Draft.color)
    }

    @Test
    fun aPicturePickedIsPlacedInItsOwnProportionsAndChosenAgainInTheSheet() {
        // The system picker gives a URI; what the tool does with it is the same for any.
        val file = File(context.cacheDir, "seal.png")
        file.outputStream().use { out ->
            check(
                Bitmap.createBitmap(PICTURE_WIDTH, PICTURE_HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
                    .compress(Bitmap.CompressFormat.PNG, 100, out)
            )
        }
        val picture = StampPictures.read(context.contentResolver, Uri.fromFile(file), MAX_BYTES)
        composeRule.runOnIdle {
            val picked = (viewModel.state.value as ViewerUiState.Showing).document.pickedStamp
            picked.picture = picture
            picked.placed = true
        }
        startStampTool()
        val page = pageBounds()
        val tap = Offset(page.left + page.width * 0.5f, page.top + page.height * 0.4f)
        hands.new().tap(FINGER, tap)

        val stamp = awaitStamp().content
        assertThat(stamp.color).isNull()
        assertThat(stamp.text).isEmpty()
        assertCenteredOn(stamp.bounds, tap, page)
        val width = stamp.bounds.right - stamp.bounds.left
        val height = stamp.bounds.bottom - stamp.bounds.top
        assertThat(width / height).isWithin(RATIO_TOLERANCE).of(PICTURE_WIDTH.toFloat() / PICTURE_HEIGHT)

        // Choosing a built-in stamp leaves the picture to be chosen again.
        openSheet()
        val approved = string(R.string.viewer_stamp_approved).uppercase(Locale.getDefault())
        composeRule.onNodeWithContentDescription(approved).performScrollTo().performClick()
        val label = string(R.string.viewer_stamp_picture_label)
        composeRule.onNodeWithContentDescription(label).performScrollTo().performClick()
        composeRule.onNodeWithContentDescription(label).assertIsSelected()
        composeRule.onNodeWithTag(STAMP_PICTURE_TAG).performScrollTo().assertExists()
    }

    private fun startStampTool() {
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        // On a narrow phone the tools scroll to it.
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_stamp)).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_stamp_hint)), TIMEOUT_MS)
    }

    private fun openSheet() {
        composeRule.onNodeWithContentDescription(string(R.string.viewer_tool_style_stamp)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_stamp_with_date)), TIMEOUT_MS)
    }

    private fun closeSheet() {
        UiDevice.getInstance(instrumentation).pressBack()
        composeRule.waitUntilDoesNotExist(hasText(string(R.string.viewer_stamp_with_date)), TIMEOUT_MS)
    }

    /** That [bounds], in points, are centered on [tap] on the [page] shown, within a point. */
    private fun assertCenteredOn(bounds: eu.gn33.papricot.core.model.Rect, tap: Offset, page: Rect) {
        val scale = page.width / A4_WIDTH
        val middle = page.topLeft + Offset(bounds.left + bounds.right, bounds.top + bounds.bottom) * (scale / 2)
        assertThat((middle - tap).getDistance()).isLessThan(scale)
    }

    private fun pageBounds(): Rect =
        composeRule.onNodeWithContentDescription(string(R.string.viewer_page_of, 1, 1)).fetchSemanticsNode().boundsInRoot

    private fun annotations(): List<Annotation> = runBlocking { sessions.single().annotations(PageIndex(0)) }

    private fun awaitStamp(): Annotation {
        composeRule.waitUntil(TIMEOUT_MS) { annotations().any { it.content.kind == AnnotationKind.Stamp } }
        return annotations().single { it.content.kind == AnnotationKind.Stamp }
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "stamps.pdf"
        const val AUTHOR = "Ana"
        const val A4_WIDTH = 595f
        const val STAMP_WIDTH = 144f
        const val PICTURE_WIDTH = 300
        const val PICTURE_HEIGHT = 100
        const val RATIO_TOLERANCE = 0.01f
        const val MAX_BYTES = 4 * 1024 * 1024
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
