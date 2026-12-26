// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.R as UiR

/** How far writing pages of [document] into files is, with a way to stop it, and in [messages] what came of it. */
@Composable
internal fun ExportProgressDialog(document: ShownDocument, messages: SnackbarHostState) {
    val export = document.file.export
    val progress = export.progress
    if (progress != null) {
        AlertDialog(
            onDismissRequest = {},
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(wordsFor(progress), style = MaterialTheme.typography.bodyLarge)
                    if (progress.total == 1) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator({ progress.done / progress.total.toFloat() }, Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = { PlainButton(onClick = export::stop) { Text(stringResource(R.string.viewer_export_stop)) } },
        )
    }
    val result = export.result
    val resources = LocalResources.current
    val isProtected = document.properties.info.security.encryption != null
    val context = LocalContext.current
    LaunchedEffect(result) {
        if (result == null) return@LaunchedEffect
        if (result.toShare != null) {
            export.told()
            context.share(result.toShare)
            return@LaunchedEffect
        }
        val text = when {
            result.problem == ExportProblem.NoPicker -> resources.getString(UiR.string.ui_no_picker)
            result.kind == ExportKind.SharedPictures -> notSharedText(result, resources)
            result.total == 1 -> oneFileText(result, isProtected, resources)
            else -> filesText(result, resources)
        }
        val _ = messages.showSnackbar(text, duration = if (result.problem == null) SnackbarDuration.Short else SnackbarDuration.Long)
        export.told()
    }
}

@Composable
private fun wordsFor(progress: ExportProgress): String {
    val arePictures = progress.kind != ExportKind.Pages
    return if (progress.total == 1) {
        stringResource(if (arePictures) R.string.viewer_pictures_one else R.string.viewer_export_one)
    } else {
        val words = if (arePictures) R.string.viewer_pictures_progress else R.string.viewer_export_progress
        stringResource(words, progress.done + 1, progress.total)
    }
}

/** Has the reader choose the app that gets [pictures]. */
private fun Context.share(pictures: PicturesToShare) {
    val uris = pictures.uris
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.setType(pictures.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Android lends what the clip has, and shows a preview of it.
    send.clipData = ClipData(null, arrayOf(pictures.mimeType), ClipData.Item(uris.first())).apply {
        for (uri in uris.drop(1)) addItem(ClipData.Item(uri))
    }
    // Without anything to share with, Android says so itself.
    val _ = start(Intent.createChooser(send, null))
}

private fun notSharedText(result: ExportResult, resources: Resources): String = resources.getString(
    when {
        result.wasStopped -> R.string.viewer_pictures_share_stopped
        result.problem == ExportProblem.Damaged -> R.string.viewer_pictures_share_damaged
        else -> R.string.viewer_pictures_share_not_written
    },
)

private fun oneFileText(result: ExportResult, isProtected: Boolean, resources: Resources): String = resources.getString(
    when {
        result.problem == ExportProblem.OwnFile -> R.string.viewer_export_own_file
        result.problem == ExportProblem.PagesLost -> R.string.viewer_export_pages_lost
        result.problem == ExportProblem.Damaged -> R.string.viewer_export_one_damaged
        result.problem == ExportProblem.NotWritten -> R.string.viewer_export_one_not_written
        result.wasStopped -> R.string.viewer_export_one_stopped
        result.kind == ExportKind.Pictures -> R.string.viewer_pictures_one_done
        isProtected -> R.string.viewer_export_one_done_unprotected
        else -> R.string.viewer_export_one_done
    },
)

private fun filesText(result: ExportResult, resources: Resources): String = when {
    result.problem == ExportProblem.Damaged ->
        resources.getString(R.string.viewer_export_damaged, result.written, result.total)
    result.problem == ExportProblem.NotWritten ->
        resources.getString(R.string.viewer_export_not_written, result.written, result.total)
    result.wasStopped -> resources.getString(R.string.viewer_export_stopped, result.written, result.total)
    else -> resources.getQuantityString(R.plurals.viewer_export_done, result.total, result.total)
}
