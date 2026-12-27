// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.model.Rect as PageRect

/**
 * The text of the pages in the accessibility tree that TalkBack reads (ADR 0024): in reading order, with the links where they
 * are in it, to move through by word and to select.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PageTextAccessibilityTest {
    /** Before [composeRule], which starts the activity. */
    @get:Rule(order = 0)
    val accessibilityRule = ConnectedAccessibilityRule()

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    @Before
    fun emptyClipboard() = instrumentation.runOnMainSync { clipboard.setPrimaryClip(ClipData.newPlainText("", NOTHING)) }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { DOCUMENT.asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, 2)), TIMEOUT_MS)
    }

    /** The node of the active window that [matches], as accessibility services see it, once there is one. */
    private fun accessibilityNode(name: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        var found: AccessibilityNodeInfo? = null
        composeRule.waitUntil("$name in the accessibility tree", TIMEOUT_MS) {
            found = instrumentation.uiAutomation.rootInActiveWindow?.let { find(it, matches) }
            found != null
        }
        return checkNotNull(found)
    }

    private fun find(node: AccessibilityNodeInfo, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (matches(node)) return node
        return (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let { find(it, matches) } }
    }

    private fun passage(text: String) = accessibilityNode("\"$text\"") { it.text?.toString() == text }

    /**
     * What the pages say, in the order Compose gives TalkBack: page by page, each followed by what is on it, by traversal
     * index. Compose hands that order to the accessibility tree only for a real screen reader, which the emulators lack.
     */
    private fun readingOrder(): List<String> {
        fun SemanticsNode.index() = config.getOrElse(SemanticsProperties.TraversalIndex) { 0f }
        fun SemanticsNode.said() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString()
        val pages = composeRule.onAllNodes(
            hasContentDescription(PAGE_PREFIX, substring = true),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
            .filter { it.config.getOrElse(SemanticsProperties.IsTraversalGroup) { false } }
        return pages.sortedBy {
            it.index()
        }.flatMap { page -> listOfNotNull(page.said()) + page.children.sortedBy { it.index() }.mapNotNull { it.said() } }
    }

    /** In the menu, a window of Android's own. Compose, which shows it, goes on only while it is the one that waits. */
    private fun menuItem(text: String): UiObject2 {
        composeRule.waitUntil("\"$text\" in the menu", TIMEOUT_MS) { device.hasObject(By.text(text)) }
        // A touch while the menu still appears goes to the page behind it.
        device.waitForIdle()
        return device.findObject(By.text(text))
    }

    private fun copy(): String? {
        menuItem(context.getString(android.R.string.copy)).click()
        composeRule.waitUntil("a copy", TIMEOUT_MS) { copied() != NOTHING }
        return copied()
    }

    private fun copied() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    /** Moves TalkBack's cursor in [node] past the next word, as it does when it reads by words. */
    private fun nextWord(node: AccessibilityNodeInfo) {
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, AccessibilityNodeInfo.MOVEMENT_GRANULARITY_WORD)
        }
        assertThat(node.performAction(AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, arguments)).isTrue()
        composeRule.waitForIdle()
    }

    @Test
    fun theTextIsReadColumnByColumnWithEachLinkInItsPlace() {
        open()
        passage(RIGHT)
        composeRule.waitUntil("the text and the link", TIMEOUT_MS) {
            readingOrder().let { SECOND_PAGE in it && context.getString(R.string.viewer_link_to_page, "2") in it }
        }
        assertThat(readingOrder()).containsExactly(
            context.getString(R.string.viewer_page_of, 1, 2),
            LEFT,
            context.getString(R.string.viewer_link_to_page, "2"),
            RIGHT,
            context.getString(R.string.viewer_page_of, 2, 2),
            SECOND_PAGE,
        ).inOrder()
    }

    @Test
    fun aNoteCanBeAddedOnAPassage() {
        open()
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_tool_note)).performScrollTo().performClick()
        val passage = accessibilityNode("a passage to add a note on") { node ->
            node.text?.toString() == RIGHT && node.actionList.any { it.label == context.getString(R.string.viewer_place_here) }
        }
        assertThat(passage.performAction(AccessibilityNodeInfo.ACTION_CLICK)).isTrue()
        composeRule.waitUntilExactlyOneExists(hasTestTag(NOTE_FIELD_TAG), TIMEOUT_MS)
    }

    @Test
    fun talkBackMovesThroughAPassageAndAServiceCanSelectInIt() {
        open()
        val left = passage(LEFT)
        nextWord(left)
        nextWord(left)
        left.refresh()
        assertThat(left.textSelectionStart).isEqualTo(LEFT.indexOf(", first"))
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, LEFT.indexOf("line and"))
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, LEFT.indexOf(" its"))
        }
        assertThat(left.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)).isTrue()
        // The passage joins the lines; what is copied is the document's text, with its line end.
        assertThat(copy()).isEqualTo("line\nand")
    }

    @Test
    fun talkBackMovesOnFromASelectionInAPassage() {
        open()
        val left = passage(LEFT)
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, LEFT.indexOf("first"))
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, LEFT.indexOf(" line"))
        }
        assertThat(left.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)).isTrue()
        val places = List(3) {
            nextWord(left)
            left.refresh()
            left.textSelectionStart to left.textSelectionEnd
        }
        // Word by word, as in a text field, where a move gives the selection up; Compose starts from its own place.
        assertThat(places).containsExactly(
            LEFT.indexOf(" column") to LEFT.indexOf(" column"),
            LEFT.indexOf(", first") to LEFT.indexOf(", first"),
            LEFT.indexOf(" line") to LEFT.indexOf(" line"),
        ).inOrder()
    }

    @Test
    fun selectTextSelectsThePassage() {
        open()
        val right = passage(RIGHT)
        val select = right.actionList.single { it.label == context.getString(R.string.viewer_selection_passage) }
        assertThat(right.performAction(select.id)).isTrue()
        assertThat(copy()).isEqualTo(RIGHT_LINES.joinToString("\n"))
    }

    private companion object {
        const val NAME = "reading.pdf"
        const val PAGE_PREFIX = "Page "
        const val SECOND_PAGE = "The second page."
        const val NOTHING = "nothing copied"
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val LETTER = 6f
        const val HEIGHT = 12f
        const val LEADING = 14f
        val LEFT_LINES = listOf("Left column, first line", "and its second line.")
        val RIGHT_LINES = listOf("Right column, first line", "and its second line.")
        val LEFT = LEFT_LINES.joinToString(" ")
        val RIGHT = RIGHT_LINES.joinToString(" ")

        fun column(lines: List<String>, left: Float) = lines.mapIndexed { index, line ->
            val top = 100f + index * LEADING
            FakeTextRun(line, PageRect(left, top, left + line.length * LETTER, top + HEIGHT))
        }

        /** Two columns, with a link in the first, and a second page. */
        val DOCUMENT = FakeDocument(
            listOf(
                FakePage(
                    text = column(LEFT_LINES, 60f) + column(RIGHT_LINES, 320f),
                    links = listOf(Link(PageRect(60f, 100f, 120f, 112f), LinkTarget.Page(PageIndex(1)))),
                ),
                FakePage(text = column(listOf(SECOND_PAGE), 60f)),
            ),
        )
    }
}
