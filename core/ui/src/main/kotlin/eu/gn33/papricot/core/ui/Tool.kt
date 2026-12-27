// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.annotation.DrawableRes
import androidx.annotation.Keep
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * What the app does with a whole document or with several files (docs/adr/0073-tools-and-document-details.md), listed in one place
 * from home and from an open document. Those that [makeNew] documents need none; the others work on one, and are offered at
 * home, which asks for it first, unless they are only [forForms]. Kept by name, as the way to the viewer carries one.
 */
@Keep
enum class Tool(
    @DrawableRes val icon: Int,
    @StringRes val title: Int,
    @StringRes val summary: Int,
    val makeNew: Boolean = false,
    val forForms: Boolean = false,
) {
    Merge(R.drawable.ic_merge_24, R.string.ui_tool_merge, R.string.ui_tool_merge_summary, makeNew = true),
    PicturesToPdf(R.drawable.ic_photo_library_24, R.string.ui_tool_pictures, R.string.ui_tool_pictures_summary, makeNew = true),
    Organize(R.drawable.ic_grid_view_24, R.string.ui_tool_organize, R.string.ui_tool_organize_summary),
    Split(R.drawable.ic_call_split_24, R.string.ui_tool_split, R.string.ui_tool_split_summary),
    SaveAsPictures(R.drawable.ic_image_24, R.string.ui_tool_save_pictures, R.string.ui_tool_save_pictures_summary),
    Compress(R.drawable.ic_compress_24, R.string.ui_tool_compress, R.string.ui_tool_compress_summary),
    Protect(R.drawable.ic_lock_24, R.string.ui_tool_protect, R.string.ui_tool_protect_summary),
    Redact(R.drawable.ic_visibility_off_24, R.string.ui_tool_redact, R.string.ui_tool_redact_summary),
    HiddenData(R.drawable.ic_cleaning_services_24, R.string.ui_tool_hidden, R.string.ui_tool_hidden_summary),
    Details(R.drawable.ic_edit_note_24, R.string.ui_tool_details, R.string.ui_tool_details_summary),
    FlattenAnnotations(R.drawable.ic_layers_24, R.string.ui_tool_flatten, R.string.ui_tool_flatten_summary),
    FlattenForm(R.drawable.ic_layers_24, R.string.ui_tool_flatten_form, R.string.ui_tool_flatten_form_summary, forForms = true),
    ResetForm(R.drawable.ic_restart_alt_24, R.string.ui_tool_reset_form, R.string.ui_tool_reset_form_summary, forForms = true),
}

/** [tool] in a list: its icon, its name and what it does, [margin] from the sides. */
@Composable
fun ToolRow(tool: Tool, margin: Dp, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = margin, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BitmapIcon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(start = 16.dp)) {
            Text(stringResource(tool.title), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                stringResource(tool.summary),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
