// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Rect

/**
 * Shows the field at [area] of [page], in points, unless the reader sees all of it already, between the bars and above
 * what covers the document's bottom: then nothing moves (docs/adr/0052-field-navigation.md).
 */
internal fun DocumentCanvasState.showField(page: Int, area: Rect) {
    val place = placeOf(page, area)
    val isSeen = place != null && place.left >= 0 && place.right <= viewport.width &&
        place.top >= viewport.topPadding && place.bottom <= viewport.clearBottom
    if (!isSeen) goTo(page, PageView.Around(area))
}
