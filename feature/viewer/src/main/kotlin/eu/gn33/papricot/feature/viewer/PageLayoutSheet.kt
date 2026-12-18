// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.feature.viewer.canvas.Flow
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.ZoomFit

/** Test tag of the page layout sheet. */
internal const val PAGE_LAYOUT_SHEET_TAG: String = "page_layout_sheet"

/**
 * How pages are laid out (ADR 0015): scrolling continuously or page by page, one page or two side by side (with the
 * cover alone), right to left, and fitting the width or the whole page. Each change applies at once, so the reader
 * sees it behind the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageLayoutSheet(mode: LayoutMode, onChange: (LayoutMode) -> Unit, onDismiss: () -> Unit) {
    // Short enough to show whole, so it opens fully rather than half way with the last choices under the navigation bar.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(PAGE_LAYOUT_SHEET_TAG),
        // Hidden until shown, then only fully open: no half-open stop.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // The sheet reaches the bottom edge, and its content keeps clear of the navigation bar itself: with the default,
        // the sheet stops above the bar and leaves there a strip of its scrim, too small a target to tap.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.viewer_page_layout),
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Choices(
                title = R.string.viewer_layout_scrolling,
                options = listOf(
                    R.string.viewer_layout_continuous to (mode.flow == Flow.Continuous),
                    R.string.viewer_layout_paged to (mode.flow == Flow.Paged)
                ),
                onSelect = { index -> onChange(mode.copy(flow = if (index == 0) Flow.Continuous else Flow.Paged)) },
            )
            Choices(
                title = R.string.viewer_layout_pages,
                options = listOf(R.string.viewer_layout_one_page to !mode.twoPages, R.string.viewer_layout_two_pages to mode.twoPages),
                onSelect = { index -> onChange(mode.copy(twoPages = index == 1)) },
            )
            SwitchRow(
                R.string.viewer_layout_cover,
                checked = mode.coverAlone,
                enabled = mode.twoPages
            ) { onChange(mode.copy(coverAlone = it)) }
            SwitchRow(R.string.viewer_layout_right_to_left, checked = mode.rightToLeft) { onChange(mode.copy(rightToLeft = it)) }
            Choices(
                title = R.string.viewer_layout_zoom,
                options = listOf(
                    R.string.viewer_layout_fit_width to (mode.fit == ZoomFit.Width),
                    R.string.viewer_layout_fit_page to (mode.fit == ZoomFit.Page)
                ),
                onSelect = { index -> onChange(mode.copy(fit = if (index == 0) ZoomFit.Width else ZoomFit.Page)) },
            )
        }
    }
}

/** A titled group of radio buttons; [options] are labels and whether each is selected. */
@Composable
private fun Choices(title: Int, options: List<Pair<Int, Boolean>>, onSelect: (Int) -> Unit) {
    Text(
        text = stringResource(title),
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .padding(top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    Column(Modifier.selectableGroup()) {
        options.forEachIndexed { index, (label, selected) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(index) })
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The row is the control; the button only shows its state.
                RadioButton(selected = selected, onClick = null)
                Text(stringResource(label), modifier = Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/**
 * A row that turns something on or off, the whole row being the control; [supporting] says more below the label. It has
 * [horizontalPadding] at its sides, as a sheet's content: none inside content padded already.
 */
@Composable
internal fun SwitchRow(
    label: Int,
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supporting: String? = null,
    horizontalPadding: Dp = 24.dp,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(end = 16.dp),
        ) {
            val text = MaterialTheme.colorScheme.onSurface
            Text(
                stringResource(label),
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) text else text.copy(alpha = DISABLED_ALPHA)
            )
            if (supporting != null) {
                Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Material's opacity for disabled content. */
private const val DISABLED_ALPHA = 0.38f
