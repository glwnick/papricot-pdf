// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import eu.gn33.papricot.core.storage.EditStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/** Something the scripts of a form have to say to the reader (docs/adr/0053-form-scripts.md). */
internal sealed interface ScriptNotice {
    /** The document's own [messages], shown as its words. */
    data class Said(val messages: List<ScriptMessage>) : ScriptNotice

    /** The field of [edit] did not take its value, so it holds what it held; [messages] are what the document says of it. */
    data class Refused(val edit: DocumentEdit.FieldEdit, val messages: List<ScriptMessage>) : ScriptNotice

    /** The scripts took too long and no longer run while the document is open. */
    data object Stopped : ScriptNotice
}

/**
 * Makes the edits of [session], and carries what the scripts of its form ask and say to the reader while its fields are
 * filled (docs/adr/0053-form-scripts.md), if scripts run ([formScripts]). A question waits for its answer with the
 * edit not made, so whatever comes after the edit waits too. Lives with the document, so the screen being recreated
 * loses nothing said. Only used on the main thread.
 */
@Stable
internal class FormScriptTalk(private val session: DocumentSession, private val formScripts: Flow<Boolean>) {
    /** What the engine made of an edit, and the reader's [answers] to what its scripts asked. */
    class Made(val result: EditResult, val answers: List<ScriptButton> = emptyList())

    /** The question a script asks now. */
    var question: ScriptMessage? by mutableStateOf(null)
        private set

    private val notices = mutableStateListOf<ScriptNotice>()

    /** What the reader is told now, one thing at a time. */
    val notice: ScriptNotice? get() = notices.firstOrNull()

    private var waiting: CompletableDeferred<ScriptButton>? = null

    /** Makes [edit]; if a script asks something, asks the reader and makes it again with their answer. */
    suspend fun make(edit: DocumentEdit): Made {
        if (!edit.runsScripts || !runs()) return Made(session.edit(edit))
        val answers = mutableListOf<ScriptButton>()
        while (true) {
            val result = session.edit(edit, FormScripts.On(answers.toList()))
            val asked = result.scripts.question ?: return Made(result, answers)
            answers += answerTo(asked)
        }
    }

    /**
     * Makes [step] as it was made before the app stopped: its questions are answered as then, or as if closed, and its
     * messages were shown then. A value the form does not take now, as scripts did not run then, is written without them.
     */
    suspend fun makeAgain(step: EditStep.Edit): Made {
        if (!step.edit.runsScripts || !runs()) return Made(session.edit(step.edit))
        val answers = step.answers.toMutableList()
        while (true) {
            val result = session.edit(step.edit, FormScripts.On(answers.toList()))
            val asked = result.scripts.question
            if (result.scripts.stopped) notices += ScriptNotice.Stopped
            when {
                asked != null -> answers += asked.buttons.closed
                result.scripts.refused -> return Made(session.edit(step.edit))
                else -> return Made(result, answers)
            }
        }
    }

    /** Tells the reader what came of the scripts while [edit] was made. */
    fun tell(edit: DocumentEdit, outcome: ScriptOutcome) {
        when {
            outcome.refused && edit is DocumentEdit.FieldEdit -> notices += ScriptNotice.Refused(edit, outcome.messages)
            outcome.messages.isNotEmpty() -> notices += ScriptNotice.Said(outcome.messages)
        }
        if (outcome.stopped) notices += ScriptNotice.Stopped
    }

    /** The reader read the [notice] shown. */
    fun dismiss() {
        if (notices.isNotEmpty()) notices.removeAt(0)
    }

    /** The reader chose [button] for the [question]. */
    fun answer(button: ScriptButton) {
        waiting?.complete(button)
    }

    /** The document closes: an edit waiting for an answer is not made. */
    fun close() {
        waiting?.cancel()
        notices.clear()
    }

    /** A field is filled with the form's scripts, and a form that is reset has its values written as they format them. */
    private val DocumentEdit.runsScripts: Boolean get() = this is DocumentEdit.FieldEdit || this == DocumentEdit.ResetForm

    /** Settings that cannot be read leave the shipped ones, as everywhere else. */
    private suspend fun runs(): Boolean = formScripts.catch { emit(true) }.first()

    private suspend fun answerTo(asked: ScriptMessage): ScriptButton {
        val answer = CompletableDeferred<ScriptButton>()
        waiting = answer
        question = asked
        try {
            return answer.await()
        } finally {
            question = null
            waiting = null
        }
    }
}
