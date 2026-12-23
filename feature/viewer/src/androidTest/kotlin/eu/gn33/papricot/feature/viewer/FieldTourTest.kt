// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.FORM_FIELD_EDITOR_TAG
import eu.gn33.papricot.feature.viewer.canvas.formFieldTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Going through a form's fields with the bar's buttons, the keyboard and the list (docs/adr/0052-field-navigation.md). */
@RunWith(AndroidJUnit4::class)
class FieldTourTest {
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

    /** The fake engine, keeping the sessions it opens, so the tests can read their fields. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private val editor get() = composeRule.onNodeWithTag(FORM_FIELD_EDITOR_TAG)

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
        composeRule.runOnIdle { viewModel.open { FormColumns.of(PAGES).asSource("tour.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        await(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES.size)))
        composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
        await(hasTestTag(FIELDS_BAR_TAG))
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun nextGoesThroughEveryFieldEachInSightAndSaysWhenThereAreNoMore() {
        for (field in PAGES.flatten().filter { it.isFillable }) {
            press(R.string.viewer_fields_next)
            awaitAt(field)
            if (field in TEXTS) {
                awaitEditing(field)
                editor.performTextReplacement("In ${field.name}")
            } else {
                composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FORM_FIELD_EDITOR_TAG)) }
            }
            assertInSight(field)
        }
        // Each was written as the reader went on.
        for (field in TEXTS) awaitValue(field, "In ${field.name}")
        press(R.string.viewer_fields_next)
        await(hasText(context.getString(R.string.viewer_fields_no_more)))
        assertThat(isEnabled(R.string.viewer_fields_next)).isFalse()
        // Back is the last field again, not the one before it.
        press(R.string.viewer_fields_previous)
        awaitAt(LAST)
        press(R.string.viewer_fields_previous)
        awaitEditing(FAR)
        assertThat(editorText()).isEqualTo("In ${FAR.name}")
    }

    @Test
    fun theKeyboardsNextGoesToTheNextField() {
        press(R.string.viewer_fields_next)
        awaitEditing(FormsDocument.NAME)
        editor.performTextReplacement("Ana")
        editor.performImeAction()
        awaitEditing(FormsDocument.EMAIL)
        awaitValue(FormsDocument.NAME, "Ana")
    }

    @Test
    fun tabAndShiftTabGoThroughTheFieldsAndPastTheEndsToTheBar() {
        tabTo { editorIs(FormsDocument.NAME) }
        key(KeyEvent.KEYCODE_TAB)
        awaitEditing(FormsDocument.EMAIL)
        key(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        awaitEditing(FormsDocument.NAME)
        key(KeyEvent.KEYCODE_TAB)
        awaitEditing(FormsDocument.EMAIL)
        // A checkbox takes the focus, and Enter turns it.
        key(KeyEvent.KEYCODE_TAB)
        await(hasTestTag(formFieldTag(FormsDocument.AGREE.id)) and isFocused())
        key(KeyEvent.KEYCODE_ENTER)
        awaitValue(FormsDocument.AGREE, "Yes")
        key(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        awaitEditing(FormsDocument.EMAIL)
        key(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        awaitEditing(FormsDocument.NAME)
        key(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        await(hasAnyDone() and isFocused())
        // There, Tab goes on through the bar as everywhere else.
        assertThat(exists(hasTestTag(FORM_FIELD_EDITOR_TAG))).isFalse()
    }

    @Test
    fun theListShowsEveryFieldTheRequiredOnesStillEmptyAndGoesToTheOneChosen() {
        press(R.string.viewer_fields)
        await(hasTestTag(FIELD_LIST_TAG))
        await(hasText("Your name") and hasClickAction())
        await(hasText(context.getString(R.string.viewer_fields_required_empty), substring = true) and hasText("email"))
        await(hasText(context.getString(R.string.viewer_fields_missing, 1)))
        composeRule.onNodeWithTag(FIELD_LIST_MISSING_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasText("Your name") and hasClickAction()) }
        composeRule.onNodeWithTag(FIELD_LIST_MISSING_TAG).performClick()
        await(hasText("far") and hasClickAction())
        composeRule.onNode(hasText("far") and hasClickAction()).performClick()
        awaitEditing(FAR)
        assertInSight(FAR)
    }

    private fun press(label: Int) = composeRule.onNode(button(label)).performClick()

    /** A button of the bar: its label is on its icon, whose parent takes the click. */
    private fun button(label: Int) = hasContentDescription(context.getString(label)) and hasClickAction()

    private fun hasAnyDone() = button(R.string.viewer_fill_done)

    private fun isEnabled(label: Int) =
        composeRule.onNode(button(label)).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null

    /** Waits until the bar names [widget]. */
    private fun awaitAt(widget: FormWidget) = await(hasText(widget.label.ifEmpty { widget.name }) and isInBar())

    private fun isInBar() = SemanticsMatcher("says where the reader is") { it.config.contains(SemanticsProperties.LiveRegion) }

    private fun awaitEditing(widget: FormWidget) = composeRule.waitUntil(TIMEOUT_MS) { editorIs(widget) }

    private fun editorIs(widget: FormWidget): Boolean {
        val label = widget.label.ifEmpty { widget.name }
        return exists(hasTestTag(FORM_FIELD_EDITOR_TAG) and hasContentDescription(label) and isFocused())
    }

    private fun editorText() = editor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    /** The whole field is between the bars, above the keyboard. */
    private fun assertInSight(widget: FormWidget) {
        val tag = hasTestTag(formFieldTag(widget.id))
        await(tag)
        composeRule.waitUntil(TIMEOUT_MS) {
            val field = composeRule.onNode(tag).fetchSemanticsNode().boundsInRoot
            val top = composeRule.onNodeWithTag(FILL_TOP_BAR_TAG).fetchSemanticsNode().boundsInRoot.bottom
            val bottom = composeRule.onNodeWithTag(FIELDS_BAR_TAG).fetchSemanticsNode().boundsInRoot.top
            field.height > 0 && field.top >= top - 1 && field.bottom <= bottom + 1
        }
    }

    /** Presses Tab until [there]: the first one may only leave touch mode. */
    private fun tabTo(there: () -> Boolean) {
        repeat(2) {
            if (!there()) key(KeyEvent.KEYCODE_TAB)
            composeRule.waitForIdle()
        }
        composeRule.waitUntil(TIMEOUT_MS) { there() }
    }

    private fun key(code: Int, meta: Int = 0) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(KeyEvent(0, 0, action, code, 0, meta))
        }
        composeRule.waitForIdle()
    }

    private fun await(matcher: SemanticsMatcher) = composeRule.waitUntil(TIMEOUT_MS) { exists(matcher) }

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun awaitValue(widget: FormWidget, value: String) = composeRule.waitUntil(TIMEOUT_MS) {
        val page = PAGES.indexOfFirst { widgets -> widgets.any { it.id == widget.id } }
        runBlocking { sessions.single().formWidgets(PageIndex(page)) }.single { it.id == widget.id }.value == value
    }

    private companion object {
        /** A text field pages after the others. */
        val FAR: FormWidget = FormsDocument.CITY.copy(id = WidgetId(91), name = "far", value = "")
        val LAST: FormWidget = FormsDocument.SIZE

        /** Fields on the first and the last page, a read-only one among them, and tall pages without any in between. */
        val PAGES: List<List<FormWidget>> = listOf(
            listOf(FormsDocument.NAME, FormsDocument.ID, FormsDocument.EMAIL, FormsDocument.AGREE),
            List(12) { FormsDocument.ID.copy(id = WidgetId(100 + it), name = "id $it") },
            emptyList(),
            List(12) { FormsDocument.ID.copy(id = WidgetId(200 + it), name = "id 2 $it") } + listOf(FAR, LAST),
        )

        /** The fields that open to be typed in, in the form's order. */
        val TEXTS = listOf(FormsDocument.NAME, FormsDocument.EMAIL, FAR)
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
