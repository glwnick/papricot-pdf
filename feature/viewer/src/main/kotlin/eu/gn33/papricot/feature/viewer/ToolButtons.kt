// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import eu.gn33.papricot.core.ui.BitmapIcon

/** A tool to choose: an icon button that shows whether it is the [selected] one. */
@Composable
internal fun ToolButton(@DrawableRes icon: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(CONTAINER_SIZE)
                .clip(CircleShape)
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            BitmapIcon(icon, contentDescription = label, tint = tint)
        }
    }
}

/** Something to turn on or off: an icon button that shows whether it is [on]. */
@Composable
internal fun ToggleButton(@DrawableRes icon: Int, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    WithTooltip(label) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(CONTAINER_SIZE)
                .clip(CircleShape)
                .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .toggleable(value = on, role = Role.Switch, onValueChange = onChange),
            contentAlignment = Alignment.Center,
        ) {
            val tint = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            BitmapIcon(icon, contentDescription = label, tint = tint)
        }
    }
}

/** The current tool's [color] at its [opacity], as a button named [label] that opens its style. */
@Composable
internal fun StyleButton(label: String, color: Int, opacity: Float, onClick: () -> Unit) {
    StyleButton(label, onClick) { ColorDot(color, opacity, TOOL_SWATCH_SIZE) }
}

/** A button named [label] that opens the current tool's style, showing it as [sample]. */
@Composable
internal fun StyleButton(label: String, onClick: () -> Unit, sample: @Composable () -> Unit) {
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
            sample()
        }
    }
}

/**
 * A circle of [color] at [opacity], [size] wide, outlined so that it shows on any surface. It is drawn over white, as on
 * paper, so a translucent color looks as it will on the page, in the dark theme too.
 */
@Composable
internal fun ColorDot(color: Int, opacity: Float, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White)
            .background(Color(OPAQUE or color).copy(alpha = opacity))
            .border(DividerDefaults.Thickness, MaterialTheme.colorScheme.outline, CircleShape),
    )
}

/** [content] with [label] as its plain tooltip (docs/design.md section 5). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WithTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

private const val OPAQUE = -0x1000000
