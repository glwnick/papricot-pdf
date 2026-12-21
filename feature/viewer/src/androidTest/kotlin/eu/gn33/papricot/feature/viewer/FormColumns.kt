// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakePage

/**
 * Forms for screen tests: the widgets of each page in one column of a page narrow enough that at its width each field has
 * room for touch areas of 48 dp, as a person zooming in on a form has; the fixture itself is as dense as a real form.
 */
internal object FormColumns {
    private const val WIDTH = 150f
    private const val MARGIN = 10f
    private const val GAP = 14f

    /** A document of [pages], each the widgets of a page in their order, with [signatureCount] signature fields. */
    fun of(pages: List<List<FormWidget>>, signatureCount: Int = 0): FakeDocument = FakeDocument(
        pages = pages.map { widgets ->
            var top = MARGIN
            val placed = widgets.map { widget ->
                val width = minOf(widget.bounds.width, WIDTH - 2 * MARGIN)
                widget.copy(bounds = Rect(MARGIN, top, MARGIN + width, top + widget.bounds.height)).also {
                    top += widget.bounds.height + GAP
                }
            }
            FakePage(size = PageSize(WIDTH, top + MARGIN), widgets = placed)
        },
        signatureCount = signatureCount,
    )
}
