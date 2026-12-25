// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState

/** Test tag of the bar shown while the box of a digital signature is drawn. */
internal const val SIGNING_BOX_BAR_TAG: String = "signing_box_bar"

/**
 * At the bottom, while the reader draws the box a digital signature goes in (docs/adr/0061-signing-flow.md): what to do, a
 * way out, and a box in the middle of what [canvas] shows for whoever cannot draw one, [show]ing the screen that signs.
 */
@Composable
internal fun BoxScope.SigningBoxBar(signing: FillSigning, canvas: DocumentCanvasState, show: () -> Unit) {
    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(SearchResultsBar.MARGIN)
            .widthIn(max = MAX_WIDTH)
            .testTag(SIGNING_BOX_BAR_TAG),
        // Round while it is one line high, as the other bars; large text makes it higher.
        shape = RoundedCornerShape(SearchResultsBar.HEIGHT / 2),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = SearchResultsBar.HEIGHT)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarButton(R.drawable.ic_clear_24, stringResource(R.string.viewer_sign_box_cancel), signing::dismiss)
            Text(
                stringResource(R.string.viewer_sign_box),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(horizontal = 8.dp, vertical = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            val label = stringResource(R.string.viewer_sign_box_middle_label)
            PlainButton(onClick = { signing.drawInMiddle(canvas, show) }, Modifier.semantics { contentDescription = label }) {
                Text(stringResource(R.string.viewer_sign_box_middle))
            }
        }
    }
}

private val MAX_WIDTH = 480.dp
