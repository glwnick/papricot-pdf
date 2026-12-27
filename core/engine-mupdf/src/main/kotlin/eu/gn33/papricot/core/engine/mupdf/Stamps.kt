// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Story
import com.artifex.mupdf.fitz.StrokeState
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.Rect
import java.util.Date
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Makes stamps on one page (docs/adr/0046-outline-stamps-flattening.md), in page coordinates as [PageAnnotations] has
 * them. Words are laid out by MuPDF's HTML engine and drawn into a display list that becomes the stamp's appearance; a
 * picture becomes the stamp's image, which MuPDF draws. Called inside a journal operation, under the document lock.
 */
internal class Stamps(private val page: PDFPage, private val origin: FitzRect = page.bounds) {
    /** Makes the stamp [edit] says at [now], and returns its id and the area it covers. */
    fun add(edit: DocumentEdit.AddStamp, now: Date): Pair<AnnotationId, Rect?> {
        val annotation = page.createAnnotation(PDFAnnotation.TYPE_STAMP)
        try {
            annotation.creationDate = now
            if (edit.author.isNotEmpty()) annotation.author = edit.author
            when (val stamp = edit.stamp) {
                is Stamp.Words -> addWords(annotation, stamp, edit.bounds)
                is Stamp.Picture -> addPicture(annotation, stamp, edit.bounds)
                is Stamp.Signature -> addSignature(annotation, stamp, edit.bounds)
            }
            annotation.modificationDate = now
            val _ = page.update()
            if (edit.stamp !is Stamp.Words) annotation.getObject().using { StampPictures(page.document as PDFDocument).compress(it) }
            val id = checkNotNull(AnnotationValues.idOf(annotation)) { "A new annotation has no object of its own" }
            return id to annotation.bounds.toModelOrNull(origin)
        } finally {
            annotation.destroy()
        }
    }

    private fun addWords(annotation: PDFAnnotation, stamp: Stamp.Words, bounds: Rect) {
        annotation.setIcon(stamp.name)
        annotation.color = AnnotationValues.colorOf(stamp.color)
        annotation.contents = listOf(stamp.title, stamp.detail).filter { it.isNotEmpty() }.joinToString("\n")
        val look = StampWords.draw(stamp)
        try {
            val frame = look.bounds
            annotation.rect = fitted(bounds, frame.x1 - frame.x0, frame.y1 - frame.y0).toFitz(origin)
            annotation.setAppearance(look)
        } finally {
            look.destroy()
        }
    }

    private fun addPicture(annotation: PDFAnnotation, stamp: Stamp.Picture, bounds: Rect) {
        // MuPDF gives a new stamp a color; a picture has none.
        annotation.color = AnnotationValues.colorOf(null)
        val image = imageOf(stamp.image)
        try {
            annotation.rect = fitted(bounds, image.width.toFloat(), image.height.toFloat()).toFitz(origin)
            annotation.setStampImage(image)
            // MuPDF draws the image only once asked, and inside the operation, or its look stays out of the file.
            annotation.requestSynthesis()
        } finally {
            image.destroy()
        }
    }

    private fun addSignature(annotation: PDFAnnotation, stamp: Stamp.Signature, bounds: Rect) {
        annotation.setIcon(SIGNATURE_NAME)
        annotation.color = AnnotationValues.colorOf(null)
        annotation.contents = listOf(stamp.title, stamp.date).filter { it.isNotEmpty() }.joinToString("\n")
        val image = imageOf(stamp.image)
        try {
            val look = SignatureLook.draw(image, stamp.date, stamp.color, bounds)
            try {
                val frame = look.bounds
                annotation.rect = fitted(bounds, frame.x1 - frame.x0, frame.y1 - frame.y0).toFitz(origin)
                annotation.setAppearance(look)
                if (stamp.date.isNotEmpty()) keepWithDate(annotation)
            } finally {
                look.destroy()
            }
        } finally {
            image.destroy()
        }
    }

    /**
     * Has MuPDF keep the look of [annotation]: it takes a stamp whose look names one picture, and no more, for that picture alone,
     * and draws it again without the date. So the picture has a second name, which nothing uses.
     */
    private fun keepWithDate(annotation: PDFAnnotation) = annotation.getObject().using { stamp ->
        stamp.get("AP").using { it.get("N") }.using { look -> look.get("Resources") }.using { it.get("XObject") }.using { pictures ->
            val picture = pictures.valueAt(0)
            picture.using { pictures.put(SIGNATURE_NAME, it) }
        }
    }

    companion object {
        /** What signature stamps are called for other apps, which is not a standard name ([Stamp.STANDARD_NAMES]). */
        private const val SIGNATURE_NAME = "Signature"

        /**
         * Throws [IllegalArgumentException] if [edit] cannot be made: a picture that MuPDF does not read. Checked before
         * the operation begins, so a refused stamp leaves no trace.
         */
        fun check(edit: DocumentEdit.AddStamp) {
            when (val stamp = edit.stamp) {
                is Stamp.Words -> Unit
                is Stamp.Picture -> imageOf(stamp.image).destroy()
                is Stamp.Signature -> imageOf(stamp.image).destroy()
            }
        }

        /** The picture [bytes] hold, or [IllegalArgumentException] if MuPDF reads none in them. */
        fun imageOf(bytes: ByteArray): Image {
            val image = try {
                Image(bytes)
            } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                throw IllegalArgumentException("Not a picture MuPDF reads", e)
            }
            if (image.width <= 0 || image.height <= 0) {
                image.destroy()
                throw IllegalArgumentException("A picture without pixels")
            }
            return image
        }

        /** The largest box of [width] by [height]'s proportions that fits in [bounds], centered in it. */
        private fun fitted(bounds: Rect, width: Float, height: Float): Rect {
            val scale = minOf(bounds.width / width, bounds.height / height)
            val fittedWidth = width * scale
            val fittedHeight = height * scale
            val left = bounds.left + (bounds.width - fittedWidth) / 2f
            val top = bounds.top + (bounds.height - fittedHeight) / 2f
            return Rect(left, top, left + fittedWidth, top + fittedHeight)
        }
    }
}

/**
 * How [Stamp.Words] look: the title, bold, over its second line, centered in a frame with round corners, all in the
 * stamp's color, laid out by MuPDF's HTML engine as text boxes are ([TextBoxes]), so any script is written in a font that
 * has it.
 */
internal object StampWords {
    /** A display list of [stamp], whose bounds are the frame's outer edge. */
    fun draw(stamp: Stamp.Words): DisplayList {
        val html = buildString {
            // Each line reads in its own direction (a Hebrew date under a Latin title reads right to left), and CJK in the
            // font of its language, as in text boxes.
            append("<div")
            RichText.languageOf(stamp.title + stamp.detail)?.let { append(" lang=\"").append(it).append('"') }
            append('>')
            paragraph("t", stamp.title)
            if (stamp.detail.isNotEmpty()) paragraph("d", stamp.detail)
            append("</div>")
        }
        val css = CSS.format(stamp.color)
        val textWidth = measure(html, css)
        val across = BORDER + PADDING_ACROSS
        val down = BORDER + PADDING_DOWN
        val width = textWidth + 2 * across
        val story = Story(html, css, TITLE_SIZE)
        try {
            val filled = FitzRect()
            val _ = story.place(FitzRect(across, down, across + textWidth, UNBOUNDED), filled)
            val height = (if (filled.isEmpty) TITLE_SIZE else filled.y1 - down) + 2 * down
            val list = DisplayList(FitzRect(0f, 0f, width, height))
            val device = DisplayListDevice(list)
            try {
                frame(device, width, height, stamp.color)
                story.draw(device, Matrix.Identity())
                device.close()
            } finally {
                device.destroy()
            }
            return list
        } finally {
            story.destroy()
        }
    }

    private fun StringBuilder.paragraph(style: String, text: String) {
        append("<p class=\"").append(style).append('"')
        if (RichText.rightToLeft(text)) append(" dir=\"rtl\"")
        append('>').append(escaped(text)).append("</p>")
    }

    /** How wide [html] is laid out in [css], on one line per paragraph: the widest line, and a little more. */
    fun measure(html: String, css: String): Float {
        val story = Story(html, css, TITLE_SIZE)
        try {
            val _ = story.place(FitzRect(0f, 0f, UNBOUNDED, UNBOUNDED), FitzRect())
            val list = DisplayList(FitzRect(0f, 0f, UNBOUNDED, UNBOUNDED))
            try {
                val device = DisplayListDevice(list)
                try {
                    story.draw(device, Matrix.Identity())
                    device.close()
                } finally {
                    device.destroy()
                }
                val text = list.toStructuredText()
                try {
                    val lines = text.blocks.orEmpty().flatMap { it.lines.orEmpty().asList() }
                    return (lines.maxOfOrNull { it.bbox.x1 - it.bbox.x0 } ?: TITLE_SIZE) + TITLE_SIZE * WIDTH_SLACK
                } finally {
                    text.destroy()
                }
            } finally {
                list.destroy()
            }
        } finally {
            story.destroy()
        }
    }

    /** The frame: a line [BORDER] wide just inside [width] by [height], its corners rounded. */
    private fun frame(device: Device, width: Float, height: Float, color: Int) {
        val half = BORDER / 2f
        val path = roundedRectangle(half, half, width - half, height - half, CORNER)
        try {
            val stroke = StrokeState(StrokeState.LINE_CAP_BUTT, StrokeState.LINE_JOIN_ROUND, BORDER, MITER_LIMIT)
            try {
                device.strokePath(path, stroke, Matrix.Identity(), ColorSpace.DeviceRGB, rgb(color), 1f, 0)
            } finally {
                stroke.destroy()
            }
        } finally {
            path.destroy()
        }
    }

    private fun roundedRectangle(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float): Path {
        // A quarter circle as one Bézier curve: its control points this far along the tangents.
        val handle = radius * (1f - KAPPA)
        return Path().apply {
            moveTo(x0 + radius, y0)
            lineTo(x1 - radius, y0)
            curveTo(x1 - handle, y0, x1, y0 + handle, x1, y0 + radius)
            lineTo(x1, y1 - radius)
            curveTo(x1, y1 - handle, x1 - handle, y1, x1 - radius, y1)
            lineTo(x0 + radius, y1)
            curveTo(x0 + handle, y1, x0, y1 - handle, x0, y1 - radius)
            lineTo(x0, y0 + radius)
            curveTo(x0, y0 + handle, x0 + handle, y0, x0 + radius, y0)
            closePath()
        }
    }

    private fun rgb(color: Int) = floatArrayOf(
        (color shr RED_SHIFT and BYTE) / BYTE.toFloat(),
        (color shr GREEN_SHIFT and BYTE) / BYTE.toFloat(),
        (color and BYTE) / BYTE.toFloat(),
    )

    fun escaped(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** The title's size; the second line's is half of it. Stamps are made large and placed smaller as needed. */
    private const val TITLE_SIZE = 24f
    private const val BORDER = 2.5f
    private const val PADDING_ACROSS = 10f
    private const val PADDING_DOWN = 5f
    private const val CORNER = 8f
    private const val MITER_LIMIT = 10f

    /** A little more room than the widest line, so that no line breaks when laid out as wide as that. */
    private const val WIDTH_SLACK = 0.25f

    /** Longer than any line; PDF/A-1 knows no number above 32,767, and where text ends is written. */
    private const val UNBOUNDED = 30_000f
    private const val KAPPA = 0.5522848f
    private const val BYTE = 0xFF
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8

    /**
     * Paragraphs centered, without margins, in the font text boxes are written in (MuPDF's Helvetica, and Android's fonts
     * for the scripts it lacks); the title bold and the second line half its size.
     */
    private const val CSS = "@page{margin:0} body{margin:0;line-height:1.2;font-family:Helvetica;color:#%06x}" +
        "p{margin:0;text-align:center;white-space:nowrap}.t{font-weight:bold;line-height:1}.d{font-size:0.5em;margin-top:0.15em}"
}
