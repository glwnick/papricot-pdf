// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.ContentsDocument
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
import eu.gn33.papricot.core.ui.R as UiR

/** The table of contents, links on pages, the way back and the confirmation (ADR 0021), with the fake engine. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OutlineAndLinksTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    /** What the viewer asked Android to open; nothing really opens. */
    private val opened = mutableListOf<Intent>()
    private var leftTheViewer = 0
    private lateinit var backDispatcher: OnBackPressedDispatcher

    private val canvas get() = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)

    /** What Android answers instead of opening anything. */
    private var refusal: RuntimeException? = null

    private inner class Recording(base: Context) : ContextWrapper(base) {
        override fun startActivity(intent: Intent) {
            refusal?.let { throw it }
            opened += intent
        }

        override fun startActivity(intent: Intent, options: Bundle?) = startActivity(intent)
    }

    private fun open(document: FakeDocument = ContentsDocument.fake, width: Int = PHONE) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource("contents.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                TestWindow(width.dp, if (width >= BESIDE) 600.dp else 800.dp, exact = width >= BESIDE) {
                    CompositionLocalProvider(LocalContext provides Recording(LocalContext.current)) {
                        backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                        BackHandler { leftTheViewer++ }
                        val state by viewModel.state.collectAsState()
                        ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                    }
                }
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1, document.pages.size)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageOf(page: Int, count: Int = ContentsDocument.PAGE_COUNT) = context.getString(R.string.viewer_page_of, page, count)

    private fun shownPage() = canvas.fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun waitUntilOn(page: Int) = composeRule.waitUntil("on page $page", TIMEOUT_MS) { shownPage() == pageOf(page) }

    private fun anchor() =
        composeRule.runOnIdle { checkNotNull(viewModel.state.value as? ViewerUiState.Showing).document.place.anchor }

    private fun press(text: Int) = composeRule.onNodeWithText(context.getString(text)).performSemanticsAction(SemanticsActions.OnClick)

    private fun sendKey(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        composeRule.waitForIdle()
    }

    // Table of contents

    private fun openOutline() {
        val menu = context.getString(R.string.viewer_more_options)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(menu), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(menu).performSemanticsAction(SemanticsActions.OnClick)
        press(R.string.viewer_outline)
        composeRule.waitForIdle()
    }

    private fun showOutline() {
        openOutline()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OUTLINE_TAG), TIMEOUT_MS)
    }

    private fun entry(title: String) = composeRule.onNode(hasText(title) and hasAnyAncestor(hasTestTag(OUTLINE_TAG)))

    private fun assertOnlySelected(title: String) {
        entry(title).assertIsSelected()
        selectedEntries().assertCountEquals(1)
    }

    private fun assertNoneSelected() {
        selectedEntries().assertCountEquals(0)
    }

    private fun selectedEntries() = composeRule.onAllNodes(
        hasAnyAncestor(hasTestTag(OUTLINE_TAG)) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
    )

    private fun goesToASectionAndCloses(width: Int) {
        open(width = width)
        showOutline()
        // On the first page, before any section.
        assertNoneSelected()
        entry("2.1 Details").performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OUTLINE_TAG), TIMEOUT_MS)
        waitUntilOn(4)
        // It is a place the reader chose: back leaves the document, as it does after "Go to page".
        composeRule.onNode(hasText(backTo(1))).assertDoesNotExist()

        composeRule.waitUntilDoesNotExist(hasContentDescription(context.getString(R.string.viewer_more_options)), TIMEOUT_MS)
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        showOutline()
        assertOnlySelected("2.1 Details")
    }

    @Test
    fun onPhonesAnEntryGoesToItsSectionAndClosesTheSheet() = goesToASectionAndCloses(PHONE)

    @Test
    fun onMediumWindowsAnEntryGoesToItsSectionAndClosesTheSideSheet() = goesToASectionAndCloses(width = 700)

    @Test
    fun besideTheDocumentItStaysAndFollowsTheReader() {
        open(width = BESIDE)
        showOutline()
        entry("2.1.1 A figure").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertOnlySelected("2.1.1 A figure")
        canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, -FAR_PX) }
        composeRule.waitForIdle()
        assertNoneSelected()
        // At the end, the last pages show from their top, which is before the figure.
        canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, FAR_PX) }
        composeRule.waitForIdle()
        assertOnlySelected("2.1 Details")
    }

    @Test
    fun thumbnailsAndTheTableOfContentsTakeEachOthersPlace() {
        open(width = BESIDE)
        showOutline()
        composeRule.onNodeWithContentDescription(
            context.getString(R.string.viewer_more_options)
        ).performSemanticsAction(SemanticsActions.OnClick)
        press(R.string.viewer_thumbnails)
        composeRule.waitUntilExactlyOneExists(hasTestTag(PAGE_THUMBNAILS_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(OUTLINE_TAG).assertDoesNotExist()
        showOutline()
        composeRule.onNodeWithTag(PAGE_THUMBNAILS_TAG).assertDoesNotExist()
    }

    @Test
    fun sectionsOpenAndCloseAndStayThatWay() {
        open()
        showOutline()
        entry("2.1.1 A figure").assertIsDisplayed()
        val top = composeRule.onNodeWithTag(OUTLINE_TAG).fetchSemanticsNode().positionInWindow.y
        // Half of the screen, also if the table of contents took its time.
        assertThat(top).isGreaterThan(composeRule.onNode(isDialog()).fetchSemanticsNode().size.height / 3f)
        val close = context.getString(R.string.viewer_outline_close, METHODS)
        composeRule.onNodeWithContentDescription(close).performClick()
        assertThat(composeRule.onNodeWithTag(OUTLINE_TAG).fetchSemanticsNode().positionInWindow.y).isEqualTo(top)
        entry("2.1 Details").assertDoesNotExist()
        entry("2.1.1 A figure").assertDoesNotExist()
        entry("1.1 Purpose").assertIsDisplayed()

        sendKey(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(hasTestTag(OUTLINE_TAG), TIMEOUT_MS)
        showOutline()
        entry("2.1 Details").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_outline_open, METHODS)).performClick()
        entry("2.1 Details").assertIsDisplayed()
        assertThat(leftTheViewer).isEqualTo(0)
    }

    @Test
    fun ofSectionsThatStartTogetherTheChosenOneIsMarked() {
        val start = LinkTarget.Page(PageIndex(3))
        open(linkedPages().copy(outline = listOf("First", "Second", "Third").map { OutlineItem(it, start) }))
        showOutline()
        entry("Second").performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OUTLINE_TAG), TIMEOUT_MS)
        waitUntilOn(4)
        composeRule.waitUntilDoesNotExist(hasContentDescription(context.getString(R.string.viewer_more_options)), TIMEOUT_MS)
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        showOutline()
        assertOnlySelected("Second")
    }

    @Test
    fun theSectionInAClosedOneMarksTheClosedOne() {
        open(width = BESIDE)
        showOutline()
        entry("2.1.1 A figure").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(
            context.getString(R.string.viewer_outline_close, METHODS)
        ).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertOnlySelected(METHODS)
    }

    @Test
    fun aDocumentWithoutOneSaysSo() {
        open(FakeDocument(List(ContentsDocument.PAGE_COUNT) { FakePage() }))
        openOutline()
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(R.string.viewer_outline_none)), TIMEOUT_MS)
    }

    // Links on pages

    private fun linkTo(page: Int) = hasContentDescription(context.getString(R.string.viewer_link_to_page, page.toString()))

    private fun linkTo(address: String) = hasContentDescription(context.getString(R.string.viewer_link_to_address, address))

    private fun tap(link: SemanticsMatcher) {
        composeRule.waitUntilExactlyOneExists(link, TIMEOUT_MS)
        composeRule.onNode(link).performClick()
        composeRule.waitForIdle()
    }

    private fun backTo(page: Int) = context.getString(R.string.viewer_back_to_page, page.toString())

    @Test
    fun aLinkGoesToItsPlaceAndTheButtonLeadsBack() {
        open()
        val start = anchor()
        tap(linkTo(page = 3))
        waitUntilOn(3)
        composeRule.onNodeWithText(backTo(1)).assertIsDisplayed().performClick()
        waitUntilOn(1)
        assertThat(anchor()).isEqualTo(start)
        composeRule.waitUntilDoesNotExist(hasText(backTo(1)), TIMEOUT_MS)
        assertThat(leftTheViewer).isEqualTo(0)
    }

    @Test
    fun theSystemsBackRetracesTheLinksAndThenLeaves() {
        open(linkedPages())
        tap(linkTo(page = 2))
        composeRule.waitUntilExactlyOneExists(linkTo(page = 3), TIMEOUT_MS)
        tap(linkTo(page = 3))
        composeRule.waitUntilExactlyOneExists(hasText(backTo(2)), TIMEOUT_MS)
        back()
        composeRule.waitUntilExactlyOneExists(hasText(backTo(1)), TIMEOUT_MS)
        back()
        waitUntilOn(1)
        assertThat(leftTheViewer).isEqualTo(0)
        back()
        assertThat(leftTheViewer).isEqualTo(1)
    }

    /** The system's back, without a key: Android 9 gives those to its own window once the bars are hidden. */
    private fun back() {
        composeRule.runOnUiThread { backDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun theButtonGoesWhenTheReaderMovesOnAndComesBackWithTheBars() {
        open()
        tap(linkTo(page = 3))
        composeRule.waitUntilExactlyOneExists(hasText(backTo(1)), TIMEOUT_MS)
        canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, STEP_PX) }
        composeRule.waitUntilDoesNotExist(hasText(backTo(1)), TIMEOUT_MS)
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        composeRule.waitUntilExactlyOneExists(hasText(backTo(1)), TIMEOUT_MS)
    }

    @Test
    fun aTapThatStopsAFlingFollowsNoLink() {
        val everywhere = Rect(0f, 0f, TALL.width, TALL.height)
        val link = Link(everywhere, LinkTarget.Page(PageIndex(ContentsDocument.PAGE_COUNT - 1)))
        open(FakeDocument(List(ContentsDocument.PAGE_COUNT) { FakePage(size = TALL, links = listOf(link)) }))
        val last = linkTo(page = ContentsDocument.PAGE_COUNT)
        composeRule.waitUntilExactlyOneExists(last, TIMEOUT_MS)

        composeRule.mainClock.autoAdvance = false
        canvas.performTouchInput { swipe(Offset(centerX, height * 0.7f), Offset(centerX, height * 0.4f), durationMillis = 60) }
        composeRule.mainClock.advanceTimeBy(100)
        val moving = anchor()
        composeRule.mainClock.advanceTimeBy(50)
        assertThat(anchor()).isNotEqualTo(moving)
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        // The drag began on the link, and only scrolled too.
        assertThat(shownPage()).isEqualTo(pageOf(1))

        // The bars come back first: a link this large leaves no other place to tap for them.
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        waitUntilOn(ContentsDocument.PAGE_COUNT)
    }

    @Test
    fun aLinkAllOverThePageStillLetsTheBarsBack() {
        fun everywhere(page: Int) = Link(Rect(0f, 0f, TALL.width, TALL.height), LinkTarget.Page(PageIndex(page)))
        val pages =
            List(ContentsDocument.PAGE_COUNT) { FakePage(size = TALL, links = listOf(everywhere((it + 1) % ContentsDocument.PAGE_COUNT))) }
        open(FakeDocument(pages))
        val menu = hasContentDescription(context.getString(R.string.viewer_more_options))
        composeRule.waitUntilExactlyOneExists(linkTo(page = 2), TIMEOUT_MS)
        tap(linkTo(page = 2))
        waitUntilOn(2)
        composeRule.waitUntilDoesNotExist(menu, TIMEOUT_MS)
        composeRule.waitUntilExactlyOneExists(linkTo(page = 3), TIMEOUT_MS)

        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        composeRule.waitUntilExactlyOneExists(menu, TIMEOUT_MS)
        assertThat(shownPage()).isEqualTo(pageOf(2))
        canvas.performTouchInput { click(Offset(centerX, centerY)) }
        waitUntilOn(3)
    }

    @Test
    fun aPinchWithOneFingerStillOnALinkOnlyZooms() {
        open(FakeDocument(List(ContentsDocument.PAGE_COUNT) { FakePage(size = TALL, links = listOf(bandLink())) }))
        val link = linkTo(page = 3)
        composeRule.waitUntilExactlyOneExists(link, TIMEOUT_MS)
        val zoom = anchor().zoom
        val finger = composeRule.onNode(link).fetchSemanticsNode().boundsInRoot.center -
            canvas.fetchSemanticsNode().boundsInRoot.topLeft
        canvas.performTouchInput {
            down(0, finger)
            down(1, finger + Offset(0f, 200f))
            repeat(10) {
                updatePointerBy(1, Offset(0f, 30f))
                move()
            }
            up(1)
            up(0)
        }
        composeRule.waitForIdle()
        assertThat(anchor().zoom).isGreaterThan(zoom)
        assertThat(shownPage()).isEqualTo(pageOf(1))
        composeRule.onNode(hasText(backTo(1))).assertDoesNotExist()
    }

    /** At the top of a tall page, a little higher than a finger. */
    private fun bandLink(top: Float = 40f) = Link(Rect(50f, top, 500f, top + 60f), LinkTarget.Page(PageIndex(2)))

    @Test
    fun aLinkThatGetsTheFocusComesIntoViewAndLosesItWhenItLeaves() {
        // Far below the screen, on the page that fills it.
        open(FakeDocument(List(ContentsDocument.PAGE_COUNT) { FakePage(size = TALL, links = listOf(bandLink(), bandLink(FAR_DOWN))) }))
        val links = composeRule.onAllNodes(linkTo(page = 3))
        composeRule.waitUntil(TIMEOUT_MS) { links.fetchSemanticsNodes().size == 2 }
        sendKey(KeyEvent.KEYCODE_TAB)
        links[1].performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        links[1].assertIsFocused()
        val view = canvas.fetchSemanticsNode().boundsInRoot
        val shown = links[1].fetchSemanticsNode().boundsInRoot
        assertThat(shown.height).isGreaterThan(0f)
        assertThat(shown.top).isAtLeast(view.top)
        assertThat(shown.bottom).isLessThan(view.bottom)

        // Out of view again, while its page stays.
        canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, view.height) }
        composeRule.waitForIdle()
        assertThat(shownPage()).isEqualTo(pageOf(1))
        canvas.assertIsFocused()
    }

    @Test
    fun theKeyboardReachesLinksAndTheDocumentsKeysGoOnWorking() {
        open()
        val link = linkTo(page = 3)
        composeRule.waitUntilExactlyOneExists(link, TIMEOUT_MS)
        // A real key press leaves touch mode, where links take no focus.
        sendKey(KeyEvent.KEYCODE_TAB)
        composeRule.onNode(link).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNode(link).assertIsFocused()
        sendKey(KeyEvent.KEYCODE_ENTER)
        waitUntilOn(3)
        canvas.assertIsFocused()
    }

    // Addresses

    private fun assertAskedAbout(address: String) {
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(UiR.string.ui_link_title)), TIMEOUT_MS)
        composeRule.onNodeWithText(address).assertIsDisplayed()
        assertThat(opened).isEmpty()
    }

    @Test
    fun anAddressOpensOnlyAfterOpen() {
        open()
        tap(linkTo(ContentsDocument.WEB_ADDRESS))
        assertAskedAbout(ContentsDocument.WEB_ADDRESS)
        press(UiR.string.ui_cancel)
        composeRule.waitUntilDoesNotExist(isDialog(), TIMEOUT_MS)
        assertThat(opened).isEmpty()

        tap(linkTo(ContentsDocument.WEB_ADDRESS))
        sendKey(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(isDialog(), TIMEOUT_MS)
        assertThat(opened).isEmpty()

        tap(linkTo(ContentsDocument.WEB_ADDRESS))
        press(UiR.string.ui_link_open)
        composeRule.waitUntilDoesNotExist(isDialog(), TIMEOUT_MS)
        val intent = opened.single()
        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.dataString).isEqualTo(ContentsDocument.WEB_ADDRESS)
        assertThat(intent.categories).containsExactly(Intent.CATEGORY_BROWSABLE)
        assertThat(shownPage()).isEqualTo(pageOf(1))
    }

    @Test
    fun anAppThatMayNotBeStartedIsNoCrash() {
        refusal = SecurityException("Permission Denial: starting Intent")
        open()
        tap(linkTo(ContentsDocument.WEB_ADDRESS))
        press(UiR.string.ui_link_open)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(UiR.string.ui_link_no_app)), TIMEOUT_MS)
    }

    @Test
    fun talkBackReadsTheAddressThatOpens() {
        // Shown as written, the text after the invisible character would run the other way.
        val disguised = Link(Rect(100f, 100f, 400f, 130f), LinkTarget.External("https://example.org/\u202Egpj.exe"))
        open(FakeDocument(List(ContentsDocument.PAGE_COUNT) { FakePage(links = if (it == 0) listOf(disguised) else emptyList()) }))
        composeRule.waitUntilExactlyOneExists(linkTo("https://example.org/%E2%80%AEgpj.exe"), TIMEOUT_MS)
    }

    @Test
    fun copyingAnAddressOpensNothing() {
        open()
        tap(linkTo(ContentsDocument.WEB_ADDRESS))
        press(UiR.string.ui_link_copy)
        composeRule.waitUntilDoesNotExist(isDialog(), TIMEOUT_MS)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        composeRule.waitUntil(TIMEOUT_MS) {
            clipboard.primaryClip?.getItemAt(0)?.text?.toString() == ContentsDocument.WEB_ADDRESS
        }
        assertThat(opened).isEmpty()
    }

    @Test
    fun anAddressThatRunsCodeCannotBeOpened() {
        open()
        tap(linkTo("javascript:alert(1)"))
        composeRule.onNodeWithText(context.getString(UiR.string.ui_link_blocked_title)).assertIsDisplayed()
        composeRule.onNodeWithText("javascript:alert(1)").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(UiR.string.ui_link_open)).assertDoesNotExist()
        press(UiR.string.ui_close)
        composeRule.waitUntilDoesNotExist(isDialog(), TIMEOUT_MS)
        assertThat(opened).isEmpty()
    }

    @Test
    fun anAddressInTheTableOfContentsAsksToo() {
        open()
        showOutline()
        entry("Website").performClick()
        assertAskedAbout(ContentsDocument.WEB_ADDRESS)
        press(UiR.string.ui_link_open)
        composeRule.waitUntil(TIMEOUT_MS) { opened.size == 1 }
        assertThat(opened.single().dataString).isEqualTo(ContentsDocument.WEB_ADDRESS)
    }

    /** Each page links to the next. */
    private fun linkedPages() = FakeDocument(
        List(ContentsDocument.PAGE_COUNT) { page ->
            val next = LinkTarget.Page(PageIndex((page + 1) % ContentsDocument.PAGE_COUNT))
            FakePage(links = listOf(Link(Rect(100f, 100f, 400f, 130f), next)))
        },
    )

    private companion object {
        const val METHODS = "2 Methods – Überblick"
        const val PHONE = 400
        const val BESIDE = 1000
        const val STEP_PX = 400f
        const val FAR_PX = 50_000f

        /** In points, further down a page than a phone shows and nearer than its links are kept for. */
        const val FAR_DOWN = 1_300f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024

        /** Much taller than any screen, so a fling stays on one page. */
        val TALL = PageSize(595f, 8_000f)
    }
}
