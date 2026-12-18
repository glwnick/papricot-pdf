// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape

/*
 * Material's buttons, marked with a ring while they have the keyboard's focus (FocusRing.kt), which the app uses in their place
 * (an architecture rule says so).
 */

/** Material's filled [Button], for the main action of a screen or a dialog. */
@Composable
fun FilledButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.ringed(ButtonDefaults.shape, MaterialTheme.colorScheme.primary),
        enabled = enabled,
        content = content
    )
}

/** Material's [FilledTonalButton], for an action that stands out less than the main one. */
@Composable
fun TonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.ringed(ButtonDefaults.filledTonalShape, MaterialTheme.colorScheme.primary),
        enabled = enabled,
        contentPadding = contentPadding,
        content = content,
    )
}

/** Material's [OutlinedButton], for an action beside a screen's content that is not its main one. */
@Composable
fun LinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.ringed(ButtonDefaults.outlinedShape, MaterialTheme.colorScheme.primary),
        enabled = enabled,
        content = content,
    )
}

/** Material's [TextButton], for the other actions of a dialog. */
@Composable
fun PlainButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = modifier.ringed(ButtonDefaults.textShape, MaterialTheme.colorScheme.primary),
        enabled = enabled,
        content = content
    )
}

private fun Modifier.ringed(shape: Shape, color: Color): Modifier = heightIn(min = FocusRingMinHeight).focusRing(shape, color)
