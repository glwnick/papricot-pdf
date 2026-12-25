// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * How every [DocumentEngine] reads and fills forms (docs/adr/0049-forms-in-the-engine.md), checked against `forms.pdf`
 * ([FormsDocument]) and `smoke.pdf` ([SmokeDocument]).
 *
 * Subclass it once per engine, like [DocumentEngineContract]: the fake on the JVM, MuPDF in process and across processes
 * in instrumented tests.
 */
@Suppress("TooManyFunctions")
abstract class DocumentFormsContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A new source with the content of `forms.pdf`. */
    protected abstract fun formsSource(): DocumentSource

    /** Runs after each test once its sources are closed; the fake checks for leaked sessions and pixels here. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    @After
    fun closeSourcesAndVerify() {
        sources.forEach { it.close() }
        verifyAfterTest()
    }

    private suspend fun withForm(block: suspend (DocumentSession) -> Unit) =
        engine.openOrFail(formsSource().also(sources::add)).use { block(it) }

    private val one = PageIndex(0)
    private val two = PageIndex(1)

    @Test
    fun readsEveryKindOfField() = runTest {
        withForm { session ->
            assertWidgetsNear(session.formWidgets(one), FormsDocument.PAGE_ONE)
            assertWidgetsNear(session.formWidgets(two), FormsDocument.PAGE_TWO)
            assertThat(session.info.signatureCount).isEqualTo(FormsDocument.SIGNATURE_FIELDS)
            assertThat(session.info.fillableWidgetCount).isEqualTo(FormsDocument.FILLABLE_WIDGETS)
            assertThat(session.info.signableWidgetCount).isEqualTo(FormsDocument.SIGNATURE_FIELDS)
        }
    }

    @Test
    fun aDocumentWithoutAFormHasNoWidgets() = runTest {
        engine.openOrFail(smokeSource().also(sources::add)).use { session ->
            assertThat(session.formWidgets(one)).isEmpty()
            assertThat(session.info.fillableWidgetCount).isEqualTo(0)
            assertThat(session.info.signableWidgetCount).isEqualTo(0)
        }
    }

    @Test
    fun fillingAFieldChangesEveryWidgetOfIt() = runTest {
        withForm { session ->
            val result = session.edit(DocumentEdit.FillField(one, FormsDocument.NAME.id, "Sam Cohen"))
            assertThat(valueOf(session, one, FormsDocument.NAME.id)).isEqualTo("Sam Cohen")
            assertThat(valueOf(session, two, FormsDocument.NAME_ON_PAGE_TWO.id)).isEqualTo("Sam Cohen")
            assertCovers(result, one, FormsDocument.NAME.bounds)
            assertCovers(result, two, FormsDocument.NAME_ON_PAGE_TWO.bounds)
            assertThat(result.state).isEqualTo(EditState(canUndo = true, hasUnsavedChanges = true))
        }
    }

    @Test
    fun undoAndRedoTakeAFillBackAndMakeItAgain() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FillField(one, FormsDocument.EMAIL.id, "dana@example.org"))
            val undone = session.undo()
            assertThat(valueOf(session, one, FormsDocument.EMAIL.id)).isEmpty()
            assertCovers(undone, one, FormsDocument.EMAIL.bounds)
            assertThat(undone.state.canRedo).isTrue()
            session.redo()
            assertThat(valueOf(session, one, FormsDocument.EMAIL.id)).isEqualTo("dana@example.org")
        }
    }

    @Test
    fun theValueAFieldHasIsNoStep() = runTest {
        withForm { session ->
            val result = session.edit(DocumentEdit.FillField(one, FormsDocument.NAME.id, FormsDocument.NAME.value))
            assertThat(result.changedAnything).isFalse()
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun textBeyondAnyBasicPlaneIsKept() = runTest {
        withForm { session ->
            val value = "Zoë 😀 漢字 שלום"
            session.edit(DocumentEdit.FillField(one, FormsDocument.CITY.id, value))
            assertThat(valueOf(session, one, FormsDocument.CITY.id)).isEqualTo(value)
        }
    }

    @Test
    fun multilineFieldsTakeLinesAndOthersDoNot() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FillField(one, FormsDocument.NOTES.id, "One\nTwo\nThree"))
            assertThat(valueOf(session, one, FormsDocument.NOTES.id)).isEqualTo("One\nTwo\nThree")
            assertRefused(session, steps = 1) { session.edit(DocumentEdit.FillField(one, FormsDocument.EMAIL.id, "a\nb")) }
        }
    }

    @Test
    fun aFieldTakesNoMoreCharactersThanItsLength() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FillField(one, FormsDocument.CODE.id, "12345"))
            assertThat(valueOf(session, one, FormsDocument.CODE.id)).isEqualTo("12345")
            assertRefused(session, steps = 1) { session.edit(DocumentEdit.FillField(one, FormsDocument.CODE.id, "123456")) }
        }
    }

    @Test
    fun aPasswordFieldIsFilledLikeAnother() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FillField(one, FormsDocument.PIN.id, "4711", isPassword = true))
            assertThat(valueOf(session, one, FormsDocument.PIN.id)).isEqualTo("4711")
        }
    }

    @Test
    fun readOnlyFieldsButtonsAndSignaturesAreNotFilled() = runTest {
        withForm { session ->
            assertRefused(session) { session.edit(DocumentEdit.FillField(one, FormsDocument.ID.id, "B-1")) }
            assertRefused(session) { session.edit(DocumentEdit.FillField(one, FormsDocument.RESET.id, "x")) }
            assertRefused(session) { session.edit(DocumentEdit.FillField(one, FormsDocument.SIGNATURE.id, "x")) }
            assertRefused(session) { session.edit(DocumentEdit.ToggleField(one, FormsDocument.RESET.id)) }
            assertRefused(session) { session.edit(DocumentEdit.FillField(one, FormsDocument.AGREE.id, "Yes")) }
            assertRefused(session) { session.edit(DocumentEdit.ToggleField(one, FormsDocument.NAME.id)) }
        }
    }

    @Test
    fun aWidgetThatIsNotOnThePageIsRefused() = runTest {
        withForm { session ->
            assertRefused(session) { session.edit(DocumentEdit.FillField(two, FormsDocument.NAME.id, "x")) }
            assertRefused(session) { session.edit(DocumentEdit.FillField(one, WidgetId(999), "x")) }
        }
    }

    @Test
    fun comboBoxesTakeTheirChoicesAndEditableOnesText() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FillField(one, FormsDocument.COUNTRY.id, "il"))
            assertThat(valueOf(session, one, FormsDocument.COUNTRY.id)).isEqualTo("il")
            // An editable combo box also takes text typed in.
            session.edit(DocumentEdit.FillField(one, FormsDocument.COUNTRY.id, "Portugal"))
            assertThat(valueOf(session, one, FormsDocument.COUNTRY.id)).isEqualTo("Portugal")
            session.undo()
            assertThat(valueOf(session, one, FormsDocument.COUNTRY.id)).isEqualTo("il")
        }
    }

    @Test
    fun aListBoxTakesOneOfItsChoices() = runTest {
        withForm { session ->
            val result = session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.SIZE.id, listOf("Large")))
            assertThat(widget(session, one, FormsDocument.SIZE.id).chosen).containsExactly("Large")
            assertThat(valueOf(session, one, FormsDocument.SIZE.id)).isEqualTo("Large")
            assertCovers(result, one, FormsDocument.SIZE.bounds)
            assertRefused(session, steps = 1) { session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.SIZE.id, listOf("Huge"))) }
            assertRefused(session, steps = 1) {
                session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.SIZE.id, listOf("Small", "Large")))
            }
            // A list box is chosen in, not filled.
            assertRefused(session, steps = 1) { session.edit(DocumentEdit.FillField(one, FormsDocument.SIZE.id, "Small")) }
            assertRefused(session, steps = 1) { session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.COUNTRY.id, listOf("il"))) }
            session.undo()
            assertThat(widget(session, one, FormsDocument.SIZE.id).chosen).containsExactly("Medium")
        }
    }

    @Test
    fun aListBoxTakingSeveralValuesKeepsThemInTheOrderOfItsOptions() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.TOPPINGS.id, listOf("Mushrooms", "Cheese", "Onions")))
            val chosen = widget(session, one, FormsDocument.TOPPINGS.id)
            assertThat(chosen.chosen).containsExactly("Cheese", "Mushrooms", "Onions").inOrder()
            assertThat(chosen.value).isEqualTo("Cheese")
            session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.TOPPINGS.id, emptyList()))
            assertThat(widget(session, one, FormsDocument.TOPPINGS.id).chosen).isEmpty()
            assertThat(valueOf(session, one, FormsDocument.TOPPINGS.id)).isEmpty()
            session.undo()
            session.undo()
            assertThat(widget(session, one, FormsDocument.TOPPINGS.id).chosen).containsExactly("Olives", "Onions").inOrder()
        }
    }

    @Test
    fun theValuesAListHasChosenAreNoStep() = runTest {
        withForm { session ->
            val result = session.edit(DocumentEdit.ChooseOptions(one, FormsDocument.TOPPINGS.id, listOf("Onions", "Olives")))
            assertThat(result.changedAnything).isFalse()
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun aCheckboxTurnsOnAndOff() = runTest {
        withForm { session ->
            val on = session.edit(DocumentEdit.ToggleField(one, FormsDocument.AGREE.id))
            assertThat(widget(session, one, FormsDocument.AGREE.id).isOn).isTrue()
            assertCovers(on, one, FormsDocument.AGREE.bounds)
            session.edit(DocumentEdit.ToggleField(one, FormsDocument.AGREE.id))
            assertThat(widget(session, one, FormsDocument.AGREE.id).isOn).isFalse()
            assertThat(valueOf(session, one, FormsDocument.AGREE.id)).isEqualTo("Off")
            assertThat(session.editState().canUndo).isTrue()
        }
    }

    @Test
    fun aRadioButtonTurnsTheOthersOfItsGroupOff() = runTest {
        withForm { session ->
            val result = session.edit(DocumentEdit.ToggleField(one, FormsDocument.BLUE.id))
            val group = session.formWidgets(one).filter { it.name == "color" }
            assertThat(group.map { it.isOn }).containsExactly(false, false, true).inOrder()
            assertCovers(result, one, FormsDocument.GREEN.bounds)
            assertCovers(result, one, FormsDocument.BLUE.bounds)
            session.undo()
            assertThat(session.formWidgets(one).filter { it.name == "color" }.map { it.isOn }).containsExactly(false, true, false).inOrder()
        }
    }

    @Test
    fun aGroupThatKeepsOneOnKeepsIt() = runTest {
        withForm { session ->
            val result = session.edit(DocumentEdit.ToggleField(one, FormsDocument.GREEN.id))
            assertThat(result.changedAnything).isFalse()
            assertThat(widget(session, one, FormsDocument.GREEN.id).isOn).isTrue()
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun aGroupThatMayHaveNoneOnTurnsOff() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.ToggleField(one, FormsDocument.PRO.id))
            assertThat(widget(session, one, FormsDocument.PRO.id).isOn).isTrue()
            session.edit(DocumentEdit.ToggleField(one, FormsDocument.PRO.id))
            assertThat(session.formWidgets(one).filter { it.name == "plan" }.none { it.isOn }).isTrue()
        }
    }

    @Test
    fun fillsAndAnnotationsShareOneHistory() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FillField(one, FormsDocument.EMAIL.id, "a@b.c"))
            session.edit(DocumentEdit.ToggleField(one, FormsDocument.AGREE.id))
            session.undo()
            assertThat(widget(session, one, FormsDocument.AGREE.id).isOn).isFalse()
            assertThat(valueOf(session, one, FormsDocument.EMAIL.id)).isEqualTo("a@b.c")
            session.undo()
            assertThat(valueOf(session, one, FormsDocument.EMAIL.id)).isEmpty()
            assertThat(session.editState().canUndo).isFalse()
        }
    }

    private suspend fun widget(session: DocumentSession, page: PageIndex, id: WidgetId): FormWidget =
        session.formWidgets(page).single { it.id == id }

    private suspend fun valueOf(session: DocumentSession, page: PageIndex, id: WidgetId): String = widget(session, page, id).value

    /** That [edit] throws [IllegalArgumentException] and leaves the [steps] there were before it. */
    private suspend fun assertRefused(session: DocumentSession, steps: Int = 0, edit: suspend () -> EditResult) {
        val before = session.editState()
        val refused = runCatching { edit() }.exceptionOrNull()
        assertWithMessage("A refused edit throws IllegalArgumentException").that(refused).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(session.editState()).isEqualTo(before)
        assertThat(before.canUndo).isEqualTo(steps > 0)
    }

    private fun assertCovers(result: EditResult, page: PageIndex, bounds: Rect) {
        val areas = result.changes.filter { it.page == page }.flatMap { it.areas }
        val covered = areas.any { area ->
            area.left <= bounds.left + NEAR && area.top <= bounds.top + NEAR &&
                area.right >= bounds.right - NEAR && area.bottom >= bounds.bottom - NEAR
        }
        assertWithMessage("Changes $areas on $page cover $bounds").that(covered).isTrue()
    }

    private fun assertWidgetsNear(actual: List<FormWidget>, expected: List<FormWidget>) {
        assertThat(actual.map { it.copy(bounds = Rect(0f, 0f, 0f, 0f)) })
            .containsExactlyElementsIn(expected.map { it.copy(bounds = Rect(0f, 0f, 0f, 0f)) })
            .inOrder()
        actual.zip(expected).forEach { (got, want) ->
            val near = listOf(
                got.bounds.left - want.bounds.left,
                got.bounds.top - want.bounds.top,
                got.bounds.right - want.bounds.right,
                got.bounds.bottom - want.bounds.bottom
            )
                .all { abs(it) <= NEAR }
            assertWithMessage("Bounds of ${want.name} ${want.id}: ${got.bounds}, not near ${want.bounds}").that(near).isTrue()
        }
    }

    private companion object {
        const val NEAR = 0.01f
    }
}
