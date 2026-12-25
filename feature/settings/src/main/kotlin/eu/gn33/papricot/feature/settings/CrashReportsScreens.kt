// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.TonalButton
import eu.gn33.papricot.core.ui.screenMargin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The crash reports, newest first (docs/adr/0030-settings-about-licenses.md); [onOpen] shows one. Reports the user
 * deleted elsewhere arrive through [deleted], and are offered back in a message until it goes.
 */
@Composable
fun CrashReportsScreen(
    viewModel: CrashReportsViewModel,
    onBack: () -> Unit,
    onOpen: (time: Long) -> Unit,
    deleted: Flow<Long>,
    modifier: Modifier = Modifier,
) {
    val reports by viewModel.reports.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val offerUndo = rememberUndoableDeletion(viewModel, snackbars)
    LaunchedEffect(viewModel) {
        viewModel.load()
        viewModel.undoable.takeIf { it.isNotEmpty() }?.let(offerUndo)
    }
    LaunchedEffect(deleted) { deleted.collect { offerUndo(setOf(it)) } }
    ListScreen(
        stringResource(R.string.crash_title),
        onBack,
        modifier,
        snackbars,
        actions = {
            if (!reports.isNullOrEmpty()) {
                PlainButton(
                    onClick = { offerUndo(reports.orEmpty().map { it.time }.toSet()) }
                ) { Text(stringResource(R.string.crash_delete_all)) }
            }
        },
    ) {
        val current = reports ?: return@ListScreen
        if (current.isEmpty()) {
            item(key = "empty") { EmptyReports(Modifier.fillParentMaxHeight()) }
            return@ListScreen
        }
        item(key = "explanation") {
            Text(
                stringResource(R.string.crash_explanation),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
            )
        }
        items(current, key = { it.time }) { report ->
            LinkRow(time(LocalContext.current, report.time), report.summary, { onOpen(report.time) })
        }
    }
}

/**
 * Hides reports at once and offers in a message to undo it; the deletion is final once the message goes, or the screen
 * with it, except while the screen is made again after a configuration change, which offers it back.
 */
@Composable
private fun rememberUndoableDeletion(viewModel: CrashReportsViewModel, snackbars: SnackbarHostState): (Set<Long>) -> Unit {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current
    return { times ->
        viewModel.delete(times)
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            val message = if (times.size == 1) {
                resources.getString(R.string.crash_deleted)
            } else {
                resources.getQuantityString(R.plurals.crash_deleted_all, times.size, times.size)
            }
            var undone = false
            try {
                undone = snackbars.showSnackbar(message, resources.getString(R.string.crash_undo), duration = SnackbarDuration.Long) ==
                    SnackbarResult.ActionPerformed
            } finally {
                when {
                    undone -> viewModel.undoDelete(times)
                    // The screen is made again at once, and offers it back (viewModel.undoable).
                    activity?.isChangingConfigurations == true -> Unit
                    else -> viewModel.confirmDelete(times)
                }
            }
        }
    }
}

/** No reports: what the screen is for, centered (docs/design.md section 7). */
@Composable
private fun EmptyReports(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 400.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(R.string.crash_empty_title),
                style = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading),
                textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.crash_empty_message),
                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/**
 * One crash report, as it would be shared, with Share and Delete; [onDelete] goes back to the reports, which offer to
 * undo it.
 */
@Composable
fun CrashReportScreen(
    viewModel: CrashReportsViewModel,
    time: Long,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val reports by viewModel.reports.collectAsStateWithLifecycle()
    val report = reports?.firstOrNull { it.time == time }
    LaunchedEffect(viewModel) { viewModel.loadIfUnread() }
    val context = LocalContext.current
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val noApp = stringResource(R.string.crash_no_share_app)
    ListScreen(stringResource(R.string.crash_report_title), onBack, modifier, snackbars) {
        if (report == null) return@ListScreen
        item(key = "time") {
            Text(
                time(context, report.time),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
            )
        }
        item(key = "actions") {
            Row(Modifier.padding(horizontal = screenMargin(), vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonalButton(onClick = { if (!context.share(report)) scope.launch { snackbars.showSnackbar(noApp) } }) {
                    Text(stringResource(R.string.crash_share))
                }
                PlainButton(onClick = onDelete) { Text(stringResource(R.string.crash_delete)) }
            }
        }
        item(key = "text") {
            // Stack traces keep their lines; long ones scroll sideways rather than wrap.
            SelectionContainer(Modifier.horizontalScroll(rememberScrollState())) {
                Text(
                    report.text,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                    softWrap = false,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
                )
            }
        }
    }
}

/** When a report was written, as "8 December 2026, 14:03" in the reader's language. */
private fun time(context: Context, time: Long): String = DateUtils.formatDateTime(
    context,
    time,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)

/** Offers [report] to the apps that take text, through Android's share sheet: the only way a report leaves the device. */
private fun Context.share(report: CrashReport): Boolean = try {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.crash_share_subject))
        .putExtra(Intent.EXTRA_TEXT, report.text)
    startActivity(Intent.createChooser(send, null))
    true
} catch (@Suppress("SwallowedException") none: ActivityNotFoundException) {
    false
}
