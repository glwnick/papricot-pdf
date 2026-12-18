// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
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

/** Test tag of the dialog that asks before flattening every annotation. */
internal const val FLATTEN_DIALOG_TAG: String = "flatten_dialog"

/**
 * Flattening every annotation of [document] into its pages (docs/adr/0046-outline-stamps-flattening.md), once the reader
 * confirmed it ([asking] while the question is open); the reader is told in [messages], with Undo.
 */
@Stable
internal class FlattenCommands(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: Resources,
    asking: MutableState<Boolean>,
) {
    var asking: Boolean by asking
        private set

    /** Whether the document can have annotations to flatten: a PDF. */
    val isOffered: Boolean get() = document.properties.info.version != null

    fun ask() {
        asking = true
    }

    fun dismiss() {
        asking = false
    }

    /** Flattens every annotation, once editing is allowed. */
    fun flattenAll() {
        asking = false
        document.changes.consent.startEditing {
            scope.launch {
                try {
                    val result = document.file.edit(DocumentEdit.FlattenAllAnnotations)
                    if (!result.changedAnything) {
                        messages.currentSnackbarData?.dismiss()
                        messages.showSnackbar(resources.getString(R.string.viewer_flatten_none))
                    } else {
                        val _ = offerUndo(document.file, messages, resources, resources.getString(R.string.viewer_flattened))
                    }
                } catch (expected: EngineException) {
                    // The viewer says so: the engine stopped, or the document is damaged.
                } catch (expected: IllegalStateException) {
                    // Nothing left to undo: another change took it already.
                }
            }
        }
    }
}

/** The commands that flatten [document], telling the reader in [messages]; the question survives rotation. */
@Composable
internal fun rememberFlattenCommands(document: ShownDocument, messages: SnackbarHostState): FlattenCommands {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val asking = rememberSaveable(document) { mutableStateOf(false) }
    return remember(document, messages, resources) { FlattenCommands(document, scope, messages, resources, asking) }
}

/** While [commands] asks: whether to flatten every annotation. */
@Composable
internal fun FlattenDialog(commands: FlattenCommands) {
    if (!commands.asking) return
    AlertDialog(
        onDismissRequest = commands::dismiss,
        modifier = Modifier.testTag(FLATTEN_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_flatten_title)) },
        text = { Text(stringResource(R.string.viewer_flatten_text)) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = commands::dismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = commands::flattenAll) { Text(stringResource(R.string.viewer_flatten_confirm)) }
            }
        },
    )
}
