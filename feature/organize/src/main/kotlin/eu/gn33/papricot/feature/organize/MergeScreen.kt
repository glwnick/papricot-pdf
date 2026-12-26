// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.LinedButton
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PasswordDialog
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.READING_WIDTH
import eu.gn33.papricot.core.ui.rememberFilesPicker
import eu.gn33.papricot.core.ui.rememberNewPdfPicker
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.R as UiR

/**
 * Puts several PDFs and pictures into one new PDF (docs/adr/0070-merging.md), or [onlyPictures] on a page each
 * (docs/adr/0071-pictures-to-pdf.md), made with [tools]. It begins with the files at [uris], which another app sent, or without
 * any has the reader pick some. [onMerged] receives the new document.
 */
@Composable
fun MergeRoute(
    tools: FileTools,
    uris: List<String>,
    onlyPictures: Boolean,
    onBack: () -> Unit,
    onMerged: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val kind = if (onlyPictures) OutputKind.Pictures else OutputKind.Merged
    val viewModel = viewModel { MergeViewModel(tools, createSavedStateHandle(), kind) }
    val files = viewModel.files
    val name = stringResource(kind.newName)
    val pickFiles = rememberFilesPicker(kind.types, onMissing = files::noPicker) { picked -> files.add(picked.map(Uri::toString)) }
    val pickTarget = rememberNewPdfPicker(onMissing = files::noPicker) { files.merge(it.toString()) }
    LaunchedEffect(viewModel) { viewModel.start(uris, pickFiles) }
    val merged = files.merged
    val currentOnMerged by rememberUpdatedState(onMerged)
    LaunchedEffect(merged) { if (merged != null) currentOnMerged(merged.toUri()) }
    MergeScreen(
        files = files,
        onAdd = pickFiles,
        onMerge = {
            files.choosing()
            pickTarget(name)
        },
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun MergeScreen(files: FilesToMerge, onAdd: () -> Unit, onMerge: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val messages = remember { SnackbarHostState() }
    val list = rememberLazyListState()
    val drag = remember(files, list) { RowDrag(list) { key, other -> files.move(key, files.files.indexOfFirst { it.id == other }) } }
    val shown = files.files
    FollowDrag(drag, list)
    MergeMessages(files, messages)
    MergeDialogs(files)
    ListScreen(
        title = stringResource(files.kind.title),
        onBack = onBack,
        modifier = modifier,
        snackbars = messages,
        bottomBar = { if (shown.isNotEmpty()) MergeBar(files.kind, canMerge = files.isReady, onAdd, onMerge) },
        list = list,
    ) {
        if (shown.isEmpty()) {
            item(key = "empty") { NoFiles(files.kind, onAdd) }
        } else {
            if (files.kind == OutputKind.Pictures) item(key = "layout") { PictureLayoutRow(files.layout) { files.layout = it } }
            item(key = "about") { AboutFiles(files.kind, shown) }
            itemsIndexed(shown, key = { _, file -> file.id }) { index, file ->
                val moves = RowMoves(index, shown.size) { to -> files.move(file.id, to) }
                // The row dragged follows the finger, and the others move out of its way.
                val modifier = if (drag.dragged == file.id) Modifier else Modifier.animateItem()
                MergeRow(
                    file,
                    moves,
                    onRemove = { files.remove(file.id) },
                    drag,
                    files.thumbnails,
                    showsKind = files.kind == OutputKind.Merged,
                    modifier,
                )
            }
        }
    }
}

/** What the screen is for, with the way to begin. */
@Composable
private fun LazyItemScope.NoFiles(kind: OutputKind, onAdd: () -> Unit) {
    Box(Modifier.fillParentMaxHeight(EMPTY_HEIGHT).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp).widthIn(max = 400.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Text(
                stringResource(kind.empty),
                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            FilledButton(onClick = onAdd) { Text(stringResource(kind.choose)) }
        }
    }
}

/** How many files there are, and how many pages they come to, once that is known. */
@Composable
private fun AboutFiles(kind: OutputKind, files: List<MergeFile>) {
    val count = pluralStringResource(R.plurals.merge_files, files.size, files.size)
    val pages = files.sumOf { (it.content as? MergeContent.Pdf)?.pageCount ?: 1 }
    val text = if (kind == OutputKind.Pictures) {
        pluralStringResource(R.plurals.pictures_count, files.size, files.size)
    } else if (files.any { it.content == null }) {
        count
    } else {
        stringResource(R.string.merge_about, count, pluralStringResource(R.plurals.merge_pages, pages, pages))
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
    )
}

@Composable
private fun MergeBar(kind: OutputKind, canMerge: Boolean, onAdd: () -> Unit, onMerge: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.widthIn(max = READING_WIDTH).fillMaxWidth().padding(horizontal = screenMargin(), vertical = 8.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                DialogButtons(stackedGap = 8.dp) {
                    LinedButton(onClick = onAdd) { Text(stringResource(kind.add)) }
                    FilledButton(onClick = onMerge, enabled = canMerge) { Text(stringResource(kind.action)) }
                }
            }
        }
    }
}

@Composable
private fun MergeDialogs(files: FilesToMerge) {
    val question = files.question
    val progress = files.progress
    if (question != null) {
        PasswordDialog(question.name, question.attempt, question.checking, { question.answer(it) }, { question.answer(null) })
    } else if (progress != null) {
        MergingDialog(progress, files::stop)
    }
}

@Composable
private fun MergingDialog(progress: MergeProgress, onStop: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val words = if (progress.done < progress.total) {
                    stringResource(R.string.merge_progress, progress.done + 1, progress.total)
                } else {
                    stringResource(R.string.merge_finishing)
                }
                Text(words, style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator({ progress.done / progress.total.toFloat() }, Modifier.fillMaxWidth())
            }
        },
        confirmButton = { PlainButton(onClick = onStop) { Text(stringResource(UiR.string.ui_cancel)) } },
    )
}

/** How much of the list the words of an empty one are centered in: a little above its middle, as eyes find it. */
private const val EMPTY_HEIGHT = 0.9f
