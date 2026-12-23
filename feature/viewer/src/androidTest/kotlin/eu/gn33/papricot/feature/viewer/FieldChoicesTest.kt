// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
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
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.formFieldTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/**
 * Checkboxes, radio buttons, combo and list boxes and date fields in Fill & Sign mode (docs/adr/0051-choices-and-dates.md):
 * by touch, by keyboard and as TalkBack works them, each saying its value.
 */
@RunWith(AndroidJUnit4::class)
class FieldChoicesTest {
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
        composeRule.runOnIdle { viewModel.open { CHOICES.asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(R.string.viewer_page_of, 1, 1)), TIMEOUT_MS)
        composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FILL_TOP_BAR_TAG), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aTapTurnsACheckboxOnAndOffAndTalkBackHearsWhichItIs() {
        val agree = shown(FormsDocument.AGREE)
        assertThat(toggleStateOf(agree)).isEqualTo(ToggleableState.Off)
        agree.performClick()
        composeRule.waitUntil(TIMEOUT_MS) { toggleStateOf(field(FormsDocument.AGREE)) == ToggleableState.On }
        assertThat(widget(FormsDocument.AGREE).isOn).isTrue()
        field(FormsDocument.AGREE).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { toggleStateOf(field(FormsDocument.AGREE)) == ToggleableState.Off }
        assertThat(widget(FormsDocument.AGREE).isOn).isFalse()
    }

    @Test
    fun aTapChoosesARadioButtonAndTheOthersOfItsGroupGoOff() {
        assertThat(isSelected(shown(FormsDocument.GREEN))).isTrue()
        assertThat(isSelected(shown(FormsDocument.RED))).isFalse()
        field(FormsDocument.RED).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { isSelected(field(FormsDocument.RED)) && !isSelected(field(FormsDocument.GREEN)) }
        assertThat(widget(FormsDocument.RED).isOn).isTrue()
    }

    @Test
    fun aComboBoxShowsItsOptionsAndAChoiceIsMadeAndClosesThem() {
        val country = shown(FormsDocument.COUNTRY)
        assertThat(stateOf(country)).isEqualTo("Germany")
        country.performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_CHOICES_TAG), TIMEOUT_MS)
        assertThat(isSelected(row("Germany"))).isTrue()
        row("Israel").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FIELD_CHOICES_TAG)) }
        awaitValue(FormsDocument.COUNTRY, "il")
        composeRule.waitUntil(TIMEOUT_MS) { stateOf(field(FormsDocument.COUNTRY)) == "Israel" }
    }

    @Test
    fun anEditableComboBoxTakesTextOfItsOwn() {
        shown(FormsDocument.COUNTRY).performClick()
        val other = composeRule.onNodeWithTag(FIELD_OTHER_VALUE_TAG)
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_OTHER_VALUE_TAG), TIMEOUT_MS)
        other.performTextReplacement("Portugal")
        other.performImeAction()
        awaitValue(FormsDocument.COUNTRY, "Portugal")
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FIELD_CHOICES_TAG)) }
        composeRule.waitUntil(TIMEOUT_MS) { stateOf(field(FormsDocument.COUNTRY)) == "Portugal" }
    }

    @Test
    fun aListTakingOneValueTakesTheOneChosen() {
        shown(FormsDocument.SIZE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_CHOICES_TAG), TIMEOUT_MS)
        row("Large").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { widget(FormsDocument.SIZE).chosen == listOf("Large") }
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FIELD_CHOICES_TAG)) }
    }

    @Test
    fun aListTakingSeveralStaysOpenAndEachChoiceIsAStepOfItsOwn() {
        val toppings = shown(FormsDocument.TOPPINGS)
        assertThat(stateOf(toppings)).isEqualTo("Olives, Onions")
        toppings.performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_CHOICES_TAG), TIMEOUT_MS)
        assertThat(toggleStateOf(row("Olives"))).isEqualTo(ToggleableState.On)
        row("Cheese").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { widget(FormsDocument.TOPPINGS).chosen == listOf("Cheese", "Olives", "Onions") }
        row("Olives").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { widget(FormsDocument.TOPPINGS).chosen == listOf("Cheese", "Onions") }
        assertThat(exists(hasTestTag(FIELD_CHOICES_TAG))).isTrue()
        assertThat(toggleStateOf(row("Olives"))).isEqualTo(ToggleableState.Off)
        sendKey(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FIELD_CHOICES_TAG)) }
        composeRule.waitUntil(TIMEOUT_MS) { stateOf(field(FormsDocument.TOPPINGS)) == "Cheese, Onions" }
        // Undo takes back one choice at a time.
        composeRule.onNode(hasContentDescription(context.getString(R.string.viewer_undo))).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { widget(FormsDocument.TOPPINGS).chosen == listOf("Cheese", "Olives", "Onions") }
    }

    @Test
    fun aDateFieldOpensThePickerOnItsDateAndWritesThePickedOneInItsOwnPattern() {
        val born = shown(BORN)
        assertThat(stateOf(born)).isEqualTo("07/03/2026")
        born.performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_DATE_TAG), TIMEOUT_MS)
        // A day says its whole date, "Sunday, March 15, 2026".
        composeRule.onNode(hasText("March 15", substring = true) and hasClickAction()).performClick()
        composeRule.onNode(hasText(context.getString(UiR.string.ui_ok)) and hasClickAction()).performClick()
        awaitValue(BORN, "15/03/2026")
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FIELD_DATE_TAG)) }
        // Clear empties it, Cancel leaves it as it is.
        field(BORN).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_DATE_TAG), TIMEOUT_MS)
        composeRule.onNode(hasText(context.getString(UiR.string.ui_cancel)) and hasClickAction()).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { !exists(hasTestTag(FIELD_DATE_TAG)) }
        assertThat(widget(BORN).value).isEqualTo("15/03/2026")
        field(BORN).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_DATE_TAG), TIMEOUT_MS)
        composeRule.onNode(hasText(context.getString(R.string.viewer_fill_clear)) and hasClickAction()).performClick()
        awaitValue(BORN, "")
    }

    @Test
    fun theKeyboardTurnsAndChoosesFields() {
        // A real key press leaves touch mode, where fields take no focus.
        sendKey(KeyEvent.KEYCODE_TAB)
        val agree = shown(FormsDocument.AGREE)
        agree.performSemanticsAction(SemanticsActions.RequestFocus)
        agree.assertIsFocused()
        sendKey(KeyEvent.KEYCODE_ENTER)
        composeRule.waitUntil(TIMEOUT_MS) { widget(FormsDocument.AGREE).isOn }
        val size = shown(FormsDocument.SIZE)
        size.performSemanticsAction(SemanticsActions.RequestFocus)
        sendKey(KeyEvent.KEYCODE_ENTER)
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_CHOICES_TAG), TIMEOUT_MS)
        row("Small").performSemanticsAction(SemanticsActions.RequestFocus)
        sendKey(KeyEvent.KEYCODE_ENTER)
        composeRule.waitUntil(TIMEOUT_MS) { widget(FormsDocument.SIZE).chosen == listOf("Small") }
    }

    @Test
    fun talkBackOpensEachKindByItsClickAndHearsItsKindAndValue() {
        for ((widget, kind) in listOf(
            FormsDocument.AGREE to R.string.viewer_fill_kind_checkbox,
            FormsDocument.RED to R.string.viewer_fill_kind_radio,
            FormsDocument.COUNTRY to R.string.viewer_fill_kind_choice,
            FormsDocument.TOPPINGS to R.string.viewer_fill_kind_choice,
            BORN to R.string.viewer_fill_kind_date,
        )) {
            val described = field(widget).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
            assertThat(described).containsExactly(context.getString(R.string.viewer_fill_described, widget.name, context.getString(kind)))
        }
        field(FormsDocument.AGREE).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(TIMEOUT_MS) { toggleStateOf(field(FormsDocument.AGREE)) == ToggleableState.On }
        field(FormsDocument.COUNTRY).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntilExactlyOneExists(hasTestTag(FIELD_CHOICES_TAG), TIMEOUT_MS)
        row("France").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(TIMEOUT_MS) { stateOf(field(FormsDocument.COUNTRY)) == "France" }
    }

    /** The field over the page showing [widget], once its page's fields are read. */
    private fun field(widget: FormWidget): SemanticsNodeInteraction {
        composeRule.waitUntil(TIMEOUT_MS) { exists(hasTestTag(formFieldTag(widget.id))) }
        return composeRule.onNodeWithTag(formFieldTag(widget.id))
    }

    /** [field], scrolled to be whole below the bar, where a finger can reach it. */
    private fun shown(widget: FormWidget): SemanticsNodeInteraction {
        val node = field(widget)
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
        val view = canvas.fetchSemanticsNode().boundsInRoot
        val bar = composeRule.onNodeWithTag(FILL_TOP_BAR_TAG).fetchSemanticsNode().boundsInRoot
        val area = node.fetchSemanticsNode().boundsInRoot
        val below = area.bottom - (view.bottom - view.height / 4)
        val above = area.top - (bar.bottom + view.height / 8)
        val by = if (below > 0f) below else minOf(above, 0f)
        if (by != 0f) {
            canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, by) }
            composeRule.waitForIdle()
        }
        return field(widget)
    }

    /** The row of the option shown as [label] in the sheet of choices. */
    private fun row(label: String): SemanticsNodeInteraction =
        composeRule.onNode(hasText(label) and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Role))

    private fun stateOf(node: SemanticsNodeInteraction): String? = node.fetchSemanticsNode().config.getOrNull(
        SemanticsProperties.StateDescription
    )

    private fun toggleStateOf(node: SemanticsNodeInteraction): ToggleableState? =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)

    private fun isSelected(node: SemanticsNodeInteraction): Boolean =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true

    private fun exists(matcher: SemanticsMatcher) = composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun widget(widget: FormWidget): FormWidget =
        runBlocking { sessions.single().formWidgets(PageIndex(0)) }.single { it.id == widget.id }

    private fun awaitValue(widget: FormWidget, value: String) {
        composeRule.waitUntil(TIMEOUT_MS) { widget(widget).value == value }
    }

    /** Presses and releases [code] through Android's input system, as a keyboard does. */
    private fun sendKey(code: Int) {
        val time = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0))
        instrumentation.sendKeySync(KeyEvent(time, time, KeyEvent.ACTION_UP, code, 0))
        composeRule.waitForIdle()
    }

    private companion object {
        const val NAME = "choices.pdf"

        /** A date field holding a date, in its pattern. */
        val BORN: FormWidget = FormsDocument.BORN.copy(value = "07/03/2026")

        /** One page with a field of each kind chosen in, in one column. */
        val CHOICES = FormColumns.of(
            listOf(
                listOf(
                    BORN,
                    FormsDocument.COUNTRY,
                    FormsDocument.AGREE,
                    FormsDocument.RED,
                    FormsDocument.GREEN,
                    FormsDocument.TOPPINGS,
                    FormsDocument.SIZE,
                ),
            ),
        )
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
