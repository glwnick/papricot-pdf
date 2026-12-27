// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton

/** Test tags of the field with the pages to mark, and of the dialog that asks before what is marked goes. */
internal const val REDACT_PAGES_FIELD_TAG: String = "redact_pages_field"
internal const val APPLY_REDACTION_DIALOG_TAG: String = "apply_redaction_dialog"

/** Test tag of the dialog that says that marks were not applied. */
internal const val MARKS_DIALOG_TAG: String = "marks_dialog"

/** What the reader is asked while they redact (docs/adr/0080-redaction.md), if anything. */
@Composable
internal fun RedactionDialogs(redaction: PageRedaction, messages: SnackbarHostState) {
    val dismiss = { redaction.asking = null }
    when (redaction.asking) {
        RedactionDialog.Find -> FindToMarkDialog(redaction, dismiss)
        RedactionDialog.Pages -> MarkPagesDialog(redaction, dismiss)
        RedactionDialog.Apply -> ApplyRedactionDialog(redaction, messages, dismiss)
        null -> Unit
    }
}

/** Asks which pages to mark whole. */
@Composable
private fun MarkPagesDialog(redaction: PageRedaction, onDismiss: () -> Unit) {
    val count = redaction.document.pageCount
    val typed = rememberTextFieldState()
    val pages = pagesIn(typed.text.toString(), count).orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_redact_pages_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.viewer_redact_pages_text))
                OutlinedTextField(
                    state = typed,
                    modifier = Modifier.fillMaxWidth().testTag(REDACT_PAGES_FIELD_TAG),
                    label = { Text(stringResource(R.string.viewer_split_ranges_label)) },
                    supportingText = { Text(stringResource(R.string.viewer_pictures_pages_hint, count)) },
                    // Nothing written yet is not wrong.
                    isError = pages.isEmpty() && typed.text.isNotBlank(),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                )
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = {
                        redaction.mark(pages.map { DocumentEdit.RedactionArea(PageIndex(it)) }) {}
                        onDismiss()
                    },
                    enabled = pages.isNotEmpty(),
                ) { Text(stringResource(R.string.viewer_redact_mark_button)) }
            }
        },
    )
}

/** What there is to take out: the marks, and what else the document holds. */
private class ToTakeOut(val marks: PendingRedactions, val hidden: Map<HiddenData, Int>)

/** Kinds of hidden data nobody misses, which go unless the reader says otherwise: what was redacted may be in them. */
private val UNMISSED = setOf(HiddenData.Layers, HiddenData.Thumbnails, HiddenData.PrivateData)

/** Says what taking out what is marked means, asks what else is to go with it, and does it. */
@Composable
private fun ApplyRedactionDialog(redaction: PageRedaction, messages: SnackbarHostState, onDismiss: () -> Unit) {
    val document = redaction.document
    var found by remember { mutableStateOf<ToTakeOut?>(null) }
    var isUnreadable by remember { mutableStateOf(false) }
    var isApplying by remember { mutableStateOf(false) }
    var titles by rememberSaveable { mutableStateOf(true) }
    // As the reader left them, once they chose.
    var chosen by rememberSaveable { mutableStateOf<Set<HiddenData>>(UNMISSED) }
    LaunchedEffect(document) {
        val marks = document.contents.readPendingRedactions()
        // It only goes along: a document too damaged to find it in still loses what is marked.
        val hidden = document.contents.readHiddenData().orEmpty()
        if (marks == null) isUnreadable = true else found = ToTakeOut(marks, hidden - HiddenData.EarlierVersions)
    }
    val now = found
    val resources = LocalResources.current
    val apply = { what: ToTakeOut ->
        isApplying = true
        val edit = DocumentEdit.ApplyRedactions(titles && what.marks.titles > 0, chosen.filterTo(mutableSetOf()) { it in what.hidden })
        redaction.apply(edit, then = onDismiss) {
            val _ = offerUndo(document.file, messages, resources, resources.getString(R.string.viewer_redact_applied))
        }
    }
    AlertDialog(
        onDismissRequest = { if (!isApplying) onDismiss() },
        modifier = Modifier.testTag(APPLY_REDACTION_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_redact_apply_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when {
                    isUnreadable -> Text(stringResource(R.string.viewer_redact_unreadable))
                    now == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    now.marks.marks == 0 -> Text(stringResource(R.string.viewer_redact_none))
                    else -> {
                        val marks = now.marks.marks
                        Text(
                            pluralStringResource(R.plurals.viewer_redact_apply_text, marks, marks),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(stringResource(R.string.viewer_redact_apply_copy))
                        Others(now, titles, { titles = it }, chosen, isEnabled = !isApplying) { chosen = it }
                    }
                }
                if (isApplying) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss, enabled = !isApplying) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = { now?.let(apply) },
                    enabled = now != null && now.marks.marks > 0 && !isApplying,
                ) { Text(stringResource(R.string.viewer_redact_apply)) }
            }
        },
    )
}

/** What else can go with what is marked: the same words in [titles], and the [chosen] hidden data of [found]. */
@Composable
private fun Others(
    found: ToTakeOut,
    titles: Boolean,
    onTitles: (Boolean) -> Unit,
    chosen: Set<HiddenData>,
    isEnabled: Boolean,
    onChosen: (Set<HiddenData>) -> Unit,
) {
    if (found.marks.titles == 0 && found.hidden.isEmpty()) return
    Column {
        Text(stringResource(R.string.viewer_redact_others), Modifier.padding(bottom = 8.dp))
        val count = found.marks.titles
        if (count > 0) {
            val name = pluralStringResource(R.plurals.viewer_redact_titles, count, count)
            CheckRow(name, stringResource(R.string.viewer_redact_titles_hint), titles, isEnabled, onTitles)
        }
        for ((kind, number) in found.hidden) {
            HiddenDataRow(kind, number, kind in chosen, isEnabled) { onChosen(if (it) chosen + kind else chosen - kind) }
        }
    }
}

/** Says that [count] marks for redaction hide nothing yet; [goOnLabel] goes on all the same (docs/adr/0080-redaction.md). */
@Composable
internal fun MarksDialog(count: Int, @StringRes goOnLabel: Int, dismiss: () -> Unit, show: () -> Unit, goOn: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.testTag(MARKS_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_marks_title)) },
        text = { Text(pluralStringResource(R.plurals.viewer_marks_text, count, count)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = dismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = {
                        dismiss()
                        show()
                    },
                ) { Text(stringResource(R.string.viewer_marks_show)) }
                PlainButton(onClick = goOn) { Text(stringResource(goOnLabel)) }
            }
        },
    )
}
