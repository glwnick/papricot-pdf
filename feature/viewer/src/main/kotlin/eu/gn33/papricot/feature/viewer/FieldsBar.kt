// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Test tag of the bar to go through a form's fields with. */
internal const val FIELDS_BAR_TAG: String = "fields_bar"

/**
 * At the bottom, above the keyboard, while Fill & Sign mode is on: the list of the form's fields ([onList]), the one the
 * reader is at, and the buttons to the one before and the next (docs/adr/0052-field-navigation.md). As search's bar.
 */
@Composable
internal fun BoxScope.FieldsBar(tour: FieldTour, onList: () -> Unit) {
    if (!tour.mode.isOn) return
    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(
                ViewerBars.insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom).union(WindowInsets.ime),
            )
            .padding(SearchResultsBar.MARGIN)
            .widthIn(max = MAX_WIDTH)
            .testTag(FIELDS_BAR_TAG),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = SearchResultsBar.HEIGHT)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarButton(R.drawable.ic_results_24, stringResource(R.string.viewer_fields), onList)
            Where(tour, Modifier.weight(1f, fill = false))
            BarButton(
                R.drawable.ic_previous_24,
                stringResource(R.string.viewer_fields_previous),
                onClick = { tour.go(forward = false) },
                enabled = !tour.isPast(forward = false),
            )
            BarButton(
                R.drawable.ic_next_24,
                stringResource(R.string.viewer_fields_next),
                onClick = { tour.go(forward = true) },
                enabled = !tour.isPast(forward = true),
            )
        }
    }
}

/** The field the reader is at, or that there are no more; TalkBack hears it as it changes, with what the field holds. */
@Composable
private fun Where(tour: FieldTour, modifier: Modifier) {
    val resources = LocalResources.current
    val at = tour.mode.at
    val isPastEnd = tour.isPast(forward = true) || tour.isPast(forward = false)
    val text = when {
        isPastEnd -> stringResource(R.string.viewer_fields_no_more)
        at == null -> stringResource(R.string.viewer_fields_choose)
        else -> FieldSpeech.nameOf(at.widget, resources)
    }
    val spoken = if (at == null || isPastEnd) {
        text
    } else {
        listOfNotNull(FieldSpeech.describe(at.widget, resources), FieldSpeech.stateOf(at.widget, resources)).joinToString()
    }
    Text(
        text = text,
        modifier = modifier
            .widthIn(min = 120.dp)
            .padding(horizontal = 12.dp)
            .semantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            },
        // In the form's language, whatever the app's.
        style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val MAX_WIDTH = 480.dp
