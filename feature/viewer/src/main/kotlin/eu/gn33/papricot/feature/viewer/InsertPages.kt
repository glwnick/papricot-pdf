// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.PrivateKeyboard
import kotlinx.coroutines.delay
import eu.gn33.papricot.core.ui.R as UiR

internal const val INSERT_BLANK_TAG: String = "insert_blank"
internal const val INSERT_PDF_TAG: String = "insert_pdf"
internal const val INSERT_PICTURES_TAG: String = "insert_pictures"

/** Test tag of the field that says which pages of another PDF come in. */
internal const val INSERT_RANGE_TAG: String = "insert_range"

/** Test tag of the dialog that asks where new pages go, and of its button that puts them there. */
internal const val INSERT_CONFIRM_TAG: String = "insert_confirm"

/**
 * The ways to put new pages in with [insertion], which the organizer offers while no page is selected
 * (docs/adr/0068-inserting-pages.md).
 */
@Composable
internal fun insertActions(insertion: PageInsertion): List<BarItem> {
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) insertion.startPdf(uri)
    }
    val pickPictures = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) insertion.start(NewPages.Pictures(it))
    }
    val isFree = insertion.step == null
    val picking = { pick: () -> Unit ->
        try {
            pick()
        } catch (expected: ActivityNotFoundException) {
            insertion.noPicker()
        }
    }
    return listOf(
        BarItem(R.string.viewer_insert_blank, UiR.drawable.ic_note_add_24, INSERT_BLANK_TAG, isFree) { insertion.start(NewPages.Blank) },
        BarItem(R.string.viewer_insert_pdf, UiR.drawable.ic_picture_as_pdf_24, INSERT_PDF_TAG, isFree) {
            picking { pickPdf.launch(arrayOf(PDF_TYPE)) }
        },
        BarItem(R.string.viewer_insert_pictures, UiR.drawable.ic_add_photo_alternate_24, INSERT_PICTURES_TAG, isFree) {
            picking { pickPictures.launch(arrayOf("image/*")) }
        },
    )
}

/** Asks what inserting pages into [document] needs to know, beside [page] at first, and tells in [messages] what went wrong. */
@Composable
internal fun InsertionDialogs(document: ShownDocument, page: Int, messages: SnackbarHostState) {
    val insertion = document.insertion
    when (val step = insertion.step) {
        null -> Unit
        is InsertionStep.Working -> WorkingDialog(step.canStop, insertion::cancel)
        is InsertionStep.Locked -> LockedDialog(step.prompt, insertion::unlock, insertion::cancel)
        is InsertionStep.Asking -> InsertPagesDialog(step.pages, page, document.pageLabels, insertion::cancel) { choice ->
            insertion.insert(choice, beside = document.pageSizes[(choice.before - 1).coerceIn(document.pageSizes.indices)])
        }
    }
    val problem = insertion.problem
    val resources = LocalResources.current
    LaunchedEffect(problem) {
        if (problem == null) return@LaunchedEffect
        val text = when (problem) {
            is InsertionProblem.Damaged -> resources.getString(R.string.viewer_insert_damaged, problem.name)
            InsertionProblem.Unreadable -> resources.getString(R.string.viewer_insert_unreadable)
            is InsertionProblem.Picture -> resources.getString(R.string.viewer_insert_picture_unreadable, problem.number)
            InsertionProblem.TooMany -> resources.getString(R.string.viewer_insert_too_many)
            InsertionProblem.NoPicker -> resources.getString(UiR.string.ui_no_picker)
            InsertionProblem.NoSpace -> resources.getString(R.string.viewer_insert_no_space)
        }
        val _ = messages.showSnackbar(text)
        insertion.told()
    }
}

@Composable
private fun InsertPagesDialog(pages: NewPages, page: Int, labels: PageLabels, onDismiss: () -> Unit, onInsert: (InsertChoice) -> Unit) {
    val place = rememberPagePlace(labels, first = nameOf(PageIndex(page), labels), after = true)
    val range = rememberTextFieldState()
    var size by rememberSaveable { mutableStateOf(BlankSize.AsNeighbor) }
    val count = (pages as? NewPages.OfPdf)?.count ?: 0
    val chosen = if (range.text.isBlank()) (0 until count).toList() else pagesIn(range.text.toString(), count)
    val choice = place.before?.let { before -> chosen?.let { InsertChoice(before, it, size) } }
    val insert: () -> Unit = { choice?.let(onInsert) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleOf(pages)) },
        text = {
            // The keyboard leaves little room for it on a small screen.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (pages) {
                    NewPages.Blank -> BlankSizes(size) { size = it }
                    is NewPages.OfPdf -> if (count > 1) RangeField(range, count, isWrong = chosen == null)
                    is NewPages.Pictures -> Unit
                }
                PagePlaceChoice(place, labels, onDone = insert)
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = insert, enabled = choice != null, modifier = Modifier.testTag(INSERT_CONFIRM_TAG)) {
                    Text(stringResource(R.string.viewer_insert))
                }
            }
        },
    )
}

@Composable
private fun titleOf(pages: NewPages): String = when (pages) {
    NewPages.Blank -> stringResource(R.string.viewer_insert_blank_title)
    is NewPages.OfPdf -> stringResource(R.string.viewer_insert_pdf_title, pages.name)
    is NewPages.Pictures -> pluralStringResource(R.plurals.viewer_insert_pictures_title, pages.uris.size, pages.uris.size)
}

@Composable
private fun BlankSizes(chosen: BlankSize, onChoose: (BlankSize) -> Unit) {
    Column(Modifier.selectableGroup().padding(bottom = 16.dp)) {
        for (size in BlankSize.entries) RadioChoice(stringResource(size.label), chosen = size == chosen) { onChoose(size) }
    }
}

private val BlankSize.label: Int
    get() = when (this) {
        BlankSize.AsNeighbor -> R.string.viewer_insert_size_neighbor
        BlankSize.A4 -> R.string.viewer_insert_size_a4
        BlankSize.Letter -> R.string.viewer_insert_size_letter
    }

/** Which of the [count] pages of the other document come in: all of them while [range] is empty. */
@Composable
private fun RangeField(range: TextFieldState, count: Int, isWrong: Boolean) {
    OutlinedTextField(
        state = range,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag(INSERT_RANGE_TAG),
        label = { Text(stringResource(R.string.viewer_insert_range)) },
        supportingText = {
            Text(stringResource(if (isWrong) R.string.viewer_insert_range_wrong else R.string.viewer_insert_range_hint, count))
        },
        isError = isWrong,
        lineLimits = TextFieldLineLimits.SingleLine,
        // A keyboard with digits and "-" and ",", which the one for numbers alone may lack.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
    )
}

/** Asks for the password of the document chosen, as [PasswordPrompt] does for one that is opened. */
@Composable
private fun LockedDialog(prompt: ViewerUiState.NeedsPassword, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    // Not saved, as saved state can be written to disk, and passwords must never be.
    val password = remember(prompt.attempt) { TextFieldState() }
    val focus = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed, prompt.attempt) { if (placed) focus.requestFocus() }
    val submit = { if (password.text.isNotEmpty()) onSubmit(password.text.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_password_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.viewer_password_body, prompt.name))
                PrivateKeyboard {
                    OutlinedSecureTextField(
                        state = password,
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).focusRequester(focus).onPlaced { placed = true },
                        label = { Text(stringResource(R.string.viewer_password_label)) },
                        supportingText = if (prompt.wrongPassword) {
                            { Text(stringResource(R.string.viewer_password_wrong)) }
                        } else {
                            null
                        },
                        isError = prompt.wrongPassword,
                        enabled = !prompt.checking,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        onKeyboardAction = { submit() },
                    )
                }
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = submit, enabled = password.text.isNotEmpty() && !prompt.checking) {
                    Text(stringResource(R.string.viewer_password_open))
                }
            }
        },
    )
}

/** Shown while a document opens or pages are put in, once that takes long enough to be noticed. */
@Composable
private fun WorkingDialog(canStop: Boolean, onCancel: () -> Unit) {
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(NOTICED_MS)
        isLong = true
    }
    if (!isLong) return
    AlertDialog(
        onDismissRequest = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                CircularProgressIndicator()
                Text(
                    stringResource(R.string.viewer_insert_working),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        },
        confirmButton = { PlainButton(onClick = onCancel, enabled = canStop) { Text(stringResource(R.string.viewer_cancel)) } },
    )
}

private const val NOTICED_MS = 300L
