// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FakeTextRun
import eu.gn33.papricot.core.ui.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.model.Rect as PageRect

/** Marking for redaction, looking through the marks and applying them (docs/adr/0080-redaction.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RedactionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val bench by lazy { ToolBench(composeRule, "redaction-test") }
    private val hands = Hands(composeRule)

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() {
        hands.liftAll()
        bench.release()
    }

    private fun open(document: FakeDocument = DOCUMENT) {
        bench.open(byteArrayOf(1)) { document.asSource("report.pdf") }
        bench.openTool(Tool.Redact, hasTestTag(REDACTION_BAR_TAG))
        awaitText(R.string.viewer_redact_none)
        composeRule.waitForIdle()
    }

    private fun awaitText(id: Int) = bench.awaitText(id)

    private fun await(matcher: SemanticsMatcher) = composeRule.waitUntilExactlyOneExists(matcher, ToolBench.TIMEOUT_MS)

    private fun annotations(): List<Annotation> = runBlocking(Dispatchers.Main) {
        (0 until bench.shown.pageCount).flatMap { bench.shown.contents.notes.annotationsNow(it, bench.shown.changes.steps) }
    }

    private fun awaitMarks(count: Int): List<Annotation> {
        composeRule.waitUntil(ToolBench.TIMEOUT_MS) { annotations().count { it.content.kind == AnnotationKind.Redact } == count }
        await(hasText(marks(count)))
        composeRule.waitForIdle()
        return annotations().filter { it.content.kind == AnnotationKind.Redact }
    }

    private fun marks(count: Int) = if (count == 0) {
        bench.string(R.string.viewer_redact_none)
    } else {
        bench.context.resources.getQuantityString(R.plurals.viewer_redact_marks, count, count)
    }

    private fun textOf(page: Int): String = runBlocking(Dispatchers.Main) {
        checkNotNull(bench.shown.contents.texts.textOf(page)).text
    }

    private fun pageBounds(): Rect =
        composeRule.onNodeWithContentDescription(bench.string(R.string.viewer_page_of, 1, PAGES)).fetchSemanticsNode().boundsInRoot

    /** [x] and [y] of page 1, in points, on the screen. */
    private fun at(x: Float, y: Float): Offset = pageBounds().run { topLeft + Offset(x, y) * (width / FakePage.A4.width) }

    private fun findAndMark(words: String) {
        bench.click(R.string.viewer_redact_more)
        bench.click(R.string.viewer_redact_find_menu)
        await(hasTestTag(FIND_TO_MARK_FIELD_TAG))
        composeRule.onNodeWithTag(FIND_TO_MARK_FIELD_TAG).performTextInput(words)
        markWhatIsChosen()
    }

    private fun markWhatIsChosen() {
        val mark = hasText(bench.string(R.string.viewer_redact_mark_button)) and hasClickAction() and isEnabled()
        await(mark)
        composeRule.onNode(mark).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(FIND_TO_MARK_DIALOG_TAG), ToolBench.TIMEOUT_MS)
    }

    private fun apply() {
        await(hasTestTag(REDACTION_APPLY_TAG) and isEnabled())
        composeRule.onNodeWithTag(REDACTION_APPLY_TAG).performClick()
        await(hasTestTag(APPLY_REDACTION_DIALOG_TAG))
    }

    private fun confirmApply() {
        val inDialog = hasText(bench.string(R.string.viewer_redact_apply)) and hasClickAction() and isEnabled() and
            !hasTestTag(REDACTION_APPLY_TAG)
        await(inDialog)
        composeRule.onNode(inDialog).performClick()
        awaitText(R.string.viewer_redact_applied)
    }

    @Test
    fun textDraggedOverIsMarkedNamedAndTakenOut() {
        open()
        hands.new().stroke(FINGER, at(LEFT + 2, TOP + 6), at(LEFT + 4 * LETTER - 2, TOP + 6))
        val mark = awaitMarks(1).single()
        assertThat(mark.content.quads.single().bounds.right).isWithin(1f).of(LEFT + 4 * LETTER)
        // TalkBack hears what is under it.
        await(hasContentDescription(bench.string(R.string.viewer_redact_mark_on, "Dana")))
        assertThat(textOf(0)).contains("Dana")

        apply()
        confirmApply()
        assertThat(annotations()).isEmpty()
        assertThat(textOf(0)).doesNotContain("Dana")
        assertThat(textOf(0)).contains("Reed")
        await(hasText(marks(0)))

        // The snackbar's.
        composeRule.onNode(hasText(bench.string(R.string.viewer_undo))).performSemanticsAction(SemanticsActions.OnClick)
        val _ = awaitMarks(1)
        assertThat(textOf(0)).contains("Dana")
    }

    @Test
    fun anAreaIsMarkedAndDeletedWithTheSelectTool() {
        open()
        bench.click(R.string.viewer_redact_area)
        val page = PageRect(100f, 300f, 300f, 400f)
        hands.new().stroke(FINGER, at(page.left, page.top), at(page.right, page.bottom))
        val bounds = awaitMarks(1).single().content.bounds
        assertThat(bounds.left).isWithin(NEAR).of(page.left)
        assertThat(bounds.top).isWithin(NEAR).of(page.top)
        assertThat(bounds.right).isWithin(NEAR).of(page.right)
        assertThat(bounds.bottom).isWithin(NEAR).of(page.bottom)

        // A tap on a mark, as TalkBack makes one, selects it.
        await(hasContentDescription(bench.string(R.string.viewer_redact_mark)))
        bench.click(R.string.viewer_redact_mark)
        await(hasTestTag(ANNOTATION_MENU_TAG))
        bench.click(R.string.viewer_selection_delete)
        composeRule.waitUntil(ToolBench.TIMEOUT_MS) { annotations().isEmpty() }
    }

    @Test
    fun wordsFoundAreLookedThroughBeforeTheyAreMarked() {
        open()
        bench.click(R.string.viewer_redact_more)
        bench.click(R.string.viewer_redact_find_menu)
        await(hasTestTag(FIND_TO_MARK_FIELD_TAG))
        composeRule.onNodeWithTag(FIND_TO_MARK_FIELD_TAG).performTextInput("dana")
        val left = hasText("Dana Reed", substring = true) and isToggleable()
        await(hasText(bench.string(R.string.viewer_redact_find_pictures)))
        composeRule.onNodeWithTag(FIND_TO_MARK_LIST_TAG).performScrollToNode(left)
        composeRule.onNode(left).assertIsOn().performClick().assertIsOff()
        markWhatIsChosen()
        val marks = awaitMarks(2)
        assertThat(marks.none { it.content.bounds.top == TOP && it.content.bounds.left == LEFT }).isTrue()

        // The same again: two of them are marked already.
        findAndMark("dana")
        val _ = awaitMarks(3)
    }

    @Test
    fun patternsFindAddressesAndNumbers() {
        open()
        for (pattern in listOf(R.string.viewer_redact_find_emails, R.string.viewer_redact_find_phones, R.string.viewer_redact_find_cards)) {
            bench.click(R.string.viewer_redact_more)
            bench.click(R.string.viewer_redact_find_menu)
            bench.click(pattern)
            markWhatIsChosen()
        }
        val marks = awaitMarks(3)
        assertThat(marks.map { it.content.bounds.top }).containsExactly(TOP + STEP, TOP + 2 * STEP, TOP + 3 * STEP)
    }

    @Test
    fun wholePagesAreMarkedAndTheMarksGoneThrough() {
        open()
        bench.click(R.string.viewer_redact_more)
        bench.click(R.string.viewer_redact_pages_menu)
        await(hasTestTag(REDACT_PAGES_FIELD_TAG))
        composeRule.onNodeWithTag(REDACT_PAGES_FIELD_TAG).performTextInput("2-3")
        bench.click(R.string.viewer_redact_mark_button)
        val _ = awaitMarks(2)

        bench.click(R.string.viewer_redact_next)
        await(hasText(bench.string(R.string.viewer_search_count, 1, 2)))
        composeRule.waitUntil(ToolBench.TIMEOUT_MS) { bench.shown.contents.redactions.marks.on(1).isNotEmpty() }
        bench.click(R.string.viewer_redact_previous)
        await(hasText(bench.string(R.string.viewer_search_count, 2, 2)))

        apply()
        confirmApply()
        assertThat(textOf(1)).isEmpty()
        assertThat(textOf(2)).isEmpty()
        assertThat(textOf(0)).isNotEmpty()
    }

    @Test
    fun theSameWordsInTheTitleGoToo() {
        open()
        findAndMark("Dana Reed")
        val _ = awaitMarks(1)
        apply()
        val titles = hasText(bench.context.resources.getQuantityString(R.plurals.viewer_redact_titles, 1, 1)) and isToggleable()
        await(titles)
        composeRule.onNode(titles).assertIsOn()
        confirmApply()
        assertThat(runBlocking(Dispatchers.Main) { bench.shown.contents.readDetails() }.title.orEmpty()).doesNotContain("Dana")
    }

    /** Hidden data only goes along: what is marked goes whether or not it can be found. */
    @Test
    fun marksAreAppliedThoughHiddenDataCannotBeRead() {
        open()
        findAndMark("Dana Reed")
        val _ = awaitMarks(1)
        bench.engine.beforeHiddenData = { throw DocumentDamagedException(null) }
        apply()
        confirmApply()
        assertThat(textOf(0)).doesNotContain("Dana Reed")
    }

    @Test
    fun aSignedDocumentAsksBeforeAnythingIsMarked() {
        bench.open(byteArrayOf(1)) { DOCUMENT.copy(signatureCount = 1, signedCount = 1).asSource("report.pdf") }
        bench.openTool(Tool.Redact, hasText(bench.string(R.string.viewer_signatures_pages_text)))
        composeRule.onNodeWithTag(REDACTION_BAR_TAG).assertDoesNotExist()
        val consent = bench.shown.changes.consent
        val area = listOf(DocumentEdit.RedactionArea(PageIndex(0)))
        for (edit in listOf(DocumentEdit.MarkForRedaction(area), DocumentEdit.ApplyRedactions())) assertThat(consent.allows(edit)).isFalse()
        bench.click(R.string.viewer_signatures_pages)
        await(hasTestTag(REDACTION_BAR_TAG))
        for (edit in listOf(DocumentEdit.MarkForRedaction(area), DocumentEdit.ApplyRedactions())) assertThat(consent.allows(edit)).isTrue()
    }

    @Test
    fun aCertifiedDocumentIsNotRedacted() {
        val certified = DOCUMENT.copy(signatureCount = 1, signedCount = 1, certification = Certification.Forms)
        bench.open(byteArrayOf(1)) { certified.asSource("report.pdf") }
        bench.openTool(Tool.Redact, hasText(bench.string(R.string.viewer_signatures_pages_forbidden_title)))
        composeRule.onNodeWithTag(REDACTION_BAR_TAG).assertDoesNotExist()
    }

    @Test
    fun marksNotAppliedAreToldOfBeforeASaveAndBeforePagesLeave() {
        open()
        findAndMark("Dana Reed")
        val _ = awaitMarks(1)
        bench.click(R.string.viewer_annotate_done)
        composeRule.runOnIdle { bench.shown.file.save() }
        await(hasTestTag(MARKS_DIALOG_TAG))
        bench.click(R.string.viewer_marks_show)
        await(hasTestTag(REDACTION_BAR_TAG))
        assertThat(bench.shown.changes.editState.canUndo).isTrue()

        bench.click(R.string.viewer_annotate_done)
        bench.openTool(Tool.Split, hasTestTag(MARKS_DIALOG_TAG))
        bench.click(R.string.viewer_marks_go_on)
        await(hasText(bench.string(R.string.viewer_split_title)))
    }

    private companion object {
        const val PAGES = 3
        const val LEFT = 72f
        const val TOP = 100f
        const val LETTER = 12f
        const val STEP = 40f
        const val NEAR = 6f

        fun line(text: String, number: Int) =
            FakeTextRun(text, PageRect(LEFT, TOP + number * STEP, LEFT + text.length * LETTER, TOP + number * STEP + LETTER))

        val DOCUMENT = FakeDocument(
            pages = listOf(
                FakePage(
                    text = listOf("Dana Reed", "dana@example.com", "555-0173", "4111 1111 1111 1111")
                        .mapIndexed { index, text -> line(text, index) },
                ),
                FakePage(text = listOf(line("For Dana", 0))),
                FakePage(text = listOf(line("Nothing", 0))),
            ),
            metadata = DocumentMetadata(title = "About Dana Reed"),
        )
    }
}
