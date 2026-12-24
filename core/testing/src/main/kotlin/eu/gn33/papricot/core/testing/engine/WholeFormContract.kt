// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * How every [DocumentEngine] resets and flattens a whole form (docs/adr/0054-reset-flatten-xfa.md), checked against
 * `forms.pdf` ([FormsDocument]) and `smoke.pdf` ([SmokeDocument]).
 *
 * Subclass it once per engine, like [DocumentFormsContract]: the fake on the JVM, MuPDF in process and across processes
 * in instrumented tests.
 */
@Suppress("TooManyFunctions")
abstract class WholeFormContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A new source with the content of `forms.pdf`. */
    protected abstract fun formsSource(): DocumentSource

    /** Runs after each test once its sources are closed. */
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

    private suspend fun DocumentSession.fill() {
        edit(DocumentEdit.FillField(ONE, FormsDocument.NAME.id, "Sam Cohen"))
        edit(DocumentEdit.FillField(ONE, FormsDocument.EMAIL.id, "sam@example.org"))
        edit(DocumentEdit.FillField(ONE, FormsDocument.COUNTRY.id, "il"))
        edit(DocumentEdit.ToggleField(ONE, FormsDocument.AGREE.id))
        edit(DocumentEdit.ToggleField(ONE, FormsDocument.PRO.id))
    }

    @Test
    fun aResetGivesEveryFieldItsDefaultAsOneStep() = runTest {
        withForm { session ->
            session.fill()
            val filled = PAGES.map { session.formWidgets(it) }

            val result = session.edit(DocumentEdit.ResetForm)

            val fresh = listOf(FormsDocument.PAGE_ONE, FormsDocument.PAGE_TWO).map { page -> page.map(::afterReset) }
            assertThat(PAGES.map { valuesOn(session, it) }).isEqualTo(fresh.map { page -> page.map { it.held() } })
            assertThat(result.changes.map { it.page }).containsExactlyElementsIn(PAGES)
            for ((page, before) in PAGES.zip(filled)) {
                val areas = result.changes.single { it.page == page }.areas
                val changed = before.zip(session.formWidgets(page)).filter { (old, new) -> old != new }
                assertThat(changed).isNotEmpty()
                for ((widget, _) in changed) {
                    assertWithMessage("$areas cover ${widget.name}").that(areas.any { it.coversNear(widget.bounds, NEAR) }).isTrue()
                }
            }

            session.undo()
            assertThat(PAGES.map { session.formWidgets(it) }).isEqualTo(filled)
            session.redo()
            assertThat(PAGES.map { valuesOn(session, it) }).isEqualTo(fresh.map { page -> page.map { it.held() } })
        }
    }

    @Test
    fun aFormThatHasItsDefaultsIsNotResetAgain() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.ResetForm)
            val again = session.edit(DocumentEdit.ResetForm)
            assertThat(again.changedAnything).isFalse()
            session.undo()
            assertThat(session.editState().canUndo).isFalse()
        }
    }

    @Test
    fun aFieldIsFilledAgainAfterAReset() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.ResetForm)
            session.edit(DocumentEdit.FillField(ONE, FormsDocument.COUNTRY.id, "il"))
            session.edit(DocumentEdit.ToggleField(ONE, FormsDocument.BLUE.id))
            session.edit(DocumentEdit.ChooseOptions(ONE, FormsDocument.TOPPINGS.id, listOf("Onions")))
            val widgets = session.formWidgets(ONE).associateBy { it.id }
            assertThat(widgets.getValue(FormsDocument.COUNTRY.id).value).isEqualTo("il")
            assertThat(widgets.getValue(FormsDocument.BLUE.id).isOn).isTrue()
            assertThat(widgets.getValue(FormsDocument.RED.id).isOn).isFalse()
            assertThat(widgets.getValue(FormsDocument.TOPPINGS.id).chosen).containsExactly("Onions")
        }
    }

    @Test
    fun aFlattenedFormLooksAsBeforeAndHasNoFieldsAsOneStep() = runTest {
        withForm { session ->
            session.fill()
            // An annotation is no field: it stays.
            session.edit(DocumentEdit.AddAnnotation(ONE, SQUARE))
            val filled = PAGES.map { session.formWidgets(it) }
            val looks = PAGES.map { pixelsOf(session, it) }

            val result = session.edit(DocumentEdit.FlattenForm)

            assertThat(session.formWidgets(ONE).map { it.id }).containsExactly(FormsDocument.SIGNATURE.id)
            assertThat(session.formWidgets(TWO)).isEmpty()
            assertThat(session.annotations(ONE)).hasSize(1)
            assertThat(result.changes.map { it.page }).containsExactlyElementsIn(PAGES)
            assertThat(result.state.formFlattened).isTrue()
            for ((page, look) in PAGES.zip(looks)) assertSameLook(pixelsOf(session, page), look, "page ${page.number}")

            val undone = session.undo()
            assertThat(undone.state.formFlattened).isFalse()
            assertThat(PAGES.map { session.formWidgets(it) }).isEqualTo(filled)
            assertThat(session.redo().state.formFlattened).isTrue()
            assertThat(session.formWidgets(TWO)).isEmpty()
        }
    }

    @Test
    fun aFieldOfAFlattenedFormIsNotFilled() = runTest {
        withForm { session ->
            session.edit(DocumentEdit.FlattenForm)
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.FillField(ONE, FormsDocument.NAME.id, "Sam"))
            }
            // Nothing is left to flatten or to reset.
            assertThat(session.edit(DocumentEdit.FlattenForm).changedAnything).isFalse()
            assertThat(session.edit(DocumentEdit.ResetForm).changedAnything).isFalse()
        }
    }

    @Test
    fun countsTheRequiredFieldsWithoutAValue() = runTest {
        withForm { session ->
            assertThat(session.countMissingFields()).isEqualTo(1)
            session.edit(DocumentEdit.FillField(ONE, FormsDocument.EMAIL.id, "sam@example.org"))
            assertThat(session.countMissingFields()).isEqualTo(0)
            session.edit(DocumentEdit.ResetForm)
            assertThat(session.countMissingFields()).isEqualTo(1)
            session.edit(DocumentEdit.FlattenForm)
            assertThat(session.countMissingFields()).isEqualTo(0)
        }
        engine.openOrFail(smokeSource().also(sources::add)).use { assertThat(it.countMissingFields()).isEqualTo(0) }
    }

    @Test
    fun aDocumentWithoutAFormIsNeitherResetNorFlattened() = runTest {
        engine.openOrFail(smokeSource().also(sources::add)).use { session ->
            for (edit in listOf(DocumentEdit.ResetForm, DocumentEdit.FlattenForm)) {
                assertThat(session.edit(edit).changedAnything).isFalse()
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    /** What a widget holds, which a reset changes; the rest of it stays. */
    private fun FormWidget.held() = Triple(name, value, chosen)

    private suspend fun valuesOn(session: DocumentSession, page: PageIndex) = session.formWidgets(page).map { it.held() }

    private fun afterReset(widget: FormWidget): FormWidget {
        val values = FormsDocument.DEFAULTS[widget.name].orEmpty()
        return when (widget.kind) {
            FieldKind.PushButton, FieldKind.Signature -> widget
            FieldKind.Checkbox, FieldKind.RadioButton -> widget.copy(value = values.firstOrNull() ?: "Off")
            FieldKind.ListBox -> widget.options.map { it.value }.filter { it in values }
                .let { widget.copy(value = it.firstOrNull().orEmpty(), chosen = it) }
            FieldKind.Text, FieldKind.ComboBox -> widget.copy(value = values.firstOrNull().orEmpty())
        }
    }

    private suspend fun pixelsOf(session: DocumentSession, page: PageIndex): Pair<Int, ByteArray> =
        session.render(RenderRequest.wholePage(page, session.pageSize(page), zoom = 1f)).use { it.width to it.bytes() }

    /** Whether [actual] looks like [expected]: no more than a few pixels differ much. */
    private fun assertSameLook(actual: Pair<Int, ByteArray>, expected: Pair<Int, ByteArray>, where: String) {
        assertWithMessage("$where size").that(actual.first to actual.second.size).isEqualTo(expected.first to expected.second.size)
        val differing = actual.second.indices.count { index ->
            abs((actual.second[index].toInt() and BYTE) - (expected.second[index].toInt() and BYTE)) > CHANNEL_TOLERANCE
        }
        assertWithMessage("$where: channels that differ").that(differing).isAtMost(actual.second.size / DIFFERING_SHARE)
    }

    private companion object {
        val ONE = PageIndex(0)
        val TWO = PageIndex(1)
        val PAGES = listOf(ONE, TWO)
        val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(400f, 700f, 450f, 750f), color = 0xFF0000)
        const val NEAR = 0.02f
        const val BYTE = 0xFF
        const val CHANNEL_TOLERANCE = 24
        const val DIFFERING_SHARE = 2_000
    }
}
