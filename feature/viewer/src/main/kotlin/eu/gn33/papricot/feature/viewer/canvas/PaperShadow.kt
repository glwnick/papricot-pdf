// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.graphics.Bitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Room around a page for its shadow; each page's node is this much larger than the page on every side. */
internal val PAPER_SHADOW_ROOM = 6.dp

/**
 * The paper's soft 2 dp shadow (docs/design.md section 3.3), drawn around a page from a small image (ADR 0010).
 *
 * Like Material's elevation shadow, it is two shadows: an even ambient one, and one from a light above, which falls
 * below the page and hardly at its top; the values are fitted to Material's 2 dp shadow, measured on screen. The image
 * is the shadow of a small page, computed once per screen density; drawing it as nine slices (corners as they are,
 * edges stretched along the page, where the shadow does not change) gives the shadow of any page.
 *
 * Material's elevation shadows look the same, but the render thread computes and blends them over the whole page, and
 * the first frames with them cost about 100 ms more to open a document on the emulators. Gradients cost even more
 * there, since each kind of gradient compiles a shader of its own the first time; this image is drawn the way the
 * pages themselves are, so it needs nothing new.
 */
internal class PaperShadow(density: Density) {
    /** [PAPER_SHADOW_ROOM] in whole pixels; the page starts this far inside its node. */
    val room: Int = with(density) { PAPER_SHADOW_ROOM.roundToPx() }

    /** How far the corner slices reach from the node's corner: the room, and as far into the page as the shadow changes. */
    private val corner: Int = room + with(density) { CORNER_DEPTH.roundToPx() }

    private val image: ImageBitmap = render(density)

    /**
     * Draws the shadow around the page that fills this node except for [room] on every side. Pages too small for the
     * corners (a few dozen pixels) get none.
     */
    fun DrawScope.drawAroundPage() {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        val middleWidth = width - 2 * corner
        val middleHeight = height - 2 * corner
        if (middleWidth < 0 || middleHeight < 0) return
        val far = image.width - corner
        val sides = listOf(0 to 0, far to width - corner)
        for ((sourceX, targetX) in sides) {
            for ((sourceY, targetY) in listOf(0 to 0, far to height - corner)) {
                slice(sourceX, sourceY, corner, corner, targetX, targetY, corner, corner)
            }
            // The left and right edges, stretched along the page.
            slice(sourceX, corner, corner, 1, targetX, corner, corner, middleHeight)
        }
        // The top and bottom edges.
        slice(corner, 0, 1, corner, corner, 0, middleWidth, corner)
        slice(corner, far, 1, corner, corner, height - corner, middleWidth, corner)
    }

    @Suppress("LongParameterList") // A source and a target rectangle, as drawImage takes them.
    private fun DrawScope.slice(x: Int, y: Int, w: Int, h: Int, targetX: Int, targetY: Int, targetW: Int, targetH: Int) {
        if (targetW <= 0 || targetH <= 0) return
        // Exact without filtering: corners are drawn pixel for pixel, and edges only stretch where they do not change.
        drawImage(
            image,
            IntOffset(x, y),
            IntSize(w, h),
            IntOffset(targetX, targetY),
            IntSize(targetW, targetH),
            filterQuality = FilterQuality.None
        )
    }

    /** The shadow around a page whose corner slices just meet: 2 * [corner] + 1 pixels square. */
    private fun render(density: Density): ImageBitmap {
        val size = 2 * corner + 1
        val pageLeft = room.toFloat()
        val pageRight = (size - room).toFloat()
        val ambient = SoftRect(pageLeft, pageLeft, pageRight, pageRight, AMBIENT_ALPHA, with(density) { AMBIENT_FADE.toPx() })
        val key = with(density) {
            SoftRect(
                left = pageLeft + KEY_SIDE_INSET.toPx(),
                top = pageLeft + KEY_TOP_INSET.toPx(),
                right = pageRight - KEY_SIDE_INSET.toPx(),
                bottom = pageRight + KEY_DROP.toPx(),
                alpha = KEY_ALPHA,
                fade = KEY_FADE.toPx(),
            )
        }
        val pixels = IntArray(size * size) { index ->
            val x = index % size + PIXEL_CENTER
            val y = index / size + PIXEL_CENTER
            val under = ambient.alphaAt(x, y)
            // The key shadow is drawn over the ambient one.
            val alpha = under + key.alphaAt(x, y) * (1 - under)
            (alpha * MAX_CHANNEL).roundToInt() shl ALPHA_SHIFT
        }
        val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        // A hardware bitmap, like the pages' images, so the GPU draws both the same way: on Android 9 a regular bitmap
        // next to hardware ones compiled another shader on the first frame with both, which cost 70 ms on the emulator.
        val hardware = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: return bitmap.also { it.prepareToDraw() }.asImageBitmap()
        bitmap.recycle()
        return hardware.asImageBitmap()
    }

    /** A black rectangle of [alpha] whose outside fades to nothing over [fade] pixels, soft and round at the corners. */
    private class SoftRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val alpha: Float,
        val fade: Float,
    ) {
        fun alphaAt(x: Float, y: Float): Float {
            val dx = max(max(left - x, x - right), 0f)
            val dy = max(max(top - y, y - bottom), 0f)
            val t = hypot(dx, dy) / fade
            // Strong at the edge, MIDDLE of it halfway out, nothing at the end: a soft, roughly Gaussian falloff.
            val strength = when {
                t >= 1f -> 0f
                t >= HALF -> MIDDLE * (1f - t) / HALF
                else -> 1f - (1f - MIDDLE) * t / HALF
            }
            return alpha * strength
        }
    }

    private companion object {
        val CORNER_DEPTH = 8.dp
        const val AMBIENT_ALPHA = 0.06f
        val AMBIENT_FADE = 3.dp
        const val KEY_ALPHA = 0.15f
        val KEY_FADE = 4.dp
        val KEY_SIDE_INSET = 2.dp
        val KEY_TOP_INSET = 4.dp
        val KEY_DROP = 1.dp
        const val MIDDLE = 0.35f
        const val HALF = 0.5f
        const val PIXEL_CENTER = 0.5f
        const val MAX_CHANNEL = 255f
        const val ALPHA_SHIFT = 24
    }
}
