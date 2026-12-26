// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.IconButtonWithTooltip
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.R as UiR

/**
 * A file to merge: its handle, which drags the row or, tapped, offers to move it, what it is, and the way to take it off.
 */
@Composable
internal fun MergeRow(
    file: MergeFile,
    moves: RowMoves,
    onRemove: () -> Unit,
    drag: RowDrag,
    thumbnails: Thumbnails,
    showsKind: Boolean,
    modifier: Modifier = Modifier,
) {
    val isDragged = drag.dragged == file.id
    val margin = screenMargin()
    val name = file.name.orEmpty()
    Row(
        modifier = modifier
            .zIndex(if (isDragged) 1f else 0f)
            .graphicsLayer { translationY = drag.offsetOf(file.id) }
            // Only the one over others needs a ground of its own.
            .then(if (isDragged) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier)
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            // The buttons' 48 dp targets have 12 dp around their icons: the icons start and end at the margin.
            .padding(start = margin - 12.dp, end = margin - 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Handle(name, moves, Modifier.dragsRow(drag, file.id))
        FileSign(file.content == MergeContent.Picture, file.uri.toUri(), thumbnails, Modifier.padding(end = 8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (showsKind) {
                Text(
                    summaryOf(file.content),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButtonWithTooltip(UiR.drawable.ic_close_24, stringResource(R.string.merge_remove, name), onRemove)
    }
}

@Composable
private fun summaryOf(content: MergeContent?): String = when (content) {
    null -> stringResource(R.string.merge_reading)
    MergeContent.Picture -> stringResource(R.string.merge_picture)
    is MergeContent.Pdf -> pluralStringResource(R.plurals.merge_pages, content.pageCount, content.pageCount)
}

@Composable
private fun Handle(name: String, moves: RowMoves, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val move = { to: Int ->
        expanded = false
        moves.moveTo(to)
    }
    Box(modifier) {
        // Without a tooltip, which would take the drag of a finger that rests on the handle first.
        IconButton(onClick = { expanded = true }) {
            BitmapIcon(UiR.drawable.ic_drag_handle_24, contentDescription = stringResource(R.string.merge_move, name))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val isFirst = moves.index == 0
            val isLast = moves.index == moves.count - 1
            MoveItem(R.string.merge_move_top, enabled = !isFirst) { move(0) }
            MoveItem(R.string.merge_move_up, enabled = !isFirst) { move(moves.index - 1) }
            MoveItem(R.string.merge_move_down, enabled = !isLast) { move(moves.index + 1) }
            MoveItem(R.string.merge_move_bottom, enabled = !isLast) { move(moves.count - 1) }
        }
    }
}

@Composable
private fun MoveItem(label: Int, enabled: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = onClick, enabled = enabled)
}
