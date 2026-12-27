// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.RadioChoice

/** Test tag of the field with how many pages each file gets, or which. */
internal const val SPLIT_FIELD_TAG: String = "split_field"

/** Test tag of the button that asks for the folder the files go into. */
internal const val SPLIT_CONFIRM_TAG: String = "split_confirm"

private enum class SplitKind(val label: Int) {
    Every(R.string.viewer_split_every),
    Ranges(R.string.viewer_split_ranges),
    Chapters(R.string.viewer_split_chapters),
}

/** What the reader chose so far about splitting a document of [count] pages, called [document], which may have [chapters]. */
private class SplitChoice(
    kind: MutableState<SplitKind>,
    val size: TextFieldState,
    val ranges: TextFieldState,
    val count: Int,
    private val document: String,
    private val chapters: List<DocumentPart>?,
) {
    var kind: SplitKind by kind

    val kinds: List<SplitKind> = SplitKind.entries.filter { it != SplitKind.Chapters || chapters != null }

    /** The files there will be; none while what is written says none. */
    val parts: List<DocumentPart> by derivedStateOf {
        when (this.kind) {
            SplitKind.Every -> SplitWay.Every(size.text.toString()).partsOf(count)
            SplitKind.Ranges -> SplitWay.Ranges(ranges.text.toString()).partsOf(count)
            SplitKind.Chapters -> chapters
        }.orEmpty()
    }

    val names: List<String> by derivedStateOf { fileNamesOf(parts, document, count) }
}

@Composable
private fun rememberSplitChoice(document: ShownDocument): SplitChoice {
    val outline = document.contents.outline
    LaunchedEffect(outline, outline.version()) { outline.read() }
    val kind = rememberSaveable { mutableStateOf(SplitKind.Every) }
    val size = rememberTextFieldState("1")
    val ranges = rememberTextFieldState()
    val count = document.pageCount
    val read = (outline.state as? OutlineState.Read)?.outline
    return remember(read, count, document.name) {
        SplitChoice(kind, size, ranges, count, document.name, read?.let(SplitWay::Chapters)?.partsOf(count))
    }
}

/**
 * Asks how [document] is split into files (docs/adr/0069-extracting-and-splitting.md) and shows what they will be called,
 * then asks Android for a folder and has them written there.
 */
@Composable
internal fun SplitDialog(document: ShownDocument, onDismiss: () -> Unit) {
    val choice = rememberSplitChoice(document)
    val pickFolder = rememberFolderPicking(document, isReady = choice.parts.isNotEmpty(), onDismiss) { folder ->
        document.file.export.split(choice.parts, choice.names, folder)
    }
    val isProtected = document.properties.info.security.encryption != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_split_title)) },
        text = { SplitChoices(choice, isProtected) },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = pickFolder,
                    enabled = choice.parts.isNotEmpty(),
                    modifier = Modifier.testTag(SPLIT_CONFIRM_TAG),
                ) { Text(stringResource(R.string.viewer_split_choose_folder)) }
            }
        },
    )
}

/**
 * What asks Android for a folder and has files of [document] written there by [write], once what goes into them [isReady], and
 * then [onDismiss]es the dialog that asked. Android may stop the app behind its picker: with other pages then the reader chooses
 * again, and what is not read yet is waited for.
 */
@Composable
internal fun rememberFolderPicking(
    document: ShownDocument,
    isReady: Boolean,
    onDismiss: () -> Unit,
    write: (folder: String) -> Unit,
): () -> Unit {
    val asked = rememberSaveable(document, saver = Asked.whilePagesStay(document)) { mutableStateOf(false) }
    var folder by rememberSaveable(document) { mutableStateOf<Uri?>(null) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked: Uri? ->
        folder = picked.takeIf { asked.value }
        asked.value = false
    }
    val currentWrite by rememberUpdatedState(write)
    LaunchedEffect(folder, isReady) {
        val into = folder
        if (into != null && isReady) {
            currentWrite(into.toString())
            onDismiss()
        }
    }
    return {
        asked.value = true
        try {
            pickFolder.launch(null)
        } catch (expected: ActivityNotFoundException) {
            document.file.export.noPicker()
            onDismiss()
        }
    }
}

@Composable
private fun SplitChoices(choice: SplitChoice, isProtected: Boolean) {
    // Scrolled as a whole, with thousands of names at its end.
    LazyColumn {
        item {
            Column(Modifier.selectableGroup()) {
                for (each in choice.kinds) RadioChoice(stringResource(each.label), chosen = choice.kind == each) { choice.kind = each }
            }
        }
        when (choice.kind) {
            SplitKind.Every -> item(SplitKind.Every) { SplitField(choice.size, SplitKind.Every, choice) }
            SplitKind.Ranges -> item(SplitKind.Ranges) { SplitField(choice.ranges, SplitKind.Ranges, choice) }
            SplitKind.Chapters -> Unit
        }
        if (isProtected) item { Text(stringResource(R.string.viewer_split_no_password), Modifier.padding(top = 16.dp)) }
        if (choice.names.isNotEmpty()) fileNames(choice.names)
    }
}

/** Takes how many pages each file of [choice] gets, or which, as [kind] says. */
@Composable
private fun SplitField(state: TextFieldState, kind: SplitKind, choice: SplitChoice) {
    val isNumber = kind == SplitKind.Every
    OutlinedTextField(
        state = state,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(SPLIT_FIELD_TAG),
        label = { Text(stringResource(if (isNumber) R.string.viewer_split_every_label else R.string.viewer_split_ranges_label)) },
        supportingText = {
            Text(stringResource(if (isNumber) R.string.viewer_split_every_hint else R.string.viewer_split_ranges_hint, choice.count))
        },
        // Nothing written yet is not wrong.
        isError = choice.parts.isEmpty() && state.text.isNotBlank(),
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = if (isNumber) KeyboardType.Number else KeyboardType.Text,
            imeAction = ImeAction.Done,
        ),
    )
}

/** What the files will be called. */
private fun LazyListScope.fileNames(names: List<String>) {
    item {
        Text(
            pluralStringResource(R.plurals.viewer_split_files, names.size, names.size),
            Modifier.padding(top = 16.dp, bottom = 4.dp).semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleSmall,
        )
    }
    items(names) { Text(it, Modifier.fillMaxWidth().padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium) }
}

/** What writes the [pages] of [document] into a file the reader makes in Android's own picker, first called after them. */
@Composable
internal fun rememberExtracting(document: ShownDocument, pages: () -> List<Int>): () -> Unit {
    val export = document.file.export
    // Android may stop the app behind its picker, and open the document again without the changes that were not saved.
    val asked = rememberSaveable(document, saver = AskedPages.whilePagesStay(document)) { mutableStateOf(emptyList()) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_TYPE)) { target: Uri? ->
        if (target != null) export.extract(asked.value, target.toString())
    }
    return {
        document.file.beforeItLeaves {
            asked.value = pages()
            try {
                create.launch(fileNamesOf(listOf(DocumentPart(asked.value)), document.name, document.pageCount).single())
            } catch (expected: ActivityNotFoundException) {
                export.noPicker()
            }
        }
    }
}

private val Asked = Saver<MutableState<Boolean>, Boolean>(save = { it.value }, restore = { mutableStateOf(it) })
private val AskedPages = Saver<MutableState<List<Int>>, IntArray>(
    save = { it.value.toIntArray() },
    restore = { mutableStateOf(it.toList()) },
)
