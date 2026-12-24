// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Test tag of the dialog that asks before an edit of the whole document. */
internal const val WHOLE_EDIT_DIALOG_TAG: String = "whole_edit_dialog"

/**
 * An [edit] of the whole document that the menu offers as [menu]: the [question] the reader is asked first, and what they
 * are told after it ([done]), or if there was nothing to change ([none]).
 */
internal enum class WholeEdit(
    val edit: DocumentEdit,
    @StringRes val menu: Int,
    val question: Question,
    @StringRes val done: Int,
    @StringRes val none: Int,
) {
    /** Every annotation becomes part of its page (docs/adr/0046-outline-stamps-flattening.md). */
    FlattenAnnotations(
        DocumentEdit.FlattenAllAnnotations,
        R.string.viewer_flatten_menu,
        Question(R.string.viewer_flatten_title, R.string.viewer_flatten_text, R.string.viewer_flatten_confirm),
        R.string.viewer_flattened,
        R.string.viewer_flatten_none,
    ),

    /** Every field gets its default back (docs/adr/0054-reset-flatten-xfa.md). */
    ResetForm(
        DocumentEdit.ResetForm,
        R.string.viewer_reset_form_menu,
        Question(R.string.viewer_reset_form_title, R.string.viewer_reset_form_text, R.string.viewer_reset_form_confirm),
        R.string.viewer_reset_form_done,
        R.string.viewer_reset_form_none,
    ),

    /** Every field becomes part of its page (docs/adr/0054-reset-flatten-xfa.md). */
    FlattenForm(
        DocumentEdit.FlattenForm,
        R.string.viewer_flatten_form_menu,
        Question(R.string.viewer_flatten_form_title, R.string.viewer_flatten_form_text, R.string.viewer_flatten_confirm),
        R.string.viewer_flatten_form_done,
        R.string.viewer_flatten_form_none,
    ),
    ;

    /** What the dialog says: its [title], its [text] and the button that makes the edit. */
    class Question(@StringRes val title: Int, @StringRes val text: Int, @StringRes val confirm: Int)
}

/**
 * The edits of the whole of [document] the menu offers, each made once the reader confirmed it ([asking] is the one they
 * are asked about); the reader is told in [messages], with Undo.
 */
@Stable
internal class WholeEditCommands(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: Resources,
    asking: MutableState<WholeEdit?>,
) {
    var asking: WholeEdit? by asking
        private set

    /** Those the document can take: only a PDF has annotations, and only one with a form has fields. */
    val offered: List<WholeEdit>
        get() = when {
            document.properties.info.version == null -> emptyList()
            document.hasForm -> WholeEdit.entries
            else -> listOf(WholeEdit.FlattenAnnotations)
        }

    fun ask(edit: WholeEdit) {
        asking = edit
    }

    fun dismiss() {
        asking = null
    }

    /** Makes the edit asked about, once editing is allowed. */
    fun confirm() {
        val chosen = asking ?: return
        asking = null
        document.changes.consent.startEditing { scope.launch { make(chosen) } }
    }

    private suspend fun make(chosen: WholeEdit) {
        try {
            if (document.file.edit(chosen.edit).changedAnything) {
                val _ = offerUndo(document.file, messages, resources, resources.getString(chosen.done))
            } else {
                messages.currentSnackbarData?.dismiss()
                messages.showSnackbar(resources.getString(chosen.none))
            }
        } catch (expected: EngineException) {
            // The viewer says so: the engine stopped, or the document is damaged.
        } catch (expected: IllegalStateException) {
            // Nothing left to undo: another change took it already.
        }
    }
}

/** The commands that change the whole of [document], telling the reader in [messages]; the question survives rotation. */
@Composable
internal fun rememberWholeEditCommands(document: ShownDocument, messages: SnackbarHostState): WholeEditCommands {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val asking = rememberSaveable(document) { mutableStateOf<WholeEdit?>(null) }
    return remember(document, messages, resources) { WholeEditCommands(document, scope, messages, resources, asking) }
}

/** While [commands] asks: whether to make the edit. */
@Composable
internal fun WholeEditDialog(commands: WholeEditCommands) {
    val question = commands.asking?.question ?: return
    AlertDialog(
        onDismissRequest = commands::dismiss,
        modifier = Modifier.testTag(WHOLE_EDIT_DIALOG_TAG),
        title = { Text(stringResource(question.title)) },
        text = { Text(stringResource(question.text)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = commands::dismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = commands::confirm) { Text(stringResource(question.confirm)) }
            }
        },
    )
}
