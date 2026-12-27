// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.core.ui.ToolRow
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the sheet with the tools for the open document. */
internal const val TOOLS_SHEET_TAG: String = "tools_sheet"

/**
 * The tools for the open [document] (docs/adr/0073-tools-and-document-details.md), some behind a panel [open] shows, some
 * [wholeEdits] that ask first; [onOrganize] starts organizing its pages, and [onRedact] marking what to take out of them, where
 * that can be done.
 */
internal class ToolCommands(
    private val document: ShownDocument,
    val wholeEdits: WholeEditCommands,
    private val onOrganize: (() -> Unit)?,
    private val onRedact: (() -> Unit)?,
    private val open: (Panel) -> Unit,
) {
    /** Those the document can take: only a PDF can be changed, and what has one page is not split. */
    val offered: List<Tool> get() = Tool.entries.filter(::canStart)

    private fun canStart(tool: Tool): Boolean {
        val isPdf = document.properties.info.version != null
        return when (tool) {
            Tool.Merge, Tool.PicturesToPdf -> false
            Tool.Organize -> onOrganize != null
            Tool.Split -> isPdf && document.pageCount > 1
            Tool.SaveAsPictures -> true
            Tool.Redact -> onRedact != null
            Tool.Compress, Tool.Protect, Tool.HiddenData, Tool.Details -> isPdf
            Tool.FlattenAnnotations -> WholeEdit.FlattenAnnotations in wholeEdits.offered
            Tool.FlattenForm -> WholeEdit.FlattenForm in wholeEdits.offered
            Tool.ResetForm -> WholeEdit.ResetForm in wholeEdits.offered
        }
    }

    /** Starts [tool]; returns false for one the document cannot take. */
    fun start(tool: Tool): Boolean {
        if (!canStart(tool)) return false
        when (tool) {
            Tool.Organize -> onOrganize?.invoke()
            Tool.Split -> document.file.beforeItLeaves { open(Panel.Split) }
            Tool.SaveAsPictures -> document.file.beforeItLeaves { open(Panel.Pictures) }
            Tool.Compress -> writeAnew(Panel.Compression)
            Tool.Protect -> writeAnew(Panel.Protection)
            Tool.Redact -> onRedact?.invoke()
            Tool.HiddenData -> document.changes.consent.startWritingAnew { open(Panel.HiddenData) }
            Tool.Details -> open(Panel.Details)
            Tool.FlattenAnnotations -> wholeEdits.ask(WholeEdit.FlattenAnnotations)
            Tool.FlattenForm -> wholeEdits.ask(WholeEdit.FlattenForm)
            Tool.ResetForm -> wholeEdits.ask(WholeEdit.ResetForm)
            Tool.Merge, Tool.PicturesToPdf -> error("Needs no document: $tool")
        }
        return true
    }

    /** Shows [panel], whose tool saves the document anew. */
    private fun writeAnew(panel: Panel) = document.file.beforeItLeaves { document.changes.consent.startWritingAnew { open(panel) } }
}

/**
 * The [tool] the reader picked the document for, if any, which starts once the document is shown, and only then: [state], the
 * screen's own, keeps that it did.
 */
class StartingTool(private val tool: Tool?, private val state: SavedStateHandle) {
    internal fun take(): Tool? = tool.takeIf { state.get<Boolean>(STARTED) != true }.also { state[STARTED] = true }

    private companion object {
        const val STARTED = "toolStarted"
    }
}

/**
 * The tools for [document], which show a panel through [open]; the one it was picked for ([startWith]) starts, and one the
 * document cannot take is told in [messages].
 */
@Composable
internal fun rememberTools(
    document: ShownDocument,
    modes: EditModes,
    startWith: StartingTool?,
    messages: SnackbarHostState,
    open: (Panel) -> Unit,
): ToolCommands {
    val tools = modes.entries(document).let { entries ->
        val onRedact = entries.onEdit?.let { { modes.pageEdit.start(PageEditTool.RedactText) } }
        ToolCommands(document, rememberWholeEditCommands(document, messages), entries.onOrganize, onRedact, open)
    }
    val resources = LocalResources.current
    LaunchedEffect(startWith) {
        val tool = startWith?.take() ?: return@LaunchedEffect
        if (!tools.start(tool)) {
            messages.showSnackbar(resources.getString(R.string.viewer_tool_not_offered, resources.getString(tool.title)))
        }
    }
    return tools
}

/** The tools [commands] offers, each closing the sheet as it starts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolsSheet(commands: ToolCommands, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(TOOLS_SHEET_TAG),
        // Hidden until shown, then only fully open: no half-open stop.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // The sheet reaches the bottom edge, and its content keeps clear of the navigation bar itself (as [PropertiesSheet]).
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(UiR.string.ui_tools),
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            for (tool in commands.offered) {
                ToolRow(tool, margin = 24.dp) {
                    onDismiss()
                    val _ = commands.start(tool)
                }
            }
        }
    }
}
