// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.feature.viewer.R

/**
 * The stamps on the pages, signatures among them (docs/adr/0058-placing-signatures.md), or other annotations of one [kind]:
 * those of each page read into [notes], how TalkBack names one ([describe]), and what a tap on one does.
 */
class CanvasStamps(
    val notes: DocumentNotes,
    val describe: @Composable (page: Int, stamp: Annotation) -> String,
    val onStamp: (page: Int, stamp: Annotation) -> Unit,
    val kind: AnnotationKind = AnnotationKind.Stamp,
)

/**
 * The stamps of [page], each where the page shows it ([geometry]), to tap, to reach with the keyboard, and for TalkBack, which
 * reads each at its place in the page's text ([order]); drawn as notes are ([PageNotes]). A touch that stops a fling
 * ([touches]) takes none.
 */
@Composable
internal fun PageStamps(page: Int, stamps: CanvasStamps, touches: TouchRecord, geometry: () -> PageGeometry, order: (Point) -> Float) {
    val label = stringResource(R.string.viewer_stamp_select)
    val on = stamps.notes.annotationsOn(page).orEmpty().filter { it.content.kind == stamps.kind }
    TapAreas(on, { it.content.bounds }, geometry) { stamp ->
        TapArea(stamps.describe(page, stamp), label, touches, order(stamp.content.bounds.middle)) { stamps.onStamp(page, stamp) }
    }
}
