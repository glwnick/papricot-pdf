// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.ink.geometry.BoxAccumulator
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import eu.gn33.papricot.core.storage.StampPicture
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.ceil

/** Makes the pictures signatures are kept as: PNG with a transparent background, cropped to the ink, sharp in print. */
internal object SignaturePictures {
    /** The most pixels a signature's picture has across or down: 600 to the inch when placed two and a half inches wide. */
    const val MAX_SIDE: Int = 1_500

    /** [strokes] as drawn; null if there are none. */
    fun of(strokes: List<Stroke>): StampPicture? {
        val box = BoxAccumulator()
        for (stroke in strokes) stroke.shape.computeBoundingBox()?.let(box::add)
        val bounds = box.box ?: return null
        val renderer = CanvasStrokeRenderer.create()
        return drawn(RectF(bounds.xMin, bounds.yMin, bounds.xMax, bounds.yMax)) { canvas, toPicture ->
            canvas.concat(toPicture)
            for (stroke in strokes) renderer.draw(canvas, stroke, toPicture)
        }
    }

    /** [text] written in [typeface] and [color]; null if nothing of it shows. */
    fun of(text: String, typeface: Typeface, color: Int): StampPicture? {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            this.color = color or OPAQUE
            textSize = TEXT_SIZE
        }
        // The outline's own bounds, as a handwriting font's strokes reach far past the letters' widths; emoji have no outline.
        val bounds = RectF()
        Path().also { paint.getTextPath(text, 0, text.length, 0f, 0f, it) }.computeBounds(bounds, true)
        // Emoji are pictures, which Android 9 does not draw much larger than they are: kept at the size they are written.
        val largest = if (bounds.isEmpty) 1f else Float.MAX_VALUE
        val letters = Rect().also { paint.getTextBounds(text, 0, text.length, it) }
        if (!letters.isEmpty) bounds.union(RectF(letters))
        if (bounds.isEmpty) return null
        return drawn(bounds, largest) { canvas, toPicture ->
            canvas.concat(toPicture)
            canvas.drawText(text, 0f, 0f, paint)
        }
    }

    /** [pixels] as they are. */
    fun of(pixels: Pixels): StampPicture {
        val bitmap = Bitmap.createBitmap(pixels.argb, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
        return encoded(bitmap)
    }

    /**
     * What [draw] draws within [bounds], made as large as a signature's picture is; the matrix leads from its coordinates.
     * It is at most [largest] times as large as [bounds].
     */
    private fun drawn(bounds: RectF, largest: Float = Float.MAX_VALUE, draw: (Canvas, Matrix) -> Unit): StampPicture? {
        val longest = maxOf(bounds.width(), bounds.height())
        if (longest <= 0f) return null
        val scale = minOf((MAX_SIDE - 2 * MARGIN) / longest, largest)
        val bitmap = createBitmap(
            ceil(bounds.width() * scale).toInt() + 2 * MARGIN,
            ceil(bounds.height() * scale).toInt() + 2 * MARGIN,
        )
        val toPicture = Matrix().apply {
            setTranslate(-bounds.left, -bounds.top)
            postScale(scale, scale)
            postTranslate(MARGIN.toFloat(), MARGIN.toFloat())
        }
        draw(Canvas(bitmap), toPicture)
        return encoded(bitmap)
    }

    private fun encoded(bitmap: Bitmap): StampPicture = try {
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) throw IOException("The signature could not be encoded")
        StampPicture(out.toByteArray(), bitmap.width, bitmap.height)
    } finally {
        bitmap.recycle()
    }

    private const val TEXT_SIZE = 200f
    private const val MARGIN = 2

    /** PNG keeps every pixel whatever this says. */
    private const val PNG_QUALITY = 100
    private const val OPAQUE = -0x1000000
}
