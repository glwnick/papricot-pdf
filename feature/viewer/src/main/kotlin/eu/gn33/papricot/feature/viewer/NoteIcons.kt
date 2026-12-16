// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.NoteStyle
import eu.gn33.papricot.feature.viewer.canvas.drawNote

/** The icons the note tool draws notes as, [style]'s chosen, each drawn as the page will show it. */
@Composable
internal fun NoteIconGroup(style: ToolStyle, onChange: ((ToolStyle) -> ToolStyle) -> Unit) {
    Group(R.string.viewer_style_note_icon) {
        for (icon in NoteIcon.entries) {
            Choice(stringResource(iconName(icon)), selected = style.icon == icon, onSelect = { onChange { it.copy(icon = icon) } }) {
                NoteIconSample(NoteStyle(icon, style.color, style.opacity))
            }
        }
    }
}

/** A note drawn in [style], as large as an icon, as MuPDF draws it on a page. */
@Composable
internal fun NoteIconSample(style: NoteStyle) {
    Canvas(Modifier.size(ICON_SIZE)) { drawNote(style, Offset.Zero, size.minDimension) }
}

/** What a note's icon is called. */
private fun iconName(icon: NoteIcon): Int = when (icon) {
    NoteIcon.Comment -> R.string.viewer_note_icon_comment
    NoteIcon.Key -> R.string.viewer_note_icon_key
    NoteIcon.Note -> R.string.viewer_note_icon_note
    NoteIcon.Help -> R.string.viewer_note_icon_help
    NoteIcon.NewParagraph -> R.string.viewer_note_icon_new_paragraph
    NoteIcon.Paragraph -> R.string.viewer_note_icon_paragraph
    NoteIcon.Insert -> R.string.viewer_note_icon_insert
}

private val ICON_SIZE = 24.dp
