// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect

/**
 * What `pictures.pdf` contains (written by `tools/fixtures/make_pictures.py`), so [DocumentEngineContract] can check
 * which images an engine reports as pictures, and the [FakeDocument] twin the fake engine opens. Two A4 pages: the first
 * with a line of text, a color photo, the photo clipped to its left half, and three images that are not pictures (a
 * one-bit image, an image mask and the photo at 30% opacity); the second a scan, one gray image over the whole page.
 */
object PicturesDocument {
    const val ASSET: String = "papricot-fixtures/pictures.pdf"

    /** The pictures of the first page, in the order they are drawn: the photo, then what the clipping shows of the second. */
    val FIRST_PAGE: List<Rect> = listOf(Rect(72f, 182f, 312f, 362f), Rect(340f, 212f, 440f, 362f))

    /** The picture of the second page. */
    val SCAN: Rect = Rect(0f, 0f, 595f, 842f)

    /** How far an engine's edges may be from these, in points. */
    const val TOLERANCE: Float = 0.5f

    /** A [FakeDocument] with the same pictures, an orange and a green one, and black boxes where the others are. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(
            FakePage(
                size = PageSize(595f, 842f),
                boxes = listOf(
                    FakeBox(FIRST_PAGE[0], ORANGE, isPicture = true),
                    FakeBox(FIRST_PAGE[1], GREEN, isPicture = true),
                    FakeBox(Rect(72f, 442f, 172f, 542f), BLACK),
                    FakeBox(Rect(200f, 442f, 300f, 542f), BLACK),
                ),
                text = listOf(FakeTextRun("Night mode keeps pictures in their own colors.", Rect(72f, 52f, 390f, 66f))),
            ),
            FakePage(size = PageSize(595f, 842f), boxes = listOf(FakeBox(SCAN, GRAY, isPicture = true))),
        ),
    )

    private const val ORANGE = 0xFFE67828.toInt()
    private const val GREEN = 0xFF3CAA5A.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val GRAY = 0xFFF5F5F5.toInt()
}
