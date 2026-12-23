// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Searching the document (ADR 0022), with the fake engine. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SearchInDocumentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val restoration = StateRestorationTester(composeRule)
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel
    private lateinit var backDispatcher: OnBackPressedDispatcher
    private var leftTheViewer = 0

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
    private val field get() = composeRule.onNodeWithTag(SEARCH_FIELD_TAG)

    /** "leaf" is twice on page 1, and once on pages 9 and 15, there at the very bottom. */
    private val document = FakeDocument(
        List(PAGES) { page ->
            FakePage(
                text = when (page + 1) {
                    1 -> listOf(line("A leaf falls", 100f), line("Another Leaf", 200f))
                    9 -> listOf(line("The oak leaf here", 400f))
                    PAGES -> listOf(line("The last leaflet", 800f))
                    else -> listOf(line("Nothing on page ${page + 1}", 100f))
                },
            )
        },
    )

    private fun line(text: String, top: Float) = FakeTextRun(text, Rect(100f, top, 100f + 20f * text.length, top + 30f))

    private fun open(width: Int = PHONE) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("leaves.pdf") } }
        restoration.setContent {
            PapricotTheme {
                TestWindow(width.dp, if (width >= BESIDE) 600.dp else 800.dp, exact = width >= BESIDE) {
                    backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                    BackHandler { leftTheViewer++ }
                    val state by viewModel.state.collectAsState()
                    ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                }
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page, PAGES)

    private fun waitUntilOn(page: Int) = composeRule.waitUntil("on page $page", TIMEOUT_MS) {
        canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription] == pageOf(page)
    }

    private fun anchor() =
        composeRule.runOnIdle { checkNotNull(viewModel.state.value as? ViewerUiState.Showing).document.place.anchor }

    private fun button(label: Int) = composeRule.onNodeWithContentDescription(context.getString(label))

    private fun press(label: Int) = button(label).performSemanticsAction(SemanticsActions.OnClick)

    private fun waitUntilCounted(index: Int, count: Int) =
        composeRule.waitUntilAtLeastOneExists(hasText(context.getString(R.string.viewer_search_count, index, count)), TIMEOUT_MS)

    private fun searchFor(text: String) {
        press(R.string.viewer_search)
        field.assertIsFocused().performTextInput(text)
    }

    /** The match in the list of results that shows [text]; the page has its text too, for accessibility services. */
    private fun result(text: String) = composeRule.onNode(hasText(text) and hasAnyAncestor(hasTestTag(SEARCH_RESULTS_TAG)))

    private fun goBack() = composeRule.runOnUiThread { backDispatcher.onBackPressed() }

    private fun sendKey(code: Int, meta: Int = 0) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(KeyEvent(0, 0, action, code, 0, meta))
        }
        composeRule.waitForIdle()
    }

    @Test
    fun goingThroughTheMatchesAndBackToWhereTheReaderWas() {
        open()
        val start = anchor()
        searchFor("leaf ")
        waitUntilCounted(1, 4)
        // The first match was on screen already.
        assertThat(anchor()).isEqualTo(start)
        press(R.string.viewer_search_next)
        waitUntilCounted(2, 4)
        press(R.string.viewer_search_next)
        waitUntilOn(9)
        waitUntilCounted(3, 4)
        press(R.string.viewer_search_next)
        waitUntilOn(PAGES)
        press(R.string.viewer_search_next)
        waitUntilOn(1)
        waitUntilCounted(1, 4)
        press(R.string.viewer_search_previous)
        waitUntilOn(PAGES)

        // Back closes the search, then goes to where the reader was, then leaves the viewer.
        val backToStart = hasText(context.getString(R.string.viewer_back_to_page, "1"))
        assertThat(composeRule.onAllNodes(backToStart).fetchSemanticsNodes()).isEmpty()
        goBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(SEARCH_FIELD_TAG), TIMEOUT_MS)
        composeRule.waitUntilAtLeastOneExists(backToStart, TIMEOUT_MS)
        goBack()
        waitUntilOn(1)
        assertThat(anchor()).isEqualTo(start)
        assertThat(leftTheViewer).isEqualTo(0)
        goBack()
        assertThat(leftTheViewer).isEqualTo(1)
    }

    @Test
    fun theMatchesAreMarkedAndTheOneTheReaderIsAtStandsOut() {
        open()
        val page = { composeRule.onNodeWithContentDescription(pageOf(1)).captureToImage().toPixelMap() }
        val scale = { page().width / 595f }

        /** The paper between the letters and the lines, just inside the upper edge of the match. */
        fun colorAt(x: Float, y: Float): Color = scale().let { page()[(x * it).toInt(), (y * it).toInt()] }
        searchFor("leaf")
        waitUntilCounted(1, 4)
        composeRule.waitForIdle()
        val current = colorAt(FIRST_MATCH.x, FIRST_MATCH.y)
        val other = colorAt(SECOND_MATCH.x, SECOND_MATCH.y)
        assertThat(current).isNotEqualTo(other)
        // Both are colored: less blue than red.
        assertThat(current.red - current.blue).isGreaterThan(0.2f)
        assertThat(other.red - other.blue).isGreaterThan(0.2f)
        press(R.string.viewer_search_next)
        waitUntilCounted(2, 4)
        assertThat(colorAt(FIRST_MATCH.x, FIRST_MATCH.y)).isEqualTo(other)
        assertThat(colorAt(SECOND_MATCH.x, SECOND_MATCH.y)).isEqualTo(current)

        press(R.string.viewer_search_close)
        composeRule.waitUntilDoesNotExist(hasTestTag(SEARCH_FIELD_TAG), TIMEOUT_MS)
        assertThat(colorAt(FIRST_MATCH.x, FIRST_MATCH.y)).isNotEqualTo(other)
    }

    @Test
    fun theListShowsTheWordsAroundEachMatchAndLeadsToIt() {
        open()
        searchFor("leaf")
        waitUntilCounted(1, 4)
        press(R.string.viewer_search_results)
        result("A leaf falls").assertIsDisplayed().assertIsSelected()
        result("The oak leaf here").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntilDoesNotExist(hasTestTag(SEARCH_RESULTS_TAG), TIMEOUT_MS)
        waitUntilOn(9)
        waitUntilCounted(3, 4)
    }

    @Test
    fun onAWideScreenTheListStaysBesideTheDocumentUntilTheSearchEnds() {
        open(width = BESIDE)
        searchFor("leaf")
        waitUntilCounted(1, 4)
        press(R.string.viewer_search_results)
        result("The last leaflet").performSemanticsAction(SemanticsActions.OnClick)
        waitUntilOn(PAGES)
        result("The last leaflet").assertIsSelected()
        press(R.string.viewer_search_previous)
        waitUntilOn(9)
        result("The oak leaf here").assertIsSelected()
        press(R.string.viewer_search_close)
        composeRule.waitUntilDoesNotExist(hasTestTag(SEARCH_RESULTS_TAG), TIMEOUT_MS)
    }

    @Test
    fun matchCaseAndWholeWordsApplyAtOnce() {
        open()
        searchFor("leaf")
        waitUntilCounted(1, 4)
        press(R.string.viewer_search_options)
        val matchCase = composeRule.onNodeWithText(context.getString(R.string.viewer_search_match_case))
        val wholeWords = composeRule.onNodeWithText(context.getString(R.string.viewer_search_whole_words))
        matchCase.assertIsOff().performClick().assertIsOn()
        waitUntilCounted(1, 3)
        wholeWords.assertIsOff().performClick().assertIsOn()
        waitUntilCounted(1, 2)
        matchCase.performClick().assertIsOff()
        waitUntilCounted(1, 3)
    }

    @Test
    fun itSaysWhenNothingMatchesAndStartsAgainWhenTheTextIsCleared() {
        open()
        searchFor("zebra")
        val none = hasText(context.getString(R.string.viewer_search_none))
        composeRule.waitUntilAtLeastOneExists(none, TIMEOUT_MS)
        assertThat(
            composeRule.onAllNodes(hasContentDescription(context.getString(R.string.viewer_search_next))).fetchSemanticsNodes()
        ).isEmpty()
        press(R.string.viewer_search_clear)
        composeRule.waitUntilDoesNotExist(none, TIMEOUT_MS)
        field.assertIsFocused().performTextInput("oak")
        waitUntilCounted(1, 1)
        waitUntilOn(9)
    }

    @Test
    fun theBarsStayWhileTheReaderLooksAroundWhichPutsTheKeyboardAway() {
        open()
        searchFor("leaf")
        waitUntilCounted(1, 4)
        canvas.performTouchInput { swipeUp(durationMillis = 800) }
        composeRule.waitForIdle()
        field.assertIsDisplayed().assertIsNotFocused()
        composeRule.onNodeWithTag(SEARCH_RESULTS_BAR_TAG).assertIsDisplayed()

        field.performClick().assertIsFocused()
        canvas.performTouchInput { click(center) }
        composeRule.waitUntil(TIMEOUT_MS) { !field.fetchSemanticsNode().config[SemanticsProperties.Focused] }
        field.assertIsDisplayed()
    }

    @Test
    fun withAKeyboardEverythingHasAKey() {
        open()
        sendKey(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON)
        field.assertIsFocused().performTextInput("leaf")
        waitUntilCounted(1, 4)
        sendKey(KeyEvent.KEYCODE_ENTER)
        waitUntilCounted(2, 4)
        sendKey(KeyEvent.KEYCODE_F3)
        waitUntilCounted(3, 4)
        waitUntilOn(9)
        // Home is for the text, not for the document.
        sendKey(KeyEvent.KEYCODE_MOVE_HOME)
        waitUntilOn(9)
        sendKey(KeyEvent.KEYCODE_ENTER, KeyEvent.META_SHIFT_ON)
        waitUntilCounted(2, 4)
        sendKey(KeyEvent.KEYCODE_ESCAPE)
        composeRule.waitUntilDoesNotExist(hasTestTag(SEARCH_FIELD_TAG), TIMEOUT_MS)
        assertThat(leftTheViewer).isEqualTo(0)
        canvas.assertIsFocused()
    }

    @Test
    fun theSearchOutlivesTheScreen() {
        open()
        searchFor("leaf")
        waitUntilCounted(1, 4)
        press(R.string.viewer_search_options)
        composeRule.onNodeWithText(context.getString(R.string.viewer_search_whole_words)).performClick()
        waitUntilCounted(1, 3)
        press(R.string.viewer_search_next)
        press(R.string.viewer_search_next)
        waitUntilOn(9)
        val place = anchor()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntilAtLeastOneExists(hasText("leaf"), TIMEOUT_MS)
        waitUntilCounted(3, 3)
        assertThat(anchor()).isEqualTo(place)
        // Nothing asks for the keyboard again.
        field.assertIsNotFocused()
    }

    @Test
    fun whileItGoesOnItOffersOnlyWhatItKnows() {
        engine.beforeSearch = { if (it.value == 5) awaitCancellation() }
        open()
        searchFor("leaf")
        composeRule.waitUntilAtLeastOneExists(hasText(context.getString(R.string.viewer_search_count_running, 1, 2)), TIMEOUT_MS)
        button(R.string.viewer_search_previous).assertIsNotEnabled()
        press(R.string.viewer_search_next)
        composeRule.waitForIdle()
        button(R.string.viewer_search_next).assertIsNotEnabled()
        engine.beforeSearch = {}
        field.performTextReplacement("oak")
        waitUntilCounted(1, 1)
    }

    /** Where the reader went on their own is where they are, not where they once searched. */
    @Test
    fun aChangedSearchGoesOnFromWhereTheReaderIs() {
        open()
        searchFor("oak")
        waitUntilOn(9)
        // The search itself took them there, so more letters start again from page 1.
        field.performTextReplacement("leaf")
        waitUntilCounted(1, 4)
        waitUntilOn(1)
        press(R.string.viewer_search_next)
        press(R.string.viewer_search_next)
        waitUntilCounted(3, 4)
        waitUntilOn(9)
        press(R.string.viewer_search_options)
        composeRule.onNodeWithText(context.getString(R.string.viewer_search_whole_words)).performClick()
        waitUntilCounted(3, 3)
        waitUntilOn(9)

        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_page_scroller))
            .performSemanticsAction(SemanticsActions.SetProgress) { val _ = it(11f) }
        waitUntilOn(12)
        composeRule.onNodeWithText(context.getString(R.string.viewer_search_whole_words)).performClick()
        waitUntilCounted(4, 4)
        waitUntilOn(PAGES)
    }

    @Test
    fun aMatchOnScreenThatTheReaderWentToIsWhereTheyAre() {
        open()
        searchFor("leaf")
        waitUntilCounted(1, 4)
        press(R.string.viewer_search_next)
        waitUntilCounted(2, 4)
        press(R.string.viewer_search_options)
        composeRule.onNodeWithText(context.getString(R.string.viewer_search_whole_words)).performClick()
        waitUntilCounted(2, 3)
    }

    @Test
    fun aMatchFoundLateDoesNotTakeTheReaderAwayFromWhereTheyReadOn() {
        val rest = CompletableDeferred<Unit>()
        engine.beforeSearch = { if (it.value == 5) rest.await() }
        open()
        searchFor("oak")
        composeRule.waitUntilAtLeastOneExists(hasText(context.getString(R.string.viewer_search_running)), TIMEOUT_MS)
        canvas.performTouchInput { swipeUp(durationMillis = 800) }
        composeRule.waitForIdle()
        val place = anchor()
        rest.complete(Unit)
        waitUntilCounted(1, 1)
        composeRule.waitForIdle()
        assertThat(anchor()).isEqualTo(place)
        // It is still the one to go to first.
        press(R.string.viewer_search_next)
        waitUntilOn(9)
    }

    /** From the first page on, nothing can come before what was found. */
    @Test
    fun whileItGoesOnItSaysWhichMatchTheReaderIsAt() {
        engine.beforeSearch = { if (it.value == 12) awaitCancellation() }
        open()
        searchFor("leaf")
        fun waitForPlace(index: Int) = composeRule.waitUntilAtLeastOneExists(
            hasText(context.getString(R.string.viewer_search_count_running, index, 3)),
            TIMEOUT_MS,
        )
        waitForPlace(1)
        press(R.string.viewer_search_next)
        press(R.string.viewer_search_next)
        waitForPlace(3)
        // TalkBack hears of each match the reader goes to, but not of each page that is done.
        val spoken = context.getString(R.string.viewer_search_spoken_running, "9", "The oak leaf here")
        composeRule.onNodeWithContentDescription(spoken).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    /** As when another app opens a document while the viewer is not shown, so it never draws the time between the two. */
    @Test
    fun anotherDocumentStartsWithoutASearch() {
        open()
        searchFor("leaf")
        waitUntilCounted(1, 4)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { viewModel.open { document.asSource("other.pdf") } }
        composeRule.waitUntil(TIMEOUT_MS) { (viewModel.state.value as? ViewerUiState.Showing)?.document?.name == "other.pdf" }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitUntilAtLeastOneExists(hasText("other.pdf"), TIMEOUT_MS)
        press(R.string.viewer_search)
        assertThat(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text).isEmpty()
    }

    private companion object {
        const val PAGES = 15
        const val PHONE = 400
        const val BESIDE = 900
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024

        /** In points, between the edge and the letters of a match. */
        val FIRST_MATCH = Offset(150f, 103f)
        val SECOND_MATCH = Offset(270f, 203f)
    }
}
