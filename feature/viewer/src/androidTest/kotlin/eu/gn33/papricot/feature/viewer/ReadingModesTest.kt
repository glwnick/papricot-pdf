// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingColorsStore
import eu.gn33.papricot.core.settings.ReadingMode
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.PicturesDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.PageColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Reading modes chosen in the "Reading mode" sheet (ADR 0025), read from the pixels on screen: paper and what is drawn on it
 * take the mode's colors, pictures keep their own, and a scan takes the colors like any page.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReadingModesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private var store: ReadingColorsStore = ReadingColorsStore.InMemory()
    private lateinit var viewModel: ViewerViewModel
    private lateinit var reading: ReadingColorsViewModel
    private var pageCount = 0

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

    private fun open(document: FakeDocument, waitForPage: Boolean = true) {
        pageCount = document.pages.size
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        reading = ReadingColorsViewModel(store)
        composeRule.runOnIdle { viewModel.open { document.asSource("pictures.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                val colors by reading.colors.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    readingColors = colors,
                    onReadingColorsChange = reading::choose,
                )
            }
        }
        if (waitForPage) composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page, pageCount)

    /** Chooses [item] in the bar's menu, showing the bars first if they are hidden. */
    private fun chooseInMenu(item: Int) {
        if (composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isEmpty()) {
            canvas.performTouchInput { click(center) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        }
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(item)).performClick()
    }

    /** Opens the sheet from the bar's menu, chooses [mode], and closes it with back, as a reader would. */
    private fun choose(mode: Int) {
        chooseInMenu(R.string.viewer_reading_mode_menu)
        composeRule.waitUntilExactlyOneExists(hasTestTag(READING_MODE_SHEET_TAG), TIMEOUT_MS)
        composeRule.onNodeWithText(context.getString(mode)).performClick()
        composeRule.onNodeWithText(context.getString(mode)).assertIsSelected()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(hasTestTag(READING_MODE_SHEET_TAG), TIMEOUT_MS)
    }

    /** What the screen shows at [x], [y] in points on page 1, as an opaque ARGB color. */
    private fun PixelMap.at(page: Rect, x: Float, y: Float): Int =
        this[(page.left + x * page.width / PAGE_WIDTH).toInt(), (page.top + y * page.height / PAGE_HEIGHT).toInt()].toArgb()

    private fun pageOnScreen(): Rect = composeRule.onNodeWithContentDescription(pageOf(1)).fetchSemanticsNode().boundsInRoot

    /** Waits until the places on page 1 show the colors [expected] (place to color), then checks each with a clear message. */
    private fun assertShows(mode: String, expected: Map<Place, Int>) {
        fun shown(): Map<Place, Int> {
            val page = pageOnScreen()
            val pixels = composeRule.onRoot().captureToImage().toPixelMap()
            return expected.keys.associateWith { pixels.at(page, it.x, it.y) }
        }
        try {
            composeRule.waitUntil(TIMEOUT_MS) { shown().all { (place, color) -> isNear(color, expected.getValue(place)) } }
        } catch (@Suppress("SwallowedException") reportedBelow: ComposeTimeoutException) {
            // The check below says what the screen shows instead.
        }
        for ((place, color) in shown()) {
            assertWithMessage("$mode: ${place.name} shows ${hex(color)}, expected ${hex(expected.getValue(place))}")
                .that(isNear(color, expected.getValue(place))).isTrue()
        }
    }

    private fun expectedIn(colors: PageColors?): Map<Place, Int> = mapOf(
        Place.Paper to (colors?.paper ?: WHITE),
        Place.BlackMark to (colors?.ink ?: BLACK),
        Place.Photo to ORANGE,
        Place.ClippedPhoto to GREEN,
    )

    @Test
    fun eachModeColorsPaperAndInkWhilePicturesKeepTheirOwnColors() {
        open(PicturesDocument.fake)
        assertShows("original", expectedIn(null))
        choose(R.string.viewer_reading_night)
        assertShows("night", expectedIn(PageColors.NIGHT))
        choose(R.string.viewer_reading_sepia)
        assertShows("sepia", expectedIn(PageColors.SEPIA))
        choose(R.string.viewer_reading_custom)
        assertShows("custom", expectedIn(PageColors(PageColors.DEFAULT_CUSTOM.paper, PageColors.DEFAULT_CUSTOM.ink)))
        choose(R.string.viewer_reading_original)
        assertShows("original again", expectedIn(null))
        assertThat(reading.colors.value?.mode).isEqualTo(ReadingMode.Original)
    }

    @Test
    fun colorsChosenOneAfterTheOtherAllStay() {
        val stored = MutableStateFlow(ReadingColors())
        var keepingMs = 0L
        store = object : ReadingColorsStore {
            override val colors: Flow<ReadingColors> = stored

            // As the app's settings, which take a while to write their file.
            override suspend fun change(change: (ReadingColors) -> ReadingColors) {
                delay(keepingMs)
                stored.value = change(stored.value)
            }
        }
        open(PicturesDocument.fake)
        choose(R.string.viewer_reading_custom)
        keepingMs = KEEPING_MS
        chooseInMenu(R.string.viewer_reading_mode_menu)
        composeRule.waitUntilExactlyOneExists(hasTestTag(READING_MODE_SHEET_TAG), TIMEOUT_MS)
        // The ink before the settings kept the paper.
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_color_cream)).performScrollTo().performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_color_dark_blue)).performScrollTo().performClick()

        composeRule.waitUntil(TIMEOUT_MS) { stored.value.custom?.ink == DARK_BLUE }
        assertThat(stored.value.mode).isEqualTo(ReadingMode.Custom)
        assertThat(stored.value.custom?.paper).isEqualTo(CREAM)
    }

    @Test
    fun aDocumentWaitsForTheReadingColorsSoItsFirstPageIsDrawnInThem() {
        val stored = MutableSharedFlow<ReadingColors>(replay = 1)
        store = object : ReadingColorsStore {
            override val colors: Flow<ReadingColors> = stored

            override suspend fun change(change: (ReadingColors) -> ReadingColors) =
                stored.emit(change(stored.replayCache.lastOrNull() ?: ReadingColors()))
        }
        open(PicturesDocument.fake, waitForPage = false)
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.Showing }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasContentDescription(pageOf(1))).assertCountEquals(0)

        stored.tryEmit(ReadingColors(ReadingMode.Night))
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
        assertShows("night", expectedIn(PageColors.NIGHT))
    }

    @Test
    fun changingTheModeRendersNoPageAgain() {
        open(PicturesDocument.fake)
        choose(R.string.viewer_reading_night)
        assertShows("night", expectedIn(PageColors.NIGHT))
        val rendered = engine.renderRequests.size
        choose(R.string.viewer_reading_sepia)
        assertShows("sepia", expectedIn(PageColors.SEPIA))
        choose(R.string.viewer_reading_original)
        assertShows("original", expectedIn(null))
        choose(R.string.viewer_reading_night)
        assertShows("night", expectedIn(PageColors.NIGHT))
        composeRule.waitForIdle()
        assertThat(engine.renderRequests.size).isEqualTo(rendered)
    }

    @Test
    fun aScanTakesTheColorsLikeAnyPage() {
        open(FakeDocument(listOf(PicturesDocument.fake.pages[1])))
        assertShows("original", mapOf(Place.Paper to SCAN_GRAY))
        choose(R.string.viewer_reading_night)
        // The scan's light gray paper is the night's paper, nearly.
        val page = pageOnScreen()
        composeRule.waitUntil(TIMEOUT_MS) {
            PageColors.luminance(composeRule.onRoot().captureToImage().toPixelMap().at(page, Place.Paper.x, Place.Paper.y)) < DARK
        }
    }

    @Test
    fun thumbnailsKeepPicturesInTheirOwnColorsToo() {
        open(PicturesDocument.fake)
        choose(R.string.viewer_reading_night)
        assertShows("night", expectedIn(PageColors.NIGHT))
        chooseInMenu(R.string.viewer_thumbnails)
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        val thumbnail = composeRule.onNode(hasContentDescription(pageOf(1)) and hasAnyAncestor(hasTestTag(PAGE_THUMBNAILS_TAG)))

        // The share of the thumbnail's pixels near [color].
        fun share(color: Int): Float {
            val pixels = thumbnail.captureToImage().toPixelMap()
            var near = 0
            for (x in 0 until pixels.width) for (y in 0 until pixels.height) if (isNear(pixels[x, y].toArgb(), color)) near++
            return near.toFloat() / (pixels.width * pixels.height)
        }
        try {
            composeRule.waitUntil(TIMEOUT_MS) { share(ORANGE) > MIN_PHOTO_SHARE }
        } catch (@Suppress("SwallowedException") reportedBelow: ComposeTimeoutException) {
            // The check below says how much of the photo shows.
        }
        assertWithMessage("share of the thumbnail in the photo's own orange").that(share(ORANGE)).isGreaterThan(MIN_PHOTO_SHARE)
        assertWithMessage("share of the thumbnail in night paper").that(share(PageColors.NIGHT.paper)).isGreaterThan(MIN_PAPER_SHARE)
    }

    /** Places on page 1 of the pictures document, in points. */
    private enum class Place(val x: Float, val y: Float) {
        Paper(500f, 700f),
        BlackMark(120f, 490f),
        Photo(192f, 272f),
        ClippedPhoto(390f, 287f),
    }

    private fun isNear(actual: Int, expected: Int): Boolean =
        listOf(16, 8, 0).all { shift -> abs((actual shr shift and 0xFF) - (expected shr shift and 0xFF)) <= TOLERANCE }

    private fun hex(color: Int) = "#%06X".format(color and 0xFFFFFF)

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val PAGE_WIDTH = 595f
        const val PAGE_HEIGHT = 842f
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val ORANGE = 0xFFE67828.toInt()
        const val GREEN = 0xFF3CAA5A.toInt()
        const val SCAN_GRAY = 0xFFF5F5F5.toInt()
        const val CREAM = 0xFFFBF5E6.toInt()
        const val DARK_BLUE = 0xFF1B2A49.toInt()
        const val KEEPING_MS = 1_000L

        /** Below this luminance a color is dark. */
        const val DARK = 0.05

        /**
         * The least share of page 1's thumbnail the photo shows in its own colors: it covers 9% of the page, and the paper
         * most of the thumbnail; in night paper, the rest of it.
         */
        const val MIN_PHOTO_SHARE = 0.03f
        const val MIN_PAPER_SHARE = 0.3f

        /** How far a channel may be off, for the GPU's rounding. */
        const val TOLERANCE = 4
    }
}
