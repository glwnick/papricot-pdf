// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import eu.gn33.papricot.core.ui.R as UiR

/** One page: its picture with a mark that says whether it is selected, and its label or number below. */
@Composable
internal fun OrganizedPage(page: Int, mode: OrganizeMode, document: ShownDocument, box: IntSize, dragged: Boolean, modifier: Modifier) {
    val isSelected = page in mode.selection
    val isDamaged = page in document.renderer.damagedPages
    val description = if (isDamaged) stringResource(R.string.viewer_page_damaged, page + 1) else pageCaption(page, document.pageLabels)
    val actions = moveActions(page, mode, document)
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .alpha(if (dragged) DRAGGED else 1f)
            .clip(RoundedCornerShape(CELL_CORNER))
            .background(if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Checkbox) { mode.selection.toggle(page) }
            .semantics {
                contentDescription = description
                selected = isSelected
                customActions = actions
            }
            .padding(PAPER_MARGIN),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            PagePicture(page, document, box, if (isSelected) accent else null, Modifier.fillMaxWidth())
            SelectedMark(isSelected, Modifier.align(Alignment.TopStart).padding(4.dp))
        }
        Text(
            text = thumbnailLabel(page, document.pageLabels),
            modifier = Modifier.padding(top = PAPER_MARGIN).clearAndSetSemantics {},
            fontWeight = if (isSelected) FontWeight.Medium else null,
            style = MaterialTheme.typography.bodySmall,
            color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A check on a page that is selected. */
@Composable
private fun SelectedMark(isSelected: Boolean, modifier: Modifier) {
    if (!isSelected) return
    Box(modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) {
        BitmapIcon(UiR.drawable.ic_check_24, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
    }
}

/** What TalkBack offers on [page] in place of dragging: one place back or on, and where the pages selected could go. */
@Composable
private fun moveActions(page: Int, mode: OrganizeMode, document: ShownDocument): List<CustomAccessibilityAction> {
    val resources = LocalResources.current
    val labels = document.pageLabels
    val selected = mode.selection.pages
    val action = { label: String, pages: List<Int>, before: Int ->
        CustomAccessibilityAction(label) {
            mode.move(pages, before)
            true
        }
    }
    return buildList {
        if (page > 0) {
            add(action(resources.getString(R.string.viewer_pages_move_before, pageName(page - 1, labels)), listOf(page), page - 1))
        }
        if (page < mode.pageCount - 1) {
            add(action(resources.getString(R.string.viewer_pages_move_after, pageName(page + 1, labels)), listOf(page), page + 2))
        }
        if (selected.isNotEmpty() && page !in selected) {
            add(action(resources.getString(R.string.viewer_pages_move_here_before), selected, page))
            add(action(resources.getString(R.string.viewer_pages_move_here_after), selected, page + 1))
        }
    }
}

private val CELL_CORNER = 8.dp

/** How much of a page shows where it was while it is dragged. */
private const val DRAGGED = 0.38f
