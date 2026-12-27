// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.PlainButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/**
 * Opens the system picker to create the copy the document is saved into, unless the reader is told about missing fields
 * first; tells [messages] if there is no picker.
 */
@Composable
private fun rememberSaveCopy(document: ShownDocument, actions: ChangeActions, messages: SnackbarHostState): () -> Unit {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_TYPE)) { copy: Uri? ->
        copy?.let { actions.saveCopy(it.toString()) }
    }
    return remember(document, create, messages) {
        {
            // In the screen's scope, as the picker can only be opened by the screen that asked.
            scope.launch {
                if (document.file.copyWaits()) return@launch
                try {
                    create.launch(document.name)
                } catch (expected: ActivityNotFoundException) {
                    messages.currentSnackbarData?.dismiss()
                    messages.showSnackbar(resources.getString(UiR.string.ui_no_picker), duration = SnackbarDuration.Long)
                }
            }
        }
    }
}

/**
 * Saving [document], and what the reader is asked and told about it ([SavePrompts]), and before it leaves the app another
 * way; [showFields] shows the fields still to be filled in, and Edit mode of its [modes] the marks not applied. Returns what
 * saves a copy.
 */
@Composable
internal fun rememberSaving(
    document: ShownDocument,
    actions: ChangeActions,
    messages: SnackbarHostState,
    modes: EditModes,
    showFields: () -> Unit,
): () -> Unit {
    val saveCopy = rememberSaveCopy(document, actions, messages)
    val showMarks = { modes.pageEdit.start(PageEditTool.RedactText) }
    SavePrompts(document.name, document.changes, actions, saveCopy, messages, document.file::restore, showMarks) {
        modes.fill.start()
        document.contents.fieldList.onlyMissing = true
        showFields()
    }
    val marks = document.changes.marks
    // What it goes on with is of this screen: the next one starts anew.
    DisposableEffect(marks) { onDispose(marks::dismiss) }
    marks.asking?.let { MarksDialog(it.count, R.string.viewer_marks_go_on, marks::dismiss, showMarks, goOn = marks::accept) }
    return saveCopy
}

/**
 * The questions and answers about the [changes] made to the document called [name]: whether to save before leaving,
 * why a save failed, whether to break its signatures, that it is saving (after a moment) and that it saved, and that a
 * change could not be made as the document is damaged; that required fields are empty, which [showMissing] shows
 * (docs/adr/0054-reset-flatten-xfa.md), or marks for redaction not applied, which [showMarks] shows
 * (docs/adr/0080-redaction.md); and whether to [restore] the edits kept from last time
 * (docs/adr/0037-unsaved-edits.md), or why they were not.
 */
@Composable
internal fun SavePrompts(
    name: String,
    changes: DocumentChanges,
    actions: ChangeActions,
    saveCopy: () -> Unit,
    messages: SnackbarHostState,
    restore: () -> Unit = {},
    showMarks: () -> Unit = {},
    showMissing: () -> Unit = {},
) {
    SaveMessages(changes, messages)
    when (val prompt = changes.prompt) {
        ChangesPrompt.Leaving -> UnsavedChangesDialog(name, changes.writable, actions, saveCopy)
        is ChangesPrompt.Failed -> SaveFailedDialog(prompt.problem, actions, saveCopy)
        is ChangesPrompt.Missing -> MissingFieldsDialog(
            count = prompt.count,
            dismiss = actions.dismiss,
            show = showMissing,
            save = {
                changes.missing.accept(prompt)
                if (prompt.copy) saveCopy() else actions.save()
            },
        )
        is ChangesPrompt.Marks -> MarksDialog(prompt.count, R.string.viewer_missing_save, actions.dismiss, showMarks) {
            changes.marks.accept(prompt)
            if (prompt.copy) saveCopy() else actions.save()
        }
        ChangesPrompt.Restore -> RestoreDialog(restore, changes.keeper)
        is ChangesPrompt.NotRestored -> NotRestoredDialog(prompt.reason, actions.dismiss)
        null -> changes.consent.asking?.let { SignaturesDialog(it, actions) }
    }
}

/** Says in [messages] that the document of [changes] is saving, once that takes a moment, that it saved, and what it did not take. */
@Composable
private fun SaveMessages(changes: DocumentChanges, messages: SnackbarHostState) {
    val resources = LocalResources.current
    LaunchedEffect(changes.saving) {
        if (!changes.saving) return@LaunchedEffect
        delay(SAVING_MESSAGE_DELAY_MS)
        messages.currentSnackbarData?.dismiss()
        messages.showSnackbar(resources.getString(R.string.viewer_saving), duration = SnackbarDuration.Indefinite)
    }
    LaunchedEffect(changes.saves) {
        if (changes.saves == 0) return@LaunchedEffect
        messages.currentSnackbarData?.dismiss()
        val text = if (changes.settledText.take()) R.string.viewer_saved_text_settled else R.string.viewer_saved
        messages.showSnackbar(resources.getString(text))
    }
    LaunchedEffect(changes.refused.last) {
        val notMade = changes.refused.last ?: return@LaunchedEffect
        val text = notMade.page?.let { resources.getString(R.string.viewer_edit_damaged, it + 1) }
            ?: resources.getString(R.string.viewer_edit_damaged_document)
        messages.currentSnackbarData?.dismiss()
        messages.showSnackbar(text, duration = SnackbarDuration.Long)
    }
    LaunchedEffect(changes.saving, changes.prompt) {
        // A message about saving goes once the save is over, whatever came of it.
        if (!changes.saving && changes.prompt != null) messages.currentSnackbarData?.dismiss()
    }
}

@Composable
private fun UnsavedChangesDialog(name: String, writable: Boolean, actions: ChangeActions, saveCopy: () -> Unit) {
    AlertDialog(
        onDismissRequest = actions.dismiss,
        modifier = Modifier.testTag(UNSAVED_CHANGES_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_unsaved_title, name)) },
        text = { Text(stringResource(R.string.viewer_unsaved_text)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = actions.discard) { Text(stringResource(R.string.viewer_unsaved_discard)) }
                PlainButton(onClick = actions.dismiss) { Text(stringResource(R.string.viewer_unsaved_keep)) }
                if (writable) {
                    PlainButton(onClick = actions.save) { Text(stringResource(R.string.viewer_save)) }
                } else {
                    PlainButton(onClick = saveCopy) { Text(stringResource(R.string.viewer_save_copy)) }
                }
            }
        },
    )
}

/** Says that required fields are empty, and saves anyway: the form's wish, not a rule (docs/adr/0054-reset-flatten-xfa.md). */
@Composable
private fun MissingFieldsDialog(count: Int, dismiss: () -> Unit, show: () -> Unit, save: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.testTag(MISSING_FIELDS_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_missing_title)) },
        text = { Text(pluralStringResource(R.plurals.viewer_missing_text, count, count)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = dismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = {
                        dismiss()
                        show()
                    },
                ) { Text(stringResource(R.string.viewer_missing_show)) }
                PlainButton(onClick = save) { Text(stringResource(R.string.viewer_missing_save)) }
            }
        },
    )
}

@Composable
private fun SaveFailedDialog(problem: SaveProblem, actions: ChangeActions, saveCopy: () -> Unit) {
    val (title, text) = when (problem) {
        SaveProblem.OriginalChanged -> R.string.viewer_save_changed_title to R.string.viewer_save_changed_text
        SaveProblem.WriteFailed -> R.string.viewer_save_failed_title to R.string.viewer_save_failed_text
        SaveProblem.NotWritten -> R.string.viewer_save_failed_title to R.string.viewer_save_not_written_text
    }
    AlertDialog(
        onDismissRequest = actions.dismiss,
        modifier = Modifier.testTag(SAVE_FAILED_DIALOG_TAG),
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
        confirmButton = {
            // Trying again is the main action where it can work (docs/design.md), else saving a copy.
            DialogButtons {
                PlainButton(onClick = actions.dismiss) { Text(stringResource(R.string.viewer_cancel)) }
                when (problem) {
                    SaveProblem.OriginalChanged -> FilledButton(onClick = saveCopy) { Text(stringResource(R.string.viewer_save_copy)) }
                    SaveProblem.WriteFailed -> {
                        PlainButton(onClick = saveCopy) { Text(stringResource(R.string.viewer_save_copy)) }
                        FilledButton(onClick = actions.save) { Text(stringResource(R.string.viewer_save_try_again)) }
                    }
                    SaveProblem.NotWritten -> FilledButton(onClick = actions.save) { Text(stringResource(R.string.viewer_save_try_again)) }
                }
            }
        },
    )
}

@Composable
private fun RestoreDialog(restore: () -> Unit, keeper: EditKeeper) {
    AlertDialog(
        // Put off: the edits stay until the next open, or until a new edit replaces them.
        onDismissRequest = keeper::keepOffered,
        modifier = Modifier.testTag(RESTORE_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_restore_title)) },
        text = { Text(stringResource(R.string.viewer_restore_text)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = keeper::discardOffered) { Text(stringResource(R.string.viewer_unsaved_discard)) }
                FilledButton(onClick = restore) { Text(stringResource(R.string.viewer_restore)) }
            }
        },
    )
}

@Composable
private fun NotRestoredDialog(reason: NotRestoredReason, dismiss: () -> Unit) {
    val text = when (reason) {
        NotRestoredReason.FileChanged -> R.string.viewer_not_restored_changed_text
        NotRestoredReason.OtherVersion -> R.string.viewer_not_restored_version_text
        NotRestoredReason.Incomplete -> R.string.viewer_not_restored_incomplete_text
    }
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.testTag(NOT_RESTORED_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_not_restored_title)) },
        text = { Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = dismiss) { Text(stringResource(UiR.string.ui_ok)) }
            }
        },
    )
}

@Composable
private fun SignaturesDialog(question: SignatureQuestion, actions: ChangeActions) {
    val (title, accept) = when (question) {
        SignatureQuestion.Pages -> R.string.viewer_signatures_pages_title to R.string.viewer_signatures_pages
        SignatureQuestion.PagesForbidden -> R.string.viewer_signatures_pages_forbidden_title to null
        SignatureQuestion.Editing -> R.string.viewer_signatures_edit_title to R.string.viewer_signatures_edit
        SignatureQuestion.Saving -> R.string.viewer_signatures_save_title to R.string.viewer_signatures_save
    }
    AlertDialog(
        onDismissRequest = actions.keepSignatures,
        modifier = Modifier.testTag(SIGNATURES_DIALOG_TAG),
        title = { Text(stringResource(title)) },
        text = {
            Text(
                stringResource(
                    when (question) {
                        SignatureQuestion.Pages -> R.string.viewer_signatures_pages_text
                        SignatureQuestion.PagesForbidden -> R.string.viewer_signatures_pages_forbidden_text
                        SignatureQuestion.Editing, SignatureQuestion.Saving -> R.string.viewer_signatures_text
                    },
                ),
            )
        },
        confirmButton = {
            DialogButtons {
                val leave = if (accept == null) UiR.string.ui_ok else R.string.viewer_cancel
                PlainButton(onClick = actions.keepSignatures) { Text(stringResource(leave)) }
                if (accept != null) PlainButton(onClick = actions.allowEditing) { Text(stringResource(accept)) }
            }
        },
    )
}

/** The type of the files the app makes. */
internal const val PDF_TYPE: String = "application/pdf"

/** A save that takes longer than this says so. */
private const val SAVING_MESSAGE_DELAY_MS = 500L

internal const val UNSAVED_CHANGES_DIALOG_TAG = "UnsavedChangesDialog"
internal const val MISSING_FIELDS_DIALOG_TAG = "MissingFieldsDialog"
internal const val SAVE_FAILED_DIALOG_TAG = "SaveFailedDialog"
internal const val SIGNATURES_DIALOG_TAG = "SignaturesDialog"
internal const val RESTORE_DIALOG_TAG = "RestoreDialog"
internal const val NOT_RESTORED_DIALOG_TAG = "NotRestoredDialog"
