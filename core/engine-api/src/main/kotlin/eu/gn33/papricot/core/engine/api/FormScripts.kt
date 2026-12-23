// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/**
 * Whether the scripts of a form run while one of its fields is filled (docs/adr/0053-form-scripts.md): those that check
 * and format the field's value, and those that calculate others from it. They run only in the engine, inside the edit's
 * own step, and reach nothing but the document.
 */
sealed interface FormScripts {
    /** No script runs: fields take what the reader writes, and nothing is calculated. */
    data object Off : FormScripts

    /**
     * Scripts run, and the questions they ask are answered with [answers], in the order they ask them. A question beyond
     * these is given back unanswered ([ScriptOutcome.question]) with the edit not made: make it again with one more answer.
     */
    data class On(val answers: List<ScriptButton> = emptyList()) : FormScripts {
        init {
            require(answers.size <= MAX_QUESTIONS) { "At most $MAX_QUESTIONS answers: ${answers.size}" }
        }
    }

    companion object {
        /** Most questions one edit asks the reader; scripts that ask more are answered as if each were closed. */
        const val MAX_QUESTIONS: Int = 5
    }
}

/** A button of a script's message. */
enum class ScriptButton { Ok, Cancel, Yes, No }

/** The [buttons] a script's message has, and the one that counts as chosen when it is [closed] without choosing. */
enum class ScriptButtons(val buttons: List<ScriptButton>, val closed: ScriptButton) {
    Ok(listOf(ScriptButton.Ok), ScriptButton.Ok),
    OkCancel(listOf(ScriptButton.Ok, ScriptButton.Cancel), ScriptButton.Cancel),
    YesNo(listOf(ScriptButton.Yes, ScriptButton.No), ScriptButton.No),
    YesNoCancel(listOf(ScriptButton.Yes, ScriptButton.No, ScriptButton.Cancel), ScriptButton.Cancel),
}

/** A message of a form's script (`app.alert`), in the document's own words: anything may be in it. */
data class ScriptMessage(val text: String, val buttons: ScriptButtons = ScriptButtons.Ok) {
    init {
        require(text.length <= MAX_TEXT) { "A message of at most $MAX_TEXT characters" }
    }

    /** Whether the script waits for a choice, rather than only saying something. */
    val isQuestion: Boolean get() = buttons != ScriptButtons.Ok

    companion object {
        /** The longest message shown; the engine cuts a longer one. */
        const val MAX_TEXT: Int = 2_000

        /** Most messages of one edit; the engine leaves out the ones after them. */
        const val MAX_MESSAGES: Int = 5
    }
}

/**
 * What the scripts of a form did besides changing the document while a field was filled: the [messages] they have for the
 * reader; a [question] that was not answered, for which the edit was not made; whether the field [refused] the value, so
 * the edit changed nothing; and whether scripts [stopped] for good in this document because they ran for too long.
 */
data class ScriptOutcome(
    val messages: List<ScriptMessage> = emptyList(),
    val question: ScriptMessage? = null,
    val refused: Boolean = false,
    val stopped: Boolean = false,
) {
    init {
        require(messages.size <= ScriptMessage.MAX_MESSAGES) { "At most ${ScriptMessage.MAX_MESSAGES} messages" }
    }

    companion object {
        /** Scripts had nothing to say, or none ran. */
        val Nothing: ScriptOutcome = ScriptOutcome()
    }
}
