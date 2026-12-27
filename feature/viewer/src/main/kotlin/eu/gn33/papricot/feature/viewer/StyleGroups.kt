// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The colors to choose from, [chosen] now. */
@Composable
internal fun ColorGroup(chosen: Int, onChoose: (Int) -> Unit) {
    Group(R.string.viewer_style_color) {
        for ((color, name) in ToolPresets.colors) {
            Choice(stringResource(name), selected = chosen == color, onSelect = { onChoose(color) }) {
                ColorDot(color, 1f, STYLE_SWATCH_SIZE)
            }
        }
    }
}

/** A titled group of [choices], one of which is selected, or unless it [isChoice], each of which is on or off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Group(@StringRes title: Int, isChoice: Boolean = true, choices: @Composable () -> Unit) {
    Text(
        text = stringResource(title),
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    FlowRow(
        if (isChoice) Modifier.selectableGroup() else Modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        choices()
    }
}

/** One choice, shown by [sample] and named by [label] for TalkBack, ringed when it is [selected]. */
@Composable
internal fun Choice(label: String, selected: Boolean, onSelect: () -> Unit, sample: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = CHOICE_SIZE)
            .widthIn(min = CHOICE_SIZE)
            .clip(RoundedCornerShape(CHOICE_SIZE / 2))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = label }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        sample()
    }
}
