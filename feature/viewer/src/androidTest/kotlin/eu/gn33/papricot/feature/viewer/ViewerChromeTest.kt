// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.withKeyDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The viewer's bars over the document: tapping, moving, TalkBack, keyboard, and the page staying in place. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ViewerChromeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel
    private var backs = 0
    private var opens = 0

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
    private val topBar get() = composeRule.onNodeWithTag(VIEWER_TOP_BAR_TAG)
    private val pageOne get() = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES))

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
        composeRule.runOnIdle { viewModel.open { FakeDocument(List(PAGES) { FakePage() }).asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = { opens++ },
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    onBack = { backs++ },
                )
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageBounds(): Rect = pageOne.fetchSemanticsNode().boundsInRoot

    private fun waitUntilBars(shown: Boolean) = composeRule.waitUntil(TIMEOUT_MS) {
        composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isNotEmpty() == shown
    }

    @Test
    fun barsShowAtFirstWithThePageBelowThem() {
        topBar.assertIsDisplayed()
        composeRule.onNodeWithText(NAME).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.viewer_page_of, 1, PAGES)).assertIsDisplayed()
        assertThat(pageBounds().top).isAtLeast(topBar.fetchSemanticsNode().boundsInRoot.bottom)
    }

    @Test
    fun aTapHidesAndShowsTheBarsAndThePageStaysInPlace() {
        val before = pageBounds()
        canvas.performTouchInput { click(center) }
        waitUntilBars(shown = false)
        composeRule.waitForIdle()
        assertThat(pageBounds()).isEqualTo(before)

        canvas.performTouchInput { click(center) }
        waitUntilBars(shown = true)
        composeRule.waitForIdle()
        assertThat(pageBounds()).isEqualTo(before)
    }

    @Test
    fun movingTheDocumentHidesTheBars() {
        canvas.performTouchInput { swipeUp(durationMillis = 800) }
        waitUntilBars(shown = false)
    }

    @Test
    fun aTapThatStopsAFlingDoesNotShowTheBars() {
        composeRule.mainClock.autoAdvance = false
        canvas.performTouchInput { swipeUp(durationMillis = 60) }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        canvas.performTouchInput { click(center) }
        composeRule.mainClock.autoAdvance = true
        waitUntilBars(shown = false)
        // Long past the double tap timeout, after which a tap would have toggled the bars.
        composeRule.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MS)
        composeRule.waitForIdle()
        assertThat(composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun talkBackTapsTheDocumentToShowAndHideTheBars() {
        val action = { canvas.fetchSemanticsNode().config[SemanticsActions.OnClick] }
        assertThat(action().label).isEqualTo(context.getString(R.string.viewer_hide_controls))
        canvas.performSemanticsAction(SemanticsActions.OnClick)
        waitUntilBars(shown = false)
        assertThat(action().label).isEqualTo(context.getString(R.string.viewer_show_controls))
        canvas.performSemanticsAction(SemanticsActions.OnClick)
        waitUntilBars(shown = true)
    }

    @Test
    fun withAKeyboardEnterOnTheDocumentShowsAndHidesTheBarsAndTheirButtonsComeFirst() {
        // A keyboard takes Android out of touch mode, where buttons take focus.
        instrumentation.setInTouchMode(false)
        try {
            canvas.requestFocus().assertIsFocused()
            canvas.performKeyInput { pressKey(Key.Enter) }
            waitUntilBars(shown = false)
            canvas.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
            waitUntilBars(shown = true)

            // Focus goes back from the document into the bar: its last button (the menu), then the bookmark, search, annotate
            // and back.
            canvas.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            val menu = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options))
            menu.assertIsFocused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            val bookmark = composeRule.onNodeWithTag(BOOKMARK_BUTTON_TAG)
            bookmark.assertIsFocused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            val search = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_search))
            search.assertIsFocused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            val annotate = composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG)
            annotate.assertIsFocused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
            composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_back)).assertIsFocused()
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }

    @Test
    fun iconButtonsHaveLabelsAndTooltipsAndAct() {
        val back = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_back))
        val search = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_search))
        val menu = composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options))

        search.performTouchInput { longClick() }
        composeRule.onNodeWithText(context.getString(R.string.viewer_search)).assertIsDisplayed()
        menu.performTouchInput { longClick() }
        composeRule.onNodeWithText(context.getString(R.string.viewer_more_options)).assertIsDisplayed()

        back.performClick()
        menu.performClick()
        // The menu's last entry, below its visible part on a small screen.
        composeRule.onNodeWithText(context.getString(R.string.viewer_open_another)).performScrollTo().performClick()
        composeRule.runOnIdle {
            assertThat(backs).isEqualTo(1)
            assertThat(opens).isEqualTo(1)
        }
    }

    private companion object {
        const val NAME = "chrome.pdf"
        const val PAGES = 12
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val DOUBLE_TAP_WAIT_MS = 1_000L
    }
}
