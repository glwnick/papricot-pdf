// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.RadioChoice

/** Says what the pages of pictures are like ([layout]), and has the reader change that. */
@Composable
internal fun PictureLayoutRow(layout: PictureLayout, onChange: (PictureLayout) -> Unit) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    LinkRow(stringResource(R.string.pictures_pages), summaryOf(layout), onClick = { isOpen = true })
    if (isOpen) PictureLayoutDialog(layout, onChange) { isOpen = false }
}

@Composable
private fun summaryOf(layout: PictureLayout): String {
    val size = stringResource(layout.size.label)
    val margin = stringResource(layout.margin.summary)
    return if (layout.size == PictureSize.AsPicture || layout.direction == PictureDirection.AsPicture) {
        stringResource(R.string.pictures_layout, size, margin)
    } else {
        stringResource(R.string.pictures_layout_turned, size, stringResource(layout.direction.label), margin)
    }
}

@Composable
private fun PictureLayoutDialog(layout: PictureLayout, onChange: (PictureLayout) -> Unit, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.pictures_pages)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Choices(R.string.pictures_size, PictureSize.entries, layout.size, { it.label }) { onChange(layout.copy(size = it)) }
                // A page of the picture's own shape lies as that does.
                if (layout.size != PictureSize.AsPicture) {
                    Choices(R.string.pictures_direction, PictureDirection.entries, layout.direction, { it.label }) {
                        onChange(layout.copy(direction = it))
                    }
                }
                Choices(R.string.pictures_margin, PictureMargin.entries, layout.margin, { it.label }) { onChange(layout.copy(margin = it)) }
            }
        },
        confirmButton = { PlainButton(onClick = onDone) { Text(stringResource(R.string.pictures_done)) } },
    )
}

@Composable
private fun <T> Choices(title: Int, all: List<T>, chosen: T, label: (T) -> Int, onChoose: (T) -> Unit) {
    Column(Modifier.padding(bottom = 16.dp).selectableGroup()) {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() },
        )
        for (each in all) RadioChoice(stringResource(label(each)), chosen = each == chosen) { onChoose(each) }
    }
}

private val PictureSize.label: Int
    get() = when (this) {
        PictureSize.A4 -> R.string.pictures_size_a4
        PictureSize.Letter -> R.string.pictures_size_letter
        PictureSize.AsPicture -> R.string.pictures_size_picture
    }

private val PictureDirection.label: Int
    get() = when (this) {
        PictureDirection.AsPicture -> R.string.pictures_direction_picture
        PictureDirection.Portrait -> R.string.pictures_portrait
        PictureDirection.Landscape -> R.string.pictures_landscape
    }

private val PictureMargin.label: Int
    get() = when (this) {
        PictureMargin.None -> R.string.pictures_margin_none
        PictureMargin.Small -> R.string.pictures_margin_small
        PictureMargin.Large -> R.string.pictures_margin_large
    }

private val PictureMargin.summary: Int
    get() = when (this) {
        PictureMargin.None -> R.string.pictures_without_margin
        PictureMargin.Small -> R.string.pictures_with_small_margin
        PictureMargin.Large -> R.string.pictures_with_large_margin
    }
