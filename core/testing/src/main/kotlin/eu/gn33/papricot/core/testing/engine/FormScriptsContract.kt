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
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptButtons
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test

/**
 * How an engine that runs form scripts runs them (docs/adr/0053-form-scripts.md), checked against `scripts.pdf`
 * ([ScriptsDocument]): MuPDF in process and across processes. The fake runs none.
 */
@Suppress("TooManyFunctions")
abstract class FormScriptsContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `scripts.pdf`. */
    protected abstract fun scriptsSource(): DocumentSource

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    @After
    fun closeSources() = sources.forEach { it.close() }

    private val one = PageIndex(0)
    private val two = PageIndex(1)

    private suspend fun withForm(block: suspend (DocumentSession) -> Unit) =
        engine.openOrFail(scriptsSource().also(sources::add)).use { block(it) }

    private suspend fun DocumentSession.fill(widget: WidgetId, value: String, scripts: FormScripts = FormScripts.On()): EditResult =
        edit(DocumentEdit.FillField(one, widget, value), scripts)

    private suspend fun DocumentSession.widget(widget: WidgetId, page: PageIndex = one): FormWidget =
        formWidgets(page).single { it.id == widget }

    private suspend fun DocumentSession.valueOf(widget: WidgetId, page: PageIndex = one): String = widget(widget, page).value

    private fun changedPages(result: EditResult) = result.changes.filter { it.areas.isNotEmpty() }.map { it.page }

    @Test
    fun calculationsFollowWhatIsFilledOnEveryPage() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.QUANTITY, "3")
            val result = session.fill(ScriptsDocument.PRICE, "12.5")
            assertThat(session.valueOf(ScriptsDocument.TOTAL).toDouble()).isEqualTo(37.5)
            assertThat(session.valueOf(ScriptsDocument.GRAND, two).toDouble()).isEqualTo(37.5)
            assertThat(changedPages(result)).containsExactly(one, two)
            val total = session.widget(ScriptsDocument.TOTAL).bounds
            assertThat(result.changes.first { it.page == one }.areas.any { it.left == total.left && it.top == total.top }).isTrue()
            assertThat(result.scripts).isEqualTo(ScriptOutcome.Nothing)
        }
    }

    @Test
    fun aChoiceCountsAsTheValueItSetsNotTheTextItShows() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.QUANTITY, "2")
            session.fill(ScriptsDocument.PRICE, "50")
            session.fill(ScriptsDocument.RATE, "20")
            assertThat(session.valueOf(ScriptsDocument.RATE)).isEqualTo("20")
            assertThat(session.valueOf(ScriptsDocument.TAX).toDouble()).isEqualTo(20.0)
            assertThat(session.valueOf(ScriptsDocument.GRAND, two).toDouble()).isEqualTo(120.0)
        }
    }

    @Test
    fun aCheckboxCalculatesThroughTheDocumentsOwnScript() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.QUANTITY, "10")
            session.fill(ScriptsDocument.PRICE, "10")
            session.edit(DocumentEdit.ToggleField(one, ScriptsDocument.MEMBER), FormScripts.On())
            assertThat(session.valueOf(ScriptsDocument.GRAND, two).toDouble()).isEqualTo(90.0)
            session.undo()
            assertThat(session.valueOf(ScriptsDocument.GRAND, two).toDouble()).isEqualTo(100.0)
        }
    }

    @Test
    fun undoAndRedoTakeCalculationsWithTheFill() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.QUANTITY, "3")
            session.fill(ScriptsDocument.PRICE, "2")
            val undone = session.undo()
            assertThat(session.valueOf(ScriptsDocument.PRICE)).isEmpty()
            assertThat(session.valueOf(ScriptsDocument.TOTAL).toDouble()).isEqualTo(0.0)
            assertThat(changedPages(undone)).containsExactly(one, two)
            session.redo()
            assertThat(session.valueOf(ScriptsDocument.TOTAL).toDouble()).isEqualTo(6.0)
            session.undo()
            session.undo()
            // The first fill's step holds everything its scripts did, the document's own included.
            assertThat(session.valueOf(ScriptsDocument.TOTAL)).isEmpty()
            assertThat(session.editState().canUndo).isFalse()
        }
    }

    @Test
    fun aFieldRefusesWhatItsChecksDoNotTakeAndSaysSoWithoutItsInnerName() = runTest {
        withForm { session ->
            val refused = listOf(
                ScriptsDocument.QUANTITY to "many",
                ScriptsDocument.ZIP to "123",
                ScriptsDocument.BORN to "someday",
            )
            for ((field, value) in refused) {
                val result = session.fill(field, value)
                assertWithMessage("$value in $field").that(result.scripts).isEqualTo(ScriptOutcome(refused = true))
                assertThat(result.changedAnything).isFalse()
                assertThat(session.valueOf(field)).isEmpty()
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun aRangeCheckSaysWhichValuesItTakes() = runTest {
        withForm { session ->
            val result = session.fill(ScriptsDocument.RATING, "9")
            assertThat(result.scripts.refused).isTrue()
            assertThat(result.scripts.messages.single().text).contains("less than or equal to 5")
            assertThat(session.fill(ScriptsDocument.RATING, "4").changedAnything).isTrue()
            assertThat(session.valueOf(ScriptsDocument.RATING)).isEqualTo("4")
        }
    }

    @Test
    fun whatIsTakenIsWrittenAsTheKeystrokeScriptMakesIt() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.SHOUT, "shalom")
            assertThat(session.valueOf(ScriptsDocument.SHOUT)).isEqualTo("SHALOM")
            session.fill(ScriptsDocument.BORN, "03/15/1980")
            assertThat(session.valueOf(ScriptsDocument.BORN)).isEqualTo("03/15/1980")
        }
    }

    @Test
    fun anyFieldCanBeClearedAndWhatIsCalculatedFollows() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.QUANTITY, "3")
            session.fill(ScriptsDocument.PRICE, "2")
            session.fill(ScriptsDocument.BORN, "03/15/1980")
            session.fill(ScriptsDocument.RATING, "4")
            for (field in listOf(ScriptsDocument.QUANTITY, ScriptsDocument.BORN, ScriptsDocument.RATING)) {
                val result = session.fill(field, "")
                assertWithMessage("$field").that(result.changedAnything).isTrue()
                assertThat(result.scripts).isEqualTo(ScriptOutcome.Nothing)
                assertThat(session.valueOf(field)).isEmpty()
            }
            assertThat(session.valueOf(ScriptsDocument.TOTAL).toDouble()).isEqualTo(0.0)
        }
    }

    @Test
    fun aScriptsMessageComesWithTheEdit() = runTest {
        withForm { session ->
            val result = session.fill(ScriptsDocument.SPEAKS, "Dana")
            assertThat(result.scripts).isEqualTo(ScriptOutcome(messages = listOf(ScriptMessage("Thank you, Dana."))))
            assertThat(session.valueOf(ScriptsDocument.SPEAKS)).isEqualTo("Dana")
        }
    }

    @Test
    fun aQuestionWaitsForItsAnswerWithNothingChanged() = runTest {
        withForm { session ->
            val question = ScriptMessage("Replace the name?", ScriptButtons.YesNo)
            val asked = session.fill(ScriptsDocument.ASKS, "Noa")
            assertThat(asked.scripts).isEqualTo(ScriptOutcome(question = question))
            assertThat(asked.changedAnything).isFalse()
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)

            val no = session.fill(ScriptsDocument.ASKS, "Noa", FormScripts.On(listOf(ScriptButton.No)))
            assertThat(no.scripts).isEqualTo(ScriptOutcome(refused = true))
            assertThat(session.valueOf(ScriptsDocument.ASKS)).isEmpty()

            val yes = session.fill(ScriptsDocument.ASKS, "Noa", FormScripts.On(listOf(ScriptButton.Yes)))
            assertThat(yes.scripts).isEqualTo(ScriptOutcome.Nothing)
            assertThat(session.valueOf(ScriptsDocument.ASKS)).isEqualTo("Noa")
        }
    }

    @Test
    fun aScriptCanTurnACheckboxAndShowAField() = runTest {
        withForm { session ->
            assertThat(session.formWidgets(two).map { it.id }).doesNotContain(ScriptsDocument.MORE)
            val result = session.fill(ScriptsDocument.ALL, "x")
            assertThat(session.widget(ScriptsDocument.BOX).isOn).isTrue()
            assertThat(session.formWidgets(two).map { it.id }).contains(ScriptsDocument.MORE)
            assertThat(changedPages(result)).containsExactly(one, two)
            session.fill(ScriptsDocument.ALL, "")
            assertThat(session.widget(ScriptsDocument.BOX).isOn).isFalse()
            assertThat(session.formWidgets(two).map { it.id }).doesNotContain(ScriptsDocument.MORE)
        }
    }

    @Test
    fun scriptsReachNothingBeyondTheForm() = runTest {
        withForm { session ->
            val result = session.fill(ScriptsDocument.FORBIDDEN, "go")
            assertThat(result.scripts).isEqualTo(ScriptOutcome.Nothing)
            assertThat(session.valueOf(ScriptsDocument.LOG)).isEqualTo("tried 11")
        }
    }

    @Test
    fun aScriptThatNeverEndsIsStoppedAndTheFormGoesOnWorking() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.ENDLESS, "x")
            session.fill(ScriptsDocument.PLAIN, "still here")
            assertThat(session.valueOf(ScriptsDocument.PLAIN)).isEqualTo("still here")
            assertThat(session.pageSize(one).width).isEqualTo(595f)
        }
    }

    @Test
    fun switchedOffNoScriptRuns() = runTest {
        withForm { session ->
            session.fill(ScriptsDocument.QUANTITY, "3", FormScripts.Off)
            session.fill(ScriptsDocument.PRICE, "2", FormScripts.Off)
            assertThat(session.valueOf(ScriptsDocument.TOTAL)).isEmpty()
            session.fill(ScriptsDocument.ZIP, "12", FormScripts.Off)
            assertThat(session.valueOf(ScriptsDocument.ZIP)).isEqualTo("12")
            // On again, they calculate from what the fields hold; off once more, they stop.
            session.fill(ScriptsDocument.PRICE, "4")
            assertThat(session.valueOf(ScriptsDocument.TOTAL).toDouble()).isEqualTo(12.0)
            session.fill(ScriptsDocument.PRICE, "5", FormScripts.Off)
            assertThat(session.valueOf(ScriptsDocument.TOTAL).toDouble()).isEqualTo(12.0)
        }
    }

    @Test
    fun aFieldWithoutScriptsIsFilledAsEver() = runTest {
        withForm { session ->
            val result = session.fill(ScriptsDocument.PLAIN, "changed")
            assertThat(result.scripts).isEqualTo(ScriptOutcome.Nothing)
            assertThat(session.valueOf(ScriptsDocument.PLAIN)).isEqualTo("changed")
            assertThat(result.state).isEqualTo(EditState(canUndo = true, hasUnsavedChanges = true))
        }
    }
}
