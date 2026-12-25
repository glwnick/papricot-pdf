// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Rect
import androidx.compose.ui.geometry.Offset as Place
import androidx.compose.ui.geometry.Rect as Area

/**
 * What the page images show where something was, drawn again where it is being moved to (docs/adr/0058-placing-signatures.md):
 * a stamp or signature is drawn by the engine alone, so this shows it on its way without asking the engine at every step.
 * The paper around it leaves what it goes over as it is, so a signature can be put on its line. Pages are drawn in [colors]
 * through [filter], if there are any.
 */
internal class MovedImages(
    private val state: DocumentCanvasState,
    private val renderer: PageRenderer<ImageBitmap>,
    private val colors: PageColors?,
    private val filter: ColorFilter?,
) {
    /** Draws what [page]'s images show where [placement] takes [box] from, in [box]; false if there are none. */
    fun DrawScope.drawMoved(page: Int, placement: Placement, box: Rect): Boolean {
        val layout = state.layout ?: return false
        // Drawn again when the page images change.
        renderer.generation
        val keys = pageImagesOf(renderer.cache, page, viewZoom = PageGeometry.of(layout, state.camera, state.viewport, page).viewZoom)
        val hasNoSize = placement.from.width <= 0f || placement.from.height <= 0f
        if (keys.none { it.isBase } || hasNoSize) return false
        val geometry = PageGeometry.of(layout, state.camera, state.viewport, page)
        val origin = Place(geometry.clipLeft + geometry.contentLeft.toFloat(), geometry.clipTop + geometry.contentTop.toFloat())
        fun onScreen(area: Rect) = Area(
            origin.x + area.left * geometry.pointScale,
            origin.y + area.top * geometry.pointScale,
            origin.x + area.right * geometry.pointScale,
            origin.y + area.bottom * geometry.pointScale,
        )
        val from = onScreen(placement.from)
        val to = onScreen(placement.to)
        val target = onScreen(box)
        // Paper leaves what is under it as it is, whether light (multiplied) or dark (screened).
        val isDark = colors != null && PageColors.luminance(colors.paper) < PageColors.luminance(colors.ink)
        val paint = Paint().apply { blendMode = if (isDark) BlendMode.Screen else BlendMode.Multiply }
        drawIntoCanvas { canvas ->
            canvas.saveLayer(target, paint)
            withTransform({
                clipRect(target.left, target.top, target.right, target.bottom)
                translate(to.left - from.left, to.top - from.top)
                scale(to.width / from.width, to.height / from.height, pivot = from.topLeft)
                translate(geometry.clipLeft.toFloat(), geometry.clipTop.toFloat())
            }) {
                drawImages(keys, renderer.cache, geometry, filter)
            }
            canvas.restore()
        }
        return true
    }
}
