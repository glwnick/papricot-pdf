// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the details dialog's title field. */
internal const val DETAILS_TITLE_TAG: String = "details_title"

/** How tall a field gets before its text scrolls. */
private const val MAX_LINES = 6

/** What [document] says of itself: as it was read last, until it is read in full and as edits left it. */
@Composable
internal fun detailsOf(document: ShownDocument): DocumentMetadata {
    LaunchedEffect(document, document.changes.detailsVersion) { val _ = document.contents.readDetails() }
    return document.contents.details
}

/**
 * Changes the title, author, subject and keywords of [document] (docs/adr/0073-tools-and-document-details.md) as one edit, made in
 * [scope], which outlives the dialog, and told in [messages] with Undo.
 */
@Composable
internal fun DetailsDialog(document: ShownDocument, messages: SnackbarHostState, scope: CoroutineScope, onDismiss: () -> Unit) {
    val title = rememberTextFieldState()
    val author = rememberTextFieldState()
    val subject = rememberTextFieldState()
    val keywords = rememberTextFieldState()
    // Read once: what the reader typed since stays when the screen turns.
    var isRead by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(document) {
        if (isRead) return@LaunchedEffect
        val now = document.contents.readDetails()
        title.setTextAndPlaceCursorAtEnd(now.title.orEmpty())
        author.setTextAndPlaceCursorAtEnd(now.author.orEmpty())
        subject.setTextAndPlaceCursorAtEnd(now.subject.orEmpty())
        keywords.setTextAndPlaceCursorAtEnd(now.keywords.orEmpty())
        isRead = true
    }
    val resources = LocalResources.current
    val change = {
        val edit = DocumentEdit.SetDetails("${title.text}", "${author.text}", "${subject.text}", "${keywords.text}")
        onDismiss()
        document.changes.consent.startEditing { scope.launch { make(edit, document, messages, resources) } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_details_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailField(title, R.string.viewer_properties_title, isRead, Modifier.testTag(DETAILS_TITLE_TAG))
                DetailField(author, R.string.viewer_properties_author, isRead, capitalization = KeyboardCapitalization.Words)
                DetailField(subject, R.string.viewer_properties_subject, isRead)
                DetailField(
                    keywords,
                    R.string.viewer_properties_keywords,
                    isRead,
                    capitalization = KeyboardCapitalization.None,
                    hint = R.string.viewer_details_keywords_hint,
                )
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = change, enabled = isRead) { Text(stringResource(R.string.viewer_details_change)) }
            }
        },
    )
}

private suspend fun make(edit: DocumentEdit, document: ShownDocument, messages: SnackbarHostState, resources: Resources) {
    try {
        if (document.file.edit(edit).changedAnything) {
            val _ = offerUndo(document.file, messages, resources, resources.getString(R.string.viewer_details_changed))
        }
    } catch (expected: EngineException) {
        // The viewer says so: the engine stopped, or the document is damaged.
    } catch (expected: IllegalStateException) {
        // Nothing left to undo: another change took it already.
    }
}

@Composable
private fun DetailField(
    text: TextFieldState,
    label: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
    hint: Int? = null,
) {
    OutlinedTextField(
        state = text,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        inputTransformation = InputTransformation.maxLengthTrim(DocumentMetadata.MAX_TEXT),
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = MAX_LINES),
        // The document's own words keep their direction.
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
        label = { Text(stringResource(label)) },
        supportingText = hint?.let { { Text(stringResource(it)) } },
        keyboardOptions = KeyboardOptions(capitalization = capitalization, imeAction = ImeAction.Default),
    )
}

/**
 * The title of the properties sheet, and beside it, or below where large text needs the room, the way
 * to change the document's details.
 */
@Composable
internal fun PropertiesTitle(canEdit: Boolean, onEdit: () -> Unit) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            // The button's words line up with the title where it goes below: it has 12 dp of its own beside them.
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.viewer_properties),
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        if (canEdit) DisableSelection { PlainButton(onClick = onEdit) { Text(stringResource(UiR.string.ui_tool_details)) } }
    }
}
