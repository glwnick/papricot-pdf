// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Test tag of the dialog that lists what a document holds besides its pages. */
internal const val HIDDEN_DATA_DIALOG_TAG: String = "hidden_data_dialog"

/** What a reader sees on the pages, so it stays unless they say otherwise. */
private val SEEN = setOf(HiddenData.Comments, HiddenData.Links)

/** What came of looking for hidden data. */
private sealed interface Found {
    data object Looking : Found

    data object Unreadable : Found

    data class Data(val kinds: Map<HiddenData, Int>) : Found
}

/**
 * Lists what [document] holds besides what its pages show, and takes out what the reader leaves chosen
 * (docs/adr/0075-removing-hidden-data.md) as one edit, made in [scope], which outlives the dialog, and told in [messages] with Undo.
 */
@Composable
internal fun HiddenDataDialog(document: ShownDocument, messages: SnackbarHostState, scope: CoroutineScope, onDismiss: () -> Unit) {
    var found by remember(document) { mutableStateOf<Found>(Found.Looking) }
    // Kinds left out, as what is found is chosen until the reader says otherwise.
    var left by rememberSaveable(document) { mutableStateOf<Set<HiddenData>>(SEEN) }
    var isRemoving by remember { mutableStateOf(false) }
    LaunchedEffect(document) { found = document.contents.readHiddenData()?.let(Found::Data) ?: Found.Unreadable }
    val kinds = (found as? Found.Data)?.kinds.orEmpty()
    val chosen = kinds.keys - left
    val resources = LocalResources.current
    val remove = {
        isRemoving = true
        val edit = DocumentEdit.RemoveHiddenData(chosen.toSet())
        scope.launch {
            val isRemoved = try {
                document.file.edit(edit).changedAnything
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, or the document is damaged.
                false
            } finally {
                onDismiss()
            }
            if (isRemoved) offerUndo(document, messages, resources)
        }
    }
    AlertDialog(
        onDismissRequest = { if (!isRemoving) onDismiss() },
        modifier = Modifier.testTag(HIDDEN_DATA_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_hidden_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Summary(found)
                if (kinds.isNotEmpty()) {
                    Column {
                        for ((kind, count) in kinds) {
                            // Whatever goes leaves the file only with the versions before it, which hold it still.
                            val isForced = kind == HiddenData.EarlierVersions && (chosen - kind).isNotEmpty()
                            HiddenDataRow(kind, count, isChosen = kind in chosen || isForced, isEnabled = !isForced && !isRemoving) {
                                left = if (it) left - kind else left + kind
                            }
                        }
                    }
                    Text(stringResource(R.string.viewer_hidden_save))
                }
                if (isRemoving) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            DialogButtons {
                if (kinds.isEmpty()) {
                    PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_close)) }
                } else {
                    PlainButton(onClick = onDismiss, enabled = !isRemoving) { Text(stringResource(R.string.viewer_cancel)) }
                    PlainButton(onClick = { val _ = remove() }, enabled = chosen.isNotEmpty() && !isRemoving) {
                        Text(stringResource(R.string.viewer_hidden_remove))
                    }
                }
            }
        },
    )
}

/** Tells in [messages] what is left to do, with Undo. */
private suspend fun offerUndo(document: ShownDocument, messages: SnackbarHostState, resources: Resources) {
    try {
        val _ = offerUndo(document.file, messages, resources, resources.getString(R.string.viewer_hidden_removed))
    } catch (expected: EngineException) {
        // The viewer says so: the engine stopped.
    } catch (expected: IllegalStateException) {
        // Nothing left to undo: another change took it already.
    }
}

/** What was found, or that it is still being looked for. */
@Composable
private fun Summary(found: Found) {
    val text = when (found) {
        Found.Looking -> R.string.viewer_hidden_looking
        Found.Unreadable -> R.string.viewer_hidden_unreadable
        is Found.Data -> if (found.kinds.isEmpty()) R.string.viewer_hidden_none else R.string.viewer_hidden_found
    }
    Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (found == Found.Looking) LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** [kind] of hidden data, of which there are [count], to choose. */
@Composable
internal fun HiddenDataRow(kind: HiddenData, count: Int, isChosen: Boolean, isEnabled: Boolean, onChange: (Boolean) -> Unit) =
    CheckRow(nameOf(kind, count), hintOf(kind)?.let { stringResource(it) }, isChosen, isEnabled, onChange)

/** A row to choose something with: its [name], and a [hint] of what a reader may need to know of it. */
@Composable
internal fun CheckRow(name: String, hint: String?, isChosen: Boolean, isEnabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = isChosen, enabled = isEnabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = isChosen, onCheckedChange = null, enabled = isEnabled)
        Column(Modifier.padding(start = 16.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun nameOf(kind: HiddenData, count: Int): String = when (kind) {
    HiddenData.Details -> stringResource(R.string.viewer_hidden_details)
    HiddenData.Scripts -> stringResource(R.string.viewer_hidden_scripts)
    HiddenData.Attachments -> pluralStringResource(R.plurals.viewer_hidden_attachments, count, count)
    HiddenData.Layers -> pluralStringResource(R.plurals.viewer_hidden_layers, count, count)
    HiddenData.Thumbnails -> stringResource(R.string.viewer_hidden_thumbnails)
    HiddenData.PrivateData -> stringResource(R.string.viewer_hidden_private)
    HiddenData.EarlierVersions -> stringResource(R.string.viewer_hidden_versions)
    HiddenData.Comments -> pluralStringResource(R.plurals.viewer_hidden_comments, count, count)
    HiddenData.Links -> pluralStringResource(R.plurals.viewer_hidden_links, count, count)
}

/** What a reader may need to know of [kind] before it goes; null if its name says it all. */
private fun hintOf(kind: HiddenData): Int? = when (kind) {
    HiddenData.Details -> R.string.viewer_hidden_details_hint
    HiddenData.Scripts -> R.string.viewer_hidden_scripts_hint
    HiddenData.PrivateData -> R.string.viewer_hidden_private_hint
    HiddenData.EarlierVersions -> R.string.viewer_hidden_versions_hint
    HiddenData.Comments -> R.string.viewer_hidden_comments_hint
    HiddenData.Links -> R.string.viewer_hidden_links_hint
    HiddenData.Attachments, HiddenData.Layers, HiddenData.Thumbnails -> null
}
