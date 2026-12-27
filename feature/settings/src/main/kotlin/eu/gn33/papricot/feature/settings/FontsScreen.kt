// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.content.ActivityNotFoundException
import android.content.res.Resources
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.storage.FontAdded
import eu.gn33.papricot.core.storage.ImportedFont
import eu.gn33.papricot.core.ui.IconButtonWithTooltip
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/** The fonts for text written on pages (docs/adr/0078-fonts-for-added-text.md): those of the app, and adding others. */
@Composable
fun FontsRoute(viewModel: FontsViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val fonts by viewModel.fonts.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            // The newest matters: one that waits for the one before would be said late.
            snackbars.currentSnackbarData?.dismiss()
            val _ = scope.launch {
                when (event) {
                    is FontsEvent.Added -> snackbars.showSnackbar(wordsFor(event.fonts, resources))
                    is FontsEvent.Removed -> if (snackbars.undoes(resources)) viewModel.putBack(event.font)
                    FontsEvent.NotSaved -> snackbars.showSnackbar(resources.getString(R.string.settings_not_saved))
                }
            }
        }
    }
    val actions = FontsActions(add = rememberFontPicker(snackbars, viewModel::add), remove = { viewModel.remove(it) })
    FontsScreen(fonts, busy, actions, onBack, modifier, snackbars)
}

/** What the user can do on the fonts screen. */
internal class FontsActions(val add: () -> Unit = {}, val remove: (ImportedFont) -> Unit = {})

/** What to say of the files picked: why one was refused, how many were, or how many fonts there are more. */
internal fun wordsFor(fonts: List<FontAdded>, resources: Resources): String {
    val refused = fonts.filterIsInstance<FontAdded.Refused>()
    val new = fonts.count { it is FontAdded.Kept && it.isNew }
    return when {
        refused.size == 1 && fonts.size == 1 -> resources.getString(
            when (refused.first().reason) {
                FontReading.NotAllowed -> R.string.fonts_not_allowed
                FontReading.ReadError -> R.string.fonts_unreadable
                else -> R.string.fonts_not_one
            }
        )
        refused.isNotEmpty() -> resources.getQuantityString(R.plurals.fonts_refused, refused.size, refused.size)
        new > 0 -> resources.getQuantityString(R.plurals.fonts_added, new, new)
        else -> resources.getQuantityString(R.plurals.fonts_known, fonts.size)
    }
}

private suspend fun SnackbarHostState.undoes(resources: Resources): Boolean = showSnackbar(
    resources.getString(R.string.fonts_removed),
    resources.getString(UiR.string.ui_undo),
    duration = SnackbarDuration.Long,
) == SnackbarResult.ActionPerformed

/** Opens the system's file picker for fonts, which providers give many types, so every file is offered. */
@Composable
private fun rememberFontPicker(snackbars: SnackbarHostState, onPick: (List<Uri>) -> Unit): () -> Unit {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), onPick)
    return {
        try {
            pick.launch(arrayOf("*/*"))
        } catch (expected: ActivityNotFoundException) {
            val _ = scope.launch { snackbars.showSnackbar(resources.getString(UiR.string.ui_no_picker)) }
        }
    }
}

@Composable
internal fun FontsScreen(
    fonts: List<ImportedFont>?,
    busy: Boolean,
    actions: FontsActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
) {
    ListScreen(stringResource(R.string.fonts_title), onBack, modifier, snackbars) {
        if (fonts == null) return@ListScreen
        if (busy) item(key = "busy") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item(key = "about") {
            Text(
                stringResource(R.string.fonts_about),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
            )
        }
        sectionHeading(R.string.fonts_bundled)
        items(BundledFont.entries, key = { it.name }) { font ->
            val styles = if (font == BundledFont.Mono) R.string.fonts_styles_upright else R.string.fonts_styles_all
            FontRow(font.family, stringResource(styles))
        }
        sectionHeading(R.string.fonts_yours)
        items(fonts, key = { it.id }) { font ->
            val family = font.details.family.ifEmpty { stringResource(R.string.fonts_unnamed) }
            FontRow(family, font.details.style) {
                val label = stringResource(R.string.fonts_remove, "$family ${font.details.style}".trim())
                IconButtonWithTooltip(UiR.drawable.ic_delete_24, label) { actions.remove(font) }
            }
        }
        item(key = "add") {
            LinkRow(stringResource(R.string.fonts_add), stringResource(R.string.fonts_add_summary), { if (!busy) actions.add() })
        }
    }
}

@Composable
private fun FontRow(name: String, styles: String, button: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = screenMargin(), end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}.padding(vertical = 12.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (styles.isNotEmpty()) {
                Text(styles, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        button()
    }
}
