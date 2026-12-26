// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.LineBreak
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.R as UiR

/** The home bar's menu: making a PDF of files or of pictures, the recent files and whether they are kept, and the settings. */
@Composable
internal fun HomeMenu(
    historyOn: Boolean,
    incognito: Boolean,
    canClear: Boolean,
    onHistoryChange: (on: Boolean) -> Unit,
    onIncognitoChange: (on: Boolean) -> Unit,
    onClear: () -> Unit,
    onMerge: (onlyPictures: Boolean) -> Unit,
    onSettings: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButtonWithTooltip(UiR.drawable.ic_more_vert_24, stringResource(R.string.home_more_options)) { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for ((label, onlyPictures) in listOf(R.string.home_merge to false, R.string.home_pictures to true)) {
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        expanded = false
                        onMerge(onlyPictures)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_keep_recents)) },
                onClick = {
                    expanded = false
                    onHistoryChange(!historyOn)
                },
                modifier = Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(historyOn)
                },
                // The item is the switch: the switch itself only shows its state.
                trailingIcon = { Switch(checked = historyOn, onCheckedChange = null) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_incognito)) },
                onClick = {
                    expanded = false
                    onIncognitoChange(!incognito)
                },
                modifier = Modifier.semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(incognito)
                },
                trailingIcon = { Switch(checked = incognito, onCheckedChange = null) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_clear_recents)) },
                onClick = {
                    expanded = false
                    onClear()
                },
                enabled = canClear,
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.home_settings)) },
                onClick = {
                    expanded = false
                    onSettings()
                },
            )
        }
    }
}

/** A decision home asks for before it deletes something that cannot come back. */
internal enum class Confirmation(val title: Int, val message: Int, val confirm: Int) {
    Clear(R.string.home_clear_title, R.string.home_clear_message, R.string.home_clear),
    HistoryOff(R.string.home_history_off_title, R.string.home_history_off_message, R.string.home_history_off),
}

@Composable
internal fun ConfirmDialog(confirmation: Confirmation, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(confirmation.title)) },
        text = {
            Text(stringResource(confirmation.message), style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph))
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) }
                PlainButton(onClick = onConfirm) { Text(stringResource(confirmation.confirm)) }
            }
        },
    )
}

/** An icon button with its [label] as content description and tooltip (docs/design.md section 5), drawn cheaply. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IconButtonWithTooltip(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick) { BitmapIcon(icon, contentDescription = label) }
    }
}
