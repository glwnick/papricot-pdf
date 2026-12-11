// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.Rect
import kotlin.math.max
import kotlin.math.min

/** What the reader sees of the selected text between the bars, as one area of the screen; null if that is nothing. */
internal fun DocumentCanvasState.selectionOnScreen(selection: TextSelection): Rect? {
    val layout = layout ?: return null
    val pages = layout.pagesIn(camera.visibleLeft(), camera.visibleTop(), camera.visibleRight(viewport), camera.visibleBottom(viewport))
    val places = pages.flatMap { page -> selection.areasOn(page).mapNotNull { placeOf(page, it.bounds) } }.mapNotNull { place ->
        val left = max(place.left, 0f)
        val top = max(place.top, viewport.topPadding.toFloat())
        val right = min(place.right, viewport.width.toFloat())
        val bottom = min(place.bottom, viewport.clearBottom.toFloat())
        if (left < right && top < bottom) Rect(left, top, right, bottom) else null
    }
    return places.reduceOrNull { a, b -> Rect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom)) }
}
