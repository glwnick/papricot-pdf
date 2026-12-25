// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Story
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * How a digital signature looks in its field (docs/adr/0059-digital-signing.md): its picture beside its lines of text in a
 * wide field, above them in another, each as large as fits.
 */
internal object DigitalSignatureLook {
    /** A display list of [look] whose bounds are [width] by [height]. */
    fun draw(look: SignatureAppearance, width: Float, height: Float): DisplayList {
        val inside = FitzRect(PADDING, PADDING, width - PADDING, height - PADDING)
        val (pictureArea, textArea) = when {
            look.picture == null -> null to inside
            look.lines.isEmpty() -> inside to null
            width >= height * WIDE -> {
                val middle = width * PICTURE_WIDTH
                FitzRect(inside.x0, inside.y0, middle - PADDING, inside.y1) to FitzRect(middle + PADDING, inside.y0, inside.x1, inside.y1)
            }
            else -> {
                val middle = height * PICTURE_HEIGHT
                FitzRect(inside.x0, inside.y0, inside.x1, middle - PADDING) to FitzRect(inside.x0, middle + PADDING, inside.x1, inside.y1)
            }
        }
        val list = DisplayList(FitzRect(0f, 0f, width, height))
        val device = DisplayListDevice(list)
        try {
            if (pictureArea != null) drawPicture(device, checkNotNull(look.picture), pictureArea)
            if (textArea != null) drawText(device, look.lines, textArea)
            device.close()
        } finally {
            device.destroy()
        }
        return list
    }

    private fun drawPicture(device: DisplayListDevice, bytes: ByteArray, area: FitzRect) {
        val image: Image = Stamps.imageOf(bytes)
        try {
            val scale = minOf((area.x1 - area.x0) / image.width, (area.y1 - area.y0) / image.height)
            val width = image.width * scale
            val height = image.height * scale
            val left = (area.x0 + area.x1 - width) / 2
            val top = (area.y0 + area.y1 - height) / 2
            device.fillImage(image, Matrix(width, 0f, 0f, height, left, top), 1f, 0)
        } finally {
            image.destroy()
        }
    }

    /** Writes [lines] into [area] as large as fits, at most [LARGEST] points; lines wrap. */
    private fun drawText(device: DisplayListDevice, lines: List<String>, area: FitzRect) {
        val html = htmlOf(lines)
        val width = area.x1 - area.x0
        val height = area.y1 - area.y0
        var size = LARGEST
        while (true) {
            // Below the smallest size MuPDF lays out well, the text is laid out in a larger box and drawn smaller.
            val scale = minOf(1f, size / SMALLEST_LAID_OUT)
            val filled = FitzRect()
            val story = Story(html, CSS, size / scale)
            try {
                val overflows = story.place(FitzRect(0f, 0f, width / scale, height / scale), filled)
                val fits = !overflows && filled.x1 <= width / scale + ROUNDING
                if (fits || size <= SMALLEST) {
                    val top = area.y0 + maxOf(0f, (height - filled.y1 * scale) / 2)
                    drawMoved(device, story, FitzRect(0f, 0f, width / scale, height / scale), Matrix(scale, 0f, 0f, scale, area.x0, top))
                    return
                }
            } finally {
                story.destroy()
            }
            size *= STEP
        }
    }

    /**
     * Draws [story], placed in [box], moved by [placement]: through a list of its own, as MuPDF does not move the box a
     * story's text is cut to along with the text, and leaves out what is outside it.
     */
    private fun drawMoved(device: DisplayListDevice, story: Story, box: FitzRect, placement: Matrix) {
        val text = DisplayList(box)
        try {
            val own = DisplayListDevice(text)
            try {
                story.draw(own, Matrix.Identity())
                own.close()
            } finally {
                own.destroy()
            }
            text.run(device, placement, null)
        } finally {
            text.destroy()
        }
    }

    /** Each line reads in its own direction and is written in a font of its language, as in stamps ([StampWords]). */
    private fun htmlOf(lines: List<String>): String = buildString {
        lines.forEachIndexed { index, line ->
            append(if (index == 0) "<p class=\"first\"" else "<p")
            RichText.languageOf(line)?.let { append(" lang=\"").append(it).append('"') }
            if (RichText.rightToLeft(line)) append(" dir=\"rtl\"")
            append('>').append(StampWords.escaped(line)).append("</p>")
        }
    }

    private const val PADDING = 2f

    /** How many times wider than high a field is for its picture to go beside the text, and the shares the picture gets. */
    private const val WIDE = 1.8f
    private const val PICTURE_WIDTH = 0.45f
    private const val PICTURE_HEIGHT = 0.5f

    private const val LARGEST = 11f
    private const val SMALLEST = 1f
    private const val SMALLEST_LAID_OUT = 6f
    private const val STEP = 0.92f
    private const val ROUNDING = 0.5f

    private const val CSS = "@page{margin:0} body{margin:0;line-height:1.2;font-family:Helvetica;color:#000000}" +
        "p{margin:0} .first{font-size:1.15em}"
}
