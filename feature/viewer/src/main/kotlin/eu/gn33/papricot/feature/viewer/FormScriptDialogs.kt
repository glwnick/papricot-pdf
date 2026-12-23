// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.DocumentFields
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The dialogs for what the scripts of a form ask and say ([talk], docs/adr/0053-form-scripts.md). The document's own words
 * are always shown under the app's title saying whose they are, so a form cannot pose as the app. A value the form did not
 * take can be written on from what the reader typed, with [writeAgain]; [fields] tell what it takes.
 */
@Composable
internal fun FormScriptDialogs(talk: FormScriptTalk, fields: DocumentFields, writeAgain: (DocumentEdit.FillField) -> Unit) {
    val question = talk.question
    if (question != null) {
        QuestionDialog(question, talk::answer)
        return
    }
    when (val notice = talk.notice) {
        null -> Unit
        is ScriptNotice.Said -> OkDialog(stringResource(R.string.viewer_script_message), talk::dismiss) { Messages(notice.messages) }
        ScriptNotice.Stopped -> OkDialog(stringResource(R.string.viewer_script_stopped_title), talk::dismiss) {
            Text(stringResource(R.string.viewer_script_stopped_text))
        }
        is ScriptNotice.Refused -> {
            val typed = notice.edit as? DocumentEdit.FillField
            val widget = fields.widget(notice.edit.page.value, notice.edit.widget)
            if (typed == null) {
                OkDialog(stringResource(R.string.viewer_script_refused_title), talk::dismiss) {
                    Refusal(stringResource(R.string.viewer_script_refused_choice), notice.messages)
                }
            } else {
                RefusedDialog(widget, notice.messages, talk::dismiss) {
                    talk.dismiss()
                    writeAgain(typed)
                }
            }
        }
    }
}

@Composable
private fun QuestionDialog(question: ScriptMessage, answer: (ScriptButton) -> Unit) {
    AlertDialog(
        onDismissRequest = { answer(question.buttons.closed) },
        modifier = Modifier.testTag(SCRIPT_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_script_question)) },
        text = { DialogText { Messages(listOf(question)) } },
        confirmButton = {
            // From the one that leaves things as they are to the main one, as in the app's own dialogs.
            DialogButtons {
                for (button in question.buttons.buttons.asReversed()) {
                    PlainButton(onClick = { answer(button) }) { Text(stringResource(button.label)) }
                }
            }
        },
    )
}

@Composable
private fun RefusedDialog(widget: FormWidget?, messages: List<ScriptMessage>, discard: () -> Unit, edit: () -> Unit) {
    AlertDialog(
        onDismissRequest = discard,
        modifier = Modifier.testTag(SCRIPT_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_script_refused_title)) },
        text = { DialogText { Refusal(expected(widget), messages) } },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = discard) { Text(stringResource(R.string.viewer_script_discard)) }
                PlainButton(onClick = edit) { Text(stringResource(R.string.viewer_script_edit)) }
            }
        },
    )
}

@Composable
private fun OkDialog(title: String, dismiss: () -> Unit, text: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.testTag(SCRIPT_DIALOG_TAG),
        title = { Text(title) },
        text = { DialogText(text) },
        confirmButton = { DialogButtons { PlainButton(onClick = dismiss) { Text(stringResource(UiR.string.ui_ok)) } } },
    )
}

/** A dialog's text, which scrolls when long, as a document's own may be. */
@Composable
private fun DialogText(text: @Composable () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) { text() }
}

/** Why a field did not take a value: in the form's words if it said something, else [expected]. */
@Composable
private fun Refusal(expected: String, messages: List<ScriptMessage>) {
    if (messages.isEmpty()) {
        Text(expected)
    } else {
        Text(stringResource(R.string.viewer_script_refused_said))
        Messages(messages)
    }
}

/** What the document says, each message in the direction of its own language, whatever the app's. */
@Composable
private fun Messages(messages: List<ScriptMessage>) {
    val ownDirection = LocalTextStyle.current.copy(textDirection = TextDirection.Content)
    messages.forEach { Text(it.text, style = ownDirection) }
}

/** What [widget] takes, in the app's words. */
@Composable
private fun expected(widget: FormWidget?): String = when (widget?.format) {
    TextFormat.Number -> stringResource(R.string.viewer_script_refused_number)
    TextFormat.Date -> if (widget.datePattern.isEmpty()) {
        stringResource(R.string.viewer_script_refused_other)
    } else {
        stringResource(R.string.viewer_script_refused_date, widget.datePattern)
    }
    TextFormat.Time -> stringResource(R.string.viewer_script_refused_time)
    TextFormat.Special, TextFormat.None, null -> stringResource(R.string.viewer_script_refused_other)
}

private val ScriptButton.label: Int
    get() = when (this) {
        ScriptButton.Ok -> UiR.string.ui_ok
        ScriptButton.Cancel -> R.string.viewer_script_cancel
        ScriptButton.Yes -> R.string.viewer_script_yes
        ScriptButton.No -> R.string.viewer_script_no
    }

/** Opens the field [refused] was typed in, one of [fields], again with what the reader wrote, which its form did not take. */
internal fun FillMode.writeAgain(refused: DocumentEdit.FillField, fields: DocumentFields) {
    val widget = fields.widget(refused.page.value, refused.widget) ?: return
    if (!isOn) start()
    goTo(FieldAt(refused.page.value, widget))
    open?.text?.setTextAndPlaceCursorAtEnd(refused.value)
}

internal const val SCRIPT_DIALOG_TAG = "ScriptDialog"
