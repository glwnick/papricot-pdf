// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.RadioChoice

/** Test tag of the dialog that makes a document smaller. */
internal const val COMPRESSION_DIALOG_TAG: String = "compression_dialog"

/** Below this share of the size now, in percent, saying how much is saved would only look like nothing. */
private const val LEAST_SAVED_PERCENT = 1
private const val ALL_PERCENT = 100

/** Makes [document] smaller at the level the reader chooses (docs/adr/0076-compressing.md), in its own file or in a copy. */
@Composable
internal fun CompressionDialog(document: ShownDocument, onDismiss: () -> Unit) {
    val compression = document.file.compression
    val rewrite = compression.rewrite
    var level by rememberSaveable { mutableStateOf(CompressionLevel.Balanced) }
    val close = {
        compression.close()
        onDismiss()
    }
    LaunchedEffect(document) { compression.open() }
    AskForCopy(document, rewrite)
    val isReady = !rewrite.isWorking && !compression.isUnreadable
    AlertDialog(
        onDismissRequest = { if (rewrite.canStop) close() },
        modifier = Modifier.testTag(COMPRESSION_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_compress_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.viewer_compress_now, sizeText(compression.sizeNow)))
                Column(Modifier.selectableGroup()) {
                    for (each in CompressionLevel.entries) {
                        RadioChoice(stringResource(each.title), chosen = each == level, supporting = hintOf(each, compression)) {
                            if (!rewrite.isWorking) {
                                rewrite.dismiss()
                                level = each
                            }
                        }
                    }
                }
                val isEstimating = !compression.isUnreadable && compression.estimates.size < CompressionLevel.entries.size
                if (isEstimating && !rewrite.isWorking) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (compression.isUnreadable) Text(stringResource(R.string.viewer_compress_not_made))
                RewriteOutcome(rewrite, R.string.viewer_compress_not_made)
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = close, enabled = rewrite.canStop) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = { compression.start(level, asCopy = true) }, enabled = isReady) {
                    Text(stringResource(R.string.viewer_save_copy))
                }
                if (document.file.canSave) {
                    PlainButton(onClick = { compression.start(level, asCopy = false) }, enabled = isReady) {
                        Text(stringResource(R.string.viewer_save))
                    }
                }
            }
        },
    )
}

private val CompressionLevel.title: Int
    get() = when (this) {
        CompressionLevel.Lossless -> R.string.viewer_compress_lossless
        CompressionLevel.Balanced -> R.string.viewer_compress_balanced
        CompressionLevel.Smallest -> R.string.viewer_compress_smallest
    }

/** What [level] does to pictures, and how small [compression] says the document gets, once it knows. */
@Composable
private fun hintOf(level: CompressionLevel, compression: DocumentCompression): String {
    val hint = stringResource(
        when (level) {
            CompressionLevel.Lossless -> R.string.viewer_compress_lossless_hint
            CompressionLevel.Balanced -> R.string.viewer_compress_balanced_hint
            CompressionLevel.Smallest -> R.string.viewer_compress_smallest_hint
        }
    )
    val size = compression.estimates[level] ?: return hint
    val saved = ((compression.sizeNow - size) * ALL_PERCENT / compression.sizeNow.coerceAtLeast(1)).toInt()
    val result = if (saved < LEAST_SAVED_PERCENT) {
        stringResource(R.string.viewer_compress_same)
    } else {
        stringResource(R.string.viewer_compress_estimate, sizeText(size), saved)
    }
    return "$hint\n$result"
}

@Composable
internal fun sizeText(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)
