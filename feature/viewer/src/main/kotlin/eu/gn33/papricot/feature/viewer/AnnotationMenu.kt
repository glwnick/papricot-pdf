// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.coversInk
import kotlin.math.roundToInt
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the bar of actions on the annotations selected. */
internal const val ANNOTATION_MENU_TAG: String = "annotation_menu"

/** Test tag of the sheet with the selection's color and opacity. */
internal const val SELECTION_STYLE_SHEET_TAG: String = "selection_style_sheet"

/**
 * What can be done with the annotations [select] has selected (docs/adr/0044-selecting-and-erasing.md): choose their
 * color and opacity, write a text box's text again or open a note ([onOpenNote]), flatten them into the page, and delete
 * them.
 */
@Composable
internal fun AnnotationMenu(select: AnnotateSelect, onOpenNote: (Annotation) -> Unit) = SelectionMenuBar {
    val first = select.selected.firstOrNull()?.content
    if (select.canRestyle && first != null) {
        MenuButton(stringResource(R.string.viewer_selection_style), onClick = { select.styling = true }) {
            ColorDot(first.color ?: 0, first.opacity, SWATCH_SIZE)
        }
    }
    val withText = select.withText
    when (withText?.content?.kind) {
        AnnotationKind.FreeText ->
            MenuIcon(UiR.drawable.ic_edit_24, stringResource(R.string.viewer_selection_edit_text), select::startEditingText)
        AnnotationKind.Text ->
            MenuIcon(UiR.drawable.ic_sticky_note_2_24, stringResource(R.string.viewer_selection_open_note)) { onOpenNote(withText) }
        else -> Unit
    }
    MenuIcon(UiR.drawable.ic_layers_24, stringResource(R.string.viewer_selection_flatten), select::flatten)
    MenuIcon(UiR.drawable.ic_delete_24, stringResource(R.string.viewer_selection_delete), select::delete)
}

/**
 * What can be done with the text on the page and the marks for redaction [select] has selected (docs/adr/0079-text-on-pages.md,
 * docs/adr/0080-redaction.md): how a text is written and its words, and taking them away.
 */
@Composable
internal fun PageChangesMenu(select: AnnotateSelect) = SelectionMenuBar {
    select.withText?.let { text ->
        MenuButton(stringResource(R.string.viewer_page_text_style), onClick = { select.styling = true }) {
            ColorDot(text.content.color ?: 0, 1f, SWATCH_SIZE)
        }
        MenuIcon(UiR.drawable.ic_edit_24, stringResource(R.string.viewer_selection_edit_text), select::startEditingText)
    }
    MenuIcon(UiR.drawable.ic_delete_24, stringResource(R.string.viewer_selection_delete), select::delete)
}

@Composable
private fun SelectionMenuBar(actions: @Composable () -> Unit) {
    val label = stringResource(R.string.viewer_selection_menu)
    Surface(
        modifier = Modifier
            .coversInk()
            .semantics { paneTitle = label }
            .testTag(ANNOTATION_MENU_TAG),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            actions()
        }
    }
}

@Composable
private fun MenuIcon(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    MenuButton(label, onClick) {
        BitmapIcon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A button of the menu named [label], drawn as [content], with its name as its tooltip. */
@Composable
private fun MenuButton(label: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(CONTAINER_SIZE)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

/** While [select] asks for them: the selection's color and opacity, and the text of a text box being written again. */
@Composable
internal fun SelectionDialogs(select: AnnotateSelect) {
    if (select.styling && select.selection != null) SelectionStyleSheet(select) { select.styling = false }
    val box = select.editingText ?: return
    NoteTextDialog(
        title = R.string.viewer_text_box_edit_title,
        start = box.content.text,
        save = R.string.viewer_note_save,
        onSave = select::writeText,
        onDismiss = { select.editingText = null },
    )
}

/**
 * The color and opacity of the annotations selected, chosen from the tools' presets; each choice applies at once, as
 * one step, and the sheet stays for the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionStyleSheet(select: AnnotateSelect, onDismiss: () -> Unit) {
    val contents = select.selected.map { it.content }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SELECTION_STYLE_SHEET_TAG),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.viewer_selection_style),
                modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Group(R.string.viewer_style_color) {
                for ((color, name) in ToolPresets.colors) {
                    val chosen = contents.isNotEmpty() && contents.all { it.color == color }
                    Choice(stringResource(name), selected = chosen, onSelect = { select.restyle(color = color) }) {
                        ColorDot(color, 1f, STYLE_SWATCH_SIZE)
                    }
                }
            }
            val color = contents.firstOrNull()?.color ?: 0
            Group(R.string.viewer_style_opacity) {
                for (each in ToolPresets.opacities) {
                    val label = stringResource(R.string.viewer_opacity_percent, (each * PERCENT).roundToInt())
                    val chosen = contents.isNotEmpty() && contents.all { it.opacity == each }
                    Choice(label, selected = chosen, onSelect = { select.restyle(opacity = each) }) {
                        ColorDot(color, each, STYLE_SWATCH_SIZE)
                    }
                }
            }
        }
    }
}

private val SWATCH_SIZE = 24.dp
