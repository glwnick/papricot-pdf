// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.coversInk
import eu.gn33.papricot.feature.viewer.canvas.fitsOneLine
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the bar with the ways to change the document. */
internal const val MODE_BAR_TAG: String = "mode_bar"

/** Test tag of the way into editing what the pages show. */
internal const val EDIT_BUTTON_TAG: String = "edit_button"

/** Test tag of the way into organizing pages. */
internal const val ORGANIZE_BUTTON_TAG: String = "organize_button"

/** Something a bar at the bottom offers: [label] with its [icon], which can be chosen while it is [enabled]. */
@Stable
internal class BarItem(
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
    val tag: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/** The modes a document can be changed in, as [entries] start them; none for a document that is no PDF. */
internal fun modeItems(entries: EditEntries): List<BarItem> = listOfNotNull(
    entries.onAnnotate?.let { BarItem(R.string.viewer_annotate, UiR.drawable.ic_draw_24, ANNOTATE_BUTTON_TAG, onClick = it) },
    entries.onFill?.let { BarItem(R.string.viewer_fill, UiR.drawable.ic_signature_24, FILL_BUTTON_TAG, onClick = it) },
    entries.onEdit?.let { BarItem(R.string.viewer_edit, UiR.drawable.ic_edit_24, EDIT_BUTTON_TAG, onClick = it) },
    entries.onOrganize?.let { BarItem(R.string.viewer_organize, UiR.drawable.ic_grid_view_24, ORGANIZE_BUTTON_TAG, onClick = it) },
)

/** What the [ModeBar] offers for [document]: nothing where the top bar has room for it, as on wide windows. */
@Composable
internal fun readingModes(modes: EditModes, document: ShownDocument): List<BarItem> =
    if (ToolBarPlace.current() == ToolBarPlace.Side) emptyList() else items(modes, document)

@Composable
private fun items(modes: EditModes, document: ShownDocument): List<BarItem> {
    val items by remember(modes, document) { derivedStateOf { modeItems(modes.entries(document)) } }
    return items
}

/**
 * The ways to change the document, along the bottom while the reader reads and the bars are [shown]
 * (docs/adr/0066-organizing-pages.md); on narrow windows only, as the top bar of a wide one has room for them.
 */
@Composable
internal fun BoxScope.ModeBar(shown: Boolean, items: List<BarItem>) {
    AnimatedVisibility(
        visible = shown,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(tween(BAR_ANIMATION_MS)) { it },
        exit = slideOutVertically(tween(BAR_ANIMATION_MS)) { it },
    ) {
        BottomBar(items, Modifier.testTag(MODE_BAR_TAG))
    }
}

/**
 * What is at the bottom of the [document]: while the reader [reads], the bar of its [modes] if the bars are [barsShown], and
 * [back], the way back to where a link was followed, clear of what covers the bottom; and the [messages], always.
 */
@Composable
internal fun BoxScope.ReadingBottom(
    modes: EditModes,
    document: ShownDocument,
    reads: Boolean,
    barsShown: Boolean,
    messages: SnackbarHostState,
    back: @Composable (cover: Dp) -> Unit,
) {
    val items = readingModes(modes, document)
    val shown = reads && barsShown && items.isNotEmpty()
    val cover = if (shown) BOTTOM_BAR_COVER else 0.dp
    if (reads) back(cover)
    ModeBar(shown, items)
    // The organizer shows them itself, over what covers these.
    if (!modes.organize.isOn) ViewerMessages(messages, cover = cover)
}

/** What a bar along the bottom edge covers of the document above the navigation bar: its row and hairline. */
internal val BOTTOM_BAR_COVER: Dp = 64.dp + DividerDefaults.Thickness

/**
 * A bar along the bottom edge with [items], each its icon over its label. Where a label does not fit, as at a large font,
 * all are icons alone, each with its label as tooltip and for TalkBack.
 */
@Composable
internal fun BottomBar(items: List<BarItem>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).coversInk()) {
        HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .height(BOTTOM_BAR_COVER - DividerDefaults.Thickness)
                .padding(horizontal = 8.dp),
        ) {
            val room = minOf(maxWidth / items.size.coerceAtLeast(1), MAX_ITEM_WIDTH) - ITEM_PADDING * 2
            val width = with(LocalDensity.current) { room.roundToPx() }
            val style = MaterialTheme.typography.labelMedium
            val labelsFit = items.map { fitsOneLine(stringResource(it.label), style, width) }.all { it }
            Row(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterVertically) {
                for (item in items) BottomBarItem(item, labelsFit)
            }
        }
    }
}

@Composable
private fun RowScope.BottomBarItem(item: BarItem, withLabel: Boolean) {
    val label = stringResource(item.label)
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (item.enabled) 1f else DISABLED)
    // The tooltip's own box takes no weight.
    Box(Modifier.weight(1f, fill = false)) {
        WithTooltip(label) {
            Column(
                Modifier
                    .testTag(item.tag)
                    .widthIn(max = MAX_ITEM_WIDTH)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = item.enabled, role = Role.Button, onClick = item.onClick)
                    .padding(horizontal = ITEM_PADDING),
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BitmapIcon(item.icon, contentDescription = label, tint = color)
                if (withLabel) {
                    Text(label, Modifier.clearAndSetSemantics {}, color, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private val MAX_ITEM_WIDTH = 120.dp
private val ITEM_PADDING = 4.dp

/** Material's opacity of what is disabled. */
private const val DISABLED = 0.38f
