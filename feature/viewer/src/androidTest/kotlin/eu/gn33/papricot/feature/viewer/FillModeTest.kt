// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.FORM_FIELD_EDITOR_TAG
import eu.gn33.papricot.feature.viewer.canvas.formFieldTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Filling in the text fields of a form in Fill & Sign mode (docs/adr/0050-fill-mode.md). */
@RunWith(AndroidJUnit4::class)
class FillModeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()

    /** The fake engine, keeping the sessions it opens, so the tests can read their fields. */
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel

    private val editor get() = composeRule.onNodeWithTag(FORM_FIELD_EDITOR_TAG)

    /** The screen's layout direction, which a test may turn. */
    private var direction by mutableStateOf(LayoutDirection.Ltr)

    /** Whether the screen is shown: a test takes it away, as recreating the activity or leaving the viewer does. */
    private var shown by mutableStateOf(true)

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            BUDGET_BYTES,
        )
        composeRule.runOnIdle { viewModel.open { COLUMN.asSource(NAME) } }
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                PapricotTheme {
                    val state by viewModel.state.collectAsState()
                    if (shown) ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
                }
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, PAGES)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aDocumentWithAFormSaysSoWithOneActionIntoTheMode() {
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_form_notice)), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_form_notice_action)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FILL_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitUntil(
            TIMEOUT_MS
        ) { composeRule.onAllNodesWithTag(formFieldTag(FormsDocument.NAME.id)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theNoticeGoesWhenTheModeStartsFromTheBar() {
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_form_notice)), TIMEOUT_MS)
        start()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasText(string(R.string.viewer_form_notice))) }
    }

    @Test
    fun theNoticeGoesWhenAnnotatingStartsSoItsActionCannotStartASecondMode() {
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_form_notice)), TIMEOUT_MS)
        composeRule.onNodeWithTag(ANNOTATE_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(ANNOTATE_TOP_BAR_TAG), TIMEOUT_MS)
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasText(string(R.string.viewer_form_notice))) }
        assertThat(exists(hasTestTag(FILL_TOP_BAR_TAG))).isFalse()
    }

    @Test
    fun fillableFieldsAreMarkedAndReadOnlyOnesAreNot() {
        start()
        for (widget in FormsDocument.PAGE_ONE.filter { it.isFillable }) {
            composeRule.waitUntil(TIMEOUT_MS) { exists(hasTestTag(formFieldTag(widget.id))) }
        }
        for (widget in FormsDocument.PAGE_ONE.filterNot { it.isFillable }) {
            assertThat(exists(hasTestTag(formFieldTag(widget.id)))).isFalse()
        }
    }

    @Test
    fun aTappedTextFieldTakesTheKeyboardAndItsValueIsWrittenWhenItCloses() {
        start()
        val field = open(FormsDocument.NAME)
        val before = field.fetchSemanticsNode().boundsInRoot
        editor.assertIsFocused()
        editor.performTextInput(" Cohen")
        // Typed, not yet written: the page waits for the field to close.
        assertThat(valueOf(0, FormsDocument.NAME)).isEqualTo("Dana Levi")
        editor.performImeAction()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FORM_FIELD_EDITOR_TAG)) }
        awaitValue(0, FormsDocument.NAME, "Dana Levi Cohen")
        // The field's other widget, on page 2, holds it too, and opening the field moved nothing.
        assertThat(valueOf(1, FormsDocument.NAME_ON_PAGE_TWO)).isEqualTo("Dana Levi Cohen")
        assertThat(field.fetchSemanticsNode().boundsInRoot).isEqualTo(before)
    }

    @Test
    fun whatIsTypedIsWrittenWhenTheScreenGoesWithTheFieldOpen() {
        start()
        open(FormsDocument.NAME)
        editor.performTextReplacement("Ana")
        composeRule.runOnIdle { shown = false }
        awaitValue(0, FormsDocument.NAME, "Ana")
        // Shown again (as a new screen: what it kept goes with it here, unlike a recreated activity), the field holds it.
        composeRule.runOnIdle { shown = true }
        start()
        open(FormsDocument.NAME)
        assertThat(editorText()).isEqualTo("Ana")
    }

    @Test
    fun aFieldWhoseTextIsTurnedIsFilledInAlongIt() {
        start()
        val up = FormsDocument.UP
        composeRule.waitUntil(TIMEOUT_MS) {
            exists(hasTestTag(formFieldTag(up.id))).also { found ->
                if (!found) composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { swipeUp() }
            }
        }
        val field = open(up).fetchSemanticsNode().boundsInRoot
        // The text runs up the tall, narrow field, as the engine writes it, not across it in a tiny size.
        val editing = editor.fetchSemanticsNode().boundsInRoot
        assertThat(editing.height).isGreaterThan(editing.width * 4)
        assertThat(editing.height).isGreaterThan(field.height / 2)
        editor.performTextReplacement("Up we go")
        editor.performImeAction()
        awaitValue(1, up, "Up we go")
    }

    @Test
    fun aFieldIsLaidOutAsOnThePageInARightToLeftLayoutToo() {
        start()
        open(FormsDocument.NAME)
        val leftToRight = firstInkColumn()
        editor.performImeAction()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FORM_FIELD_EDITOR_TAG)) }
        composeRule.runOnIdle { direction = LayoutDirection.Rtl }
        open(FormsDocument.NAME)
        // A line in a right-to-left layout once scrolled from the right, past room kept there for the cursor.
        assertThat(firstInkColumn()).isEqualTo(leftToRight)
    }

    @Test
    fun aFieldClosedUnchangedWritesNothingAndUndoTakesBackAFilledValue() {
        start()
        open(FormsDocument.NAME)
        editor.performImeAction()
        composeRule.waitForIdle()
        assertThat(canUndo()).isFalse()
        open(FormsDocument.NAME)
        editor.performTextReplacement("Ana")
        editor.performImeAction()
        awaitValue(0, FormsDocument.NAME, "Ana")
        composeRule.onNode(hasContentDescription(string(R.string.viewer_undo))).performClick()
        awaitValue(0, FormsDocument.NAME, "Dana Levi")
    }

    @Test
    fun oneLineTurnsLineBreaksIntoSpacesAndSeveralKeepThem() {
        start()
        open(FormsDocument.NAME)
        editor.performTextReplacement("Dana\nLevi")
        editor.performImeAction()
        awaitValue(0, FormsDocument.NAME, "Dana Levi")
        open(FormsDocument.NOTES)
        editor.performTextReplacement("One\nTwo\nThree")
        close()
        awaitValue(0, FormsDocument.NOTES, "One\nTwo\nThree")
    }

    @Test
    fun aFieldTakesNoMoreCharactersThanItsMaximumLength() {
        start()
        open(FormsDocument.CODE)
        editor.performTextInput("345")
        editor.performTextInput("6")
        editor.performTextInput("\uD83D\uDE00")
        editor.performImeAction()
        awaitValue(0, FormsDocument.CODE, "12345")
    }

    @Test
    fun aPasteBeyondTheMaximumLengthIsCutToFit() {
        start()
        open(FormsDocument.CODE)
        editor.performTextReplacement("1234567")
        editor.performImeAction()
        awaitValue(0, FormsDocument.CODE, "12345")
    }

    @Test
    fun aValueLongerThanTheMaximumCanBeShortenedButNotLengthened() {
        start()
        open(LONG)
        editor.performTextInput("8")
        assertThat(editorText()).isEqualTo("1234567")
        // Shortened a character at a time, past the length it may not be written with, down to one it may.
        for (shorter in listOf("123456", "12345", "1234")) {
            editor.performTextReplacement(shorter)
            assertThat(editorText()).isEqualTo(shorter)
        }
        editor.performImeAction()
        awaitValue(0, LONG, "1234")
    }

    @Test
    fun aPasswordIsHiddenWhileTypedAndNeverSaidByTalkBack() {
        start()
        open(FormsDocument.PIN)
        val node = editor.fetchSemanticsNode()
        assertThat(node.config.contains(SemanticsProperties.Password)).isTrue()
        editor.performTextInput(SECRET)
        editor.performImeAction()
        awaitValue(0, FormsDocument.PIN, SECRET)
        val pin = composeRule.onNodeWithTag(formFieldTag(FormsDocument.PIN.id)).fetchSemanticsNode()
        assertThat(pin.config.getOrNull(SemanticsProperties.StateDescription)).isEqualTo(string(R.string.viewer_fill_password_filled))
        assertThat(pin.config.toString()).doesNotContain(SECRET)
    }

    @Test
    fun aFieldIsNamedByItsLabelForTalkBackWithWhatItHolds() {
        start()
        val name = awaitField(FormsDocument.NAME).fetchSemanticsNode().config
        val kind = string(R.string.viewer_fill_kind_text)
        assertThat(
            name.getOrNull(SemanticsProperties.ContentDescription)
        ).containsExactly(string(R.string.viewer_fill_described, "Your name", kind))
        assertThat(name.getOrNull(SemanticsProperties.StateDescription)).isEqualTo("Dana Levi")
        val email = awaitField(FormsDocument.EMAIL).fetchSemanticsNode().config
        val described = string(R.string.viewer_fill_described, "email", kind)
        assertThat(
            email.getOrNull(SemanticsProperties.ContentDescription)
        ).containsExactly(string(R.string.viewer_fill_required, described))
        assertThat(email.getOrNull(SemanticsProperties.StateDescription)).isEqualTo(string(R.string.viewer_fill_empty))
    }

    @Test
    fun backClosesTheFieldWrittenThenLeavesTheMode() {
        start()
        open(FormsDocument.NAME)
        editor.performTextReplacement("Ana")
        // Back hides the keyboard first, then closes the field.
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        composeRule.waitUntil(TIMEOUT_MS) {
            val _ = device.pressBack()
            !exists(hasTestTag(FORM_FIELD_EDITOR_TAG))
        }
        awaitValue(0, FormsDocument.NAME, "Ana")
        assertThat(exists(hasTestTag(FILL_TOP_BAR_TAG))).isTrue()
        val _ = device.pressBack()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FILL_TOP_BAR_TAG)) }
    }

    private fun start() {
        composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FILL_TOP_BAR_TAG), TIMEOUT_MS)
    }

    private fun awaitField(widget: FormWidget): SemanticsNodeInteraction {
        composeRule.waitUntil(TIMEOUT_MS) { exists(hasTestTag(formFieldTag(widget.id))) }
        return composeRule.onNodeWithTag(formFieldTag(widget.id))
    }

    /** Opens [widget]'s field, waiting for its editor; returns the field over the page. */
    private fun open(widget: FormWidget): SemanticsNodeInteraction {
        val field = awaitField(widget)
        field.performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FORM_FIELD_EDITOR_TAG), TIMEOUT_MS)
        composeRule.waitUntil(TIMEOUT_MS) { editor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true }
        return field
    }

    /** Closes the open field with a tap on the page beside it, where no field is: in the margin right of the field. */
    private fun close() {
        val page = composeRule.onNodeWithContentDescription(string(R.string.viewer_page_of, 1, PAGES)).fetchSemanticsNode().boundsInRoot
        val field = editor.fetchSemanticsNode().boundsInRoot
        val origin = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().boundsInRoot.topLeft
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { click(Offset(page.right - 2f, field.center.y) - origin) }
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FORM_FIELD_EDITOR_TAG)) }
    }

    /** How far into the open field, in pixels, its text starts: the first column with a dark pixel. */
    private fun firstInkColumn(): Int {
        val image = editor.captureToImage().asAndroidBitmap()
        return (0 until image.width).first { x ->
            (0 until image.height).any { y -> android.graphics.Color.luminance(image.getPixel(x, y)) < INK }
        }
    }

    private fun editorText(): String? = editor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private fun canUndo(): Boolean = composeRule.onNode(hasContentDescription(string(R.string.viewer_undo)))
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun valueOf(page: Int, widget: FormWidget): String? =
        runBlocking { sessions.single().formWidgets(PageIndex(page)) }.firstOrNull { it.id == widget.id }?.value

    private fun awaitValue(page: Int, widget: FormWidget, value: String) {
        composeRule.waitUntil(TIMEOUT_MS) { valueOf(page, widget) == value }
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val NAME = "forms.pdf"
        const val PAGES = 2
        const val SECRET = "4711"

        /** The luminance under which a pixel counts as the text's ink. */
        const val INK = 0.5f

        /** A field holding more than its maximum length, as some files do. */
        val LONG: FormWidget = FormsDocument.CODE.copy(id = WidgetId(LONG_ID), name = "long", value = "1234567", flags = FieldFlags())
        const val LONG_ID = 90

        const val COLUMN_WIDTH = 150f
        const val MARGIN = 10f
        const val GAP = 14f

        /**
         * The fixture's widgets, page by page, in one column of a page narrow enough that at its width each field has
         * room for touch areas of 48 dp, as a person zooming in on a form has; the fixture itself is as dense as a
         * real form.
         */
        val COLUMN: FakeDocument = FakeDocument(
            pages = listOf(listOf(LONG) + FormsDocument.PAGE_ONE, FormsDocument.PAGE_TWO).map { widgets ->
                var top = MARGIN
                val placed = widgets.map { widget ->
                    val width = minOf(widget.bounds.width, COLUMN_WIDTH - 2 * MARGIN)
                    widget.copy(bounds = Rect(MARGIN, top, MARGIN + width, top + widget.bounds.height)).also {
                        top += widget.bounds.height + GAP
                    }
                }
                FakePage(size = PageSize(COLUMN_WIDTH, top + MARGIN), widgets = placed)
            },
            signatureCount = FormsDocument.SIGNATURE_FIELDS,
        )
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
