// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.tools

import android.net.Uri
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.core.ui.ToolRow
import eu.gn33.papricot.core.ui.rememberPdfPicker
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/**
 * Every tool, without a document open (docs/adr/0073-tools-and-document-details.md): one that makes a new document starts at once
 * ([onMakeNew]), and for the others the reader picks the document first, which [onDocument] then opens with the tool.
 * [onPickerLaunching] runs as the picker opens, so the app can start the engine while they choose.
 */
@Composable
fun ToolsRoute(
    onBack: () -> Unit,
    onMakeNew: (Tool) -> Unit,
    onDocument: (Uri, Tool) -> Unit,
    onPickerLaunching: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    // Kept, as Android may stop the app behind its picker.
    var chosen by rememberSaveable { mutableStateOf<Tool?>(null) }
    val pick = rememberPdfPicker(
        onLaunching = onPickerLaunching,
        onMissing = {
            scope.launch {
                messages.currentSnackbarData?.dismiss()
                messages.showSnackbar(resources.getString(UiR.string.ui_no_picker))
            }
        },
        onPicked = { uri -> chosen?.let { onDocument(uri, it) } },
    )
    ToolsScreen(
        onBack = onBack,
        onTool = { tool ->
            if (tool.makeNew) {
                onMakeNew(tool)
            } else {
                chosen = tool
                pick()
            }
        },
        messages = messages,
        modifier = modifier,
    )
}

@Composable
internal fun ToolsScreen(onBack: () -> Unit, onTool: (Tool) -> Unit, messages: SnackbarHostState, modifier: Modifier = Modifier) {
    val (makeNew, change) = remember { Tool.entries.filterNot { it.forForms }.partition { it.makeNew } }
    ListScreen(title = stringResource(UiR.string.ui_tools), onBack = onBack, modifier = modifier, snackbars = messages) {
        sectionHeading(R.string.tools_make_new)
        items(makeNew, key = { it.name }) { tool -> ToolRow(tool, screenMargin()) { onTool(tool) } }
        sectionHeading(R.string.tools_change)
        items(change, key = { it.name }) { tool -> ToolRow(tool, screenMargin()) { onTool(tool) } }
    }
}
