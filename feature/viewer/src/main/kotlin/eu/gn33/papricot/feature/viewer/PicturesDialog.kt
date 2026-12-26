// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.storage.PictureFormat
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.RadioChoice

/** Test tag of the field with the pages to make pictures of. */
internal const val PICTURES_FIELD_TAG: String = "pictures_field"

private enum class PagesChosen(val label: Int) {
    This(R.string.viewer_pictures_this_page),
    All(R.string.viewer_pictures_all_pages),
    Some(R.string.viewer_split_ranges),
}

/** How many pixels an inch of a page has in its picture. */
private enum class Resolution(val dpi: Int, val label: Int) {
    Screen(dpi = 150, R.string.viewer_pictures_screen),
    Print(dpi = 300, R.string.viewer_pictures_print),
    Fine(dpi = 600, R.string.viewer_pictures_fine),
}

/**
 * Asks which pages of [document], open on [page], become pictures and what they are like (docs/adr/0072-pdf-to-pictures.md),
 * and has them written into a folder or handed to another app.
 */
@Composable
internal fun PicturesDialog(document: ShownDocument, page: () -> Int, onDismiss: () -> Unit) {
    // The page the reader asked from, also if the document moves behind the dialog.
    val from = rememberSaveable { page() }
    var chosen by rememberSaveable { mutableStateOf(PagesChosen.This) }
    val typed = rememberTextFieldState()
    var format by rememberSaveable { mutableStateOf(PictureFormat.Jpeg) }
    var resolution by rememberSaveable { mutableStateOf(Resolution.Screen) }
    val count = document.pageCount
    val pages = when (chosen) {
        PagesChosen.This -> listOf(from).filter { it < count }
        PagesChosen.All -> List(count) { it }
        PagesChosen.Some -> pagesIn(typed.text.toString(), count).orEmpty()
    }
    val look = PictureLook(format, resolution.dpi)
    val names = { fileNamesOf(pages.map { DocumentPart(listOf(it)) }, document.name, count, format.extension) }
    val export = document.file.export
    val pickFolder = rememberFolderPicking(document, isReady = pages.isNotEmpty(), onDismiss) { folder ->
        export.savePictures(pages, look, names(), folder)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_pictures_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (count > 1) {
                    Group(R.string.viewer_split_ranges_label, PagesChosen.entries, chosen, { stringResource(it.label) }) { chosen = it }
                    if (chosen == PagesChosen.Some) PagesField(typed, isWrong = pages.isEmpty() && typed.text.isNotBlank(), count)
                }
                Group(R.string.viewer_pictures_format, PictureFormat.entries.reversed(), format, { stringResource(it.label) }) {
                    format = it
                }
                Group(R.string.viewer_pictures_resolution, Resolution.entries, resolution, { stringResource(it.label, it.dpi) }) {
                    resolution = it
                }
                if (document.properties.info.security.encryption != null) Text(stringResource(R.string.viewer_split_no_password))
                if (pages.size > MAX_SHARED) Text(stringResource(R.string.viewer_pictures_too_many))
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = {
                        export.sharePictures(pages, look, names())
                        onDismiss()
                    },
                    enabled = pages.size in 1..MAX_SHARED,
                ) { Text(stringResource(R.string.viewer_pictures_share)) }
                PlainButton(onClick = pickFolder, enabled = pages.isNotEmpty()) { Text(stringResource(R.string.viewer_pictures_save)) }
            }
        },
    )
}

/** One of [all] to choose, below [title]. */
@Composable
private fun <T> Group(title: Int, all: List<T>, chosen: T, label: @Composable (T) -> String, onChoose: (T) -> Unit) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() },
    )
    Column(Modifier.padding(bottom = 16.dp).selectableGroup()) {
        for (each in all) RadioChoice(label(each), chosen = each == chosen) { onChoose(each) }
    }
}

@Composable
private fun PagesField(typed: TextFieldState, isWrong: Boolean, count: Int) {
    OutlinedTextField(
        state = typed,
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag(PICTURES_FIELD_TAG),
        label = { Text(stringResource(R.string.viewer_split_ranges_label)) },
        supportingText = { Text(stringResource(R.string.viewer_pictures_pages_hint, count)) },
        isError = isWrong,
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
    )
}

private val PictureFormat.label: Int
    get() = when (this) {
        PictureFormat.Jpeg -> R.string.viewer_pictures_jpeg
        PictureFormat.Png -> R.string.viewer_pictures_png
    }

/** What is handed to another app must fit into one message of Android's, with the address of every picture twice. */
private const val MAX_SHARED = 500
