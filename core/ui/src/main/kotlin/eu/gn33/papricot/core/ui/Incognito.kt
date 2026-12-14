// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak

/** Whether the app is incognito ([on]), and turning it off (docs/adr/0031-privacy-controls.md). */
@Immutable
class Incognito(val on: Boolean, val turnOff: () -> Unit)

/**
 * The app's [Incognito]; outside the activity (in tests of a single screen), off. Not static: a change redraws only the
 * indicators that read it, not every screen below the activity.
 */
val LocalIncognito = compositionLocalOf { Incognito(on = false, turnOff = {}) }

/** The test tag of [IncognitoIndicator]'s button. */
const val INCOGNITO_INDICATOR_TAG = "incognito_indicator"

/**
 * A calm sign in a top bar that the app is incognito, shown only while it is: an icon button in the bar's own color,
 * whose dialog says what incognito does and can turn it off.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncognitoIndicator(modifier: Modifier = Modifier) {
    val incognito = LocalIncognito.current
    var explaining by rememberSaveable { mutableStateOf(false) }
    if (!incognito.on) return
    val label = stringResource(R.string.ui_incognito_on)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = { explaining = true }, modifier = modifier.testTag(INCOGNITO_INDICATOR_TAG)) {
            BitmapIcon(R.drawable.ic_incognito_24, contentDescription = label)
        }
    }
    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text(label) },
            text = {
                Text(
                    stringResource(R.string.ui_incognito_explained),
                    style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                )
            },
            confirmButton = {
                DialogButtons {
                    PlainButton(
                        onClick = {
                            explaining = false
                            incognito.turnOff()
                        },
                    ) { Text(stringResource(R.string.ui_incognito_turn_off)) }
                    PlainButton(onClick = { explaining = false }) { Text(stringResource(R.string.ui_ok)) }
                }
            },
        )
    }
}
