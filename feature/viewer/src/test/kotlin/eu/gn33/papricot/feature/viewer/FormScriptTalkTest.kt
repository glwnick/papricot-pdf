// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptButtons
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.EditStep
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FormScriptTalkTest {
    private val engine = FakeDocumentEngine()
    private val session: DocumentSession =
        runBlocking { engine.open(FormsDocument.fake.asSource("forms.pdf")) as OpenResult.Opened }.session

    /** Whether each fill ran the form's scripts, and with which answers. */
    private val ran = mutableListOf<List<ScriptButton>>()

    @After
    fun close() = session.close()

    private fun scripts(outcome: (List<ScriptButton>) -> ScriptOutcome) {
        engine.formScripts = { _, answers ->
            ran += answers
            outcome(answers)
        }
    }

    private fun talk(on: Flow<Boolean> = MutableStateFlow(true)) = FormScriptTalk(session, on)

    private suspend fun email(): String = session.formWidgets(PAGE).single { it.id == FormsDocument.EMAIL.id }.value

    @Test
    fun aQuestionIsAnsweredBeforeTheEditIsMade() = runTest {
        scripts { if (it.isEmpty()) ScriptOutcome(question = SURE) else ScriptOutcome.Nothing }
        val talk = talk()
        val made = async { talk.make(FILL) }
        advanceUntilIdle()
        assertThat(talk.question).isEqualTo(SURE)
        assertThat(email()).isEmpty()

        talk.answer(ScriptButton.Yes)
        assertThat(made.await().answers).containsExactly(ScriptButton.Yes)
        assertThat(talk.question).isNull()
        assertThat(email()).isEqualTo(VALUE)
    }

    @Test
    fun closingTheDocumentGivesUpAnEditWaitingForAnAnswer() = runTest {
        scripts { ScriptOutcome(question = SURE) }
        val talk = talk()
        val made = async { talk.make(FILL) }
        advanceUntilIdle()
        talk.close()
        advanceUntilIdle()
        assertThat(made.isCancelled).isTrue()
        assertThat(talk.question).isNull()
        assertThat(email()).isEmpty()
    }

    @Test
    fun scriptsRunOnlyWhileTheSettingIsOnAndOnlyForFields() = runTest {
        scripts { ScriptOutcome.Nothing }
        val on = MutableStateFlow(false)
        val talk = talk(on)
        assertThat(talk.make(FILL).result.changedAnything).isTrue()
        assertThat(ran).isEmpty()
        on.value = true
        val _ = talk.make(DocumentEdit.FlattenAllAnnotations)
        assertThat(ran).isEmpty()
        val _ = talk.make(FILL.copy(value = "other"))
        assertThat(ran).hasSize(1)
    }

    @Test
    fun aResetRunsScriptsAsFillingDoes() = runTest {
        val given = mutableListOf<FormScripts>()
        val watched = object : DocumentSession by session {
            override suspend fun edit(edit: DocumentEdit, scripts: FormScripts) = session.edit(edit, scripts).also { given += scripts }
        }
        assertThat(FormScriptTalk(watched, MutableStateFlow(true)).make(DocumentEdit.ResetForm).result.changedAnything).isTrue()
        assertThat(given.single()).isInstanceOf(FormScripts.On::class.java)
    }

    @Test
    fun settingsThatCannotBeReadLeaveScriptsOnAsShipped() = runTest {
        scripts { ScriptOutcome.Nothing }
        val _ = talk(flow { throw IOException("unreadable") }).make(FILL)
        assertThat(ran).hasSize(1)
    }

    @Test
    fun noticesAreShownOneAfterTheOther() {
        val talk = talk()
        val said = listOf(ScriptMessage("Hello"))
        talk.tell(FILL, ScriptOutcome(messages = said))
        talk.tell(FILL, ScriptOutcome(messages = said, refused = true, stopped = true))
        talk.tell(FILL, ScriptOutcome.Nothing)
        val shown = generateSequence { talk.notice?.also { talk.dismiss() } }.toList()
        assertThat(shown).containsExactly(ScriptNotice.Said(said), ScriptNotice.Refused(FILL, said), ScriptNotice.Stopped).inOrder()
    }

    @Test
    fun aKeptEditIsMadeAgainWithItsAnswersAndSaysNothing() = runTest {
        // Asks once more than it did then, as its form's scripts depend on what the document holds.
        scripts { if (it.size < 2) ScriptOutcome(question = SURE) else ScriptOutcome(messages = listOf(ScriptMessage("Hello"))) }
        val talk = talk()
        val made = talk.makeAgain(EditStep.Edit(FILL, answers = listOf(ScriptButton.Yes)))
        assertThat(made.answers).containsExactly(ScriptButton.Yes, ScriptButton.No).inOrder()
        assertThat(talk.notice).isNull()
        assertThat(talk.question).isNull()
        assertThat(email()).isEqualTo(VALUE)
    }

    @Test
    fun aKeptValueTheFormDoesNotTakeNowIsWrittenAllTheSame() = runTest {
        scripts { ScriptOutcome(refused = true) }
        val talk = talk()
        assertThat(talk.makeAgain(EditStep.Edit(FILL)).result.changedAnything).isTrue()
        assertThat(talk.notice).isNull()
        assertThat(email()).isEqualTo(VALUE)
    }

    private companion object {
        const val VALUE = "a@b.c"
        val PAGE = PageIndex(0)
        val FILL = DocumentEdit.FillField(PAGE, FormsDocument.EMAIL.id, VALUE)
        val SURE = ScriptMessage("Sure?", ScriptButtons.YesNo)
    }
}
