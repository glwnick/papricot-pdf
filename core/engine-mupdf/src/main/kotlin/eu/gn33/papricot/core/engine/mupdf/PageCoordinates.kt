// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Quad as FitzQuad
import com.artifex.mupdf.fitz.Rect as FitzRect

/*
 * Page coordinates are MuPDF's own, moved so that the page's top-left corner, [origin]'s, is (0, 0).
 */

/** Converts a rectangle written in the file, which may be inverted or not finite; null if unusable. */
internal fun FitzRect.toModelOrNull(origin: FitzRect): Rect? {
    val left = x0 - origin.x0
    val top = y0 - origin.y0
    val right = x1 - origin.x0
    val bottom = y1 - origin.y0
    if (!listOf(left, top, right, bottom).all { it.isFinite() }) return null
    return Rect(minOf(left, right), minOf(top, bottom), maxOf(left, right), maxOf(top, bottom))
}

internal fun FitzQuad.toModel(origin: FitzRect): Quad = Quad(
    upperLeft = Point(ul_x - origin.x0, ul_y - origin.y0),
    upperRight = Point(ur_x - origin.x0, ur_y - origin.y0),
    lowerLeft = Point(ll_x - origin.x0, ll_y - origin.y0),
    lowerRight = Point(lr_x - origin.x0, lr_y - origin.y0),
)

internal fun FitzPoint.toModel(origin: FitzRect): Point = Point(x - origin.x0, y - origin.y0)

internal fun Rect.toFitz(origin: FitzRect): FitzRect = FitzRect(left + origin.x0, top + origin.y0, right + origin.x0, bottom + origin.y0)

internal fun Point.toFitz(origin: FitzRect): FitzPoint = FitzPoint(x + origin.x0, y + origin.y0)

internal fun Quad.toFitz(origin: FitzRect): FitzQuad = FitzQuad(
    upperLeft.x + origin.x0,
    upperLeft.y + origin.y0,
    upperRight.x + origin.x0,
    upperRight.y + origin.y0,
    lowerLeft.x + origin.x0,
    lowerLeft.y + origin.y0,
    lowerRight.x + origin.x0,
    lowerRight.y + origin.y0,
)
