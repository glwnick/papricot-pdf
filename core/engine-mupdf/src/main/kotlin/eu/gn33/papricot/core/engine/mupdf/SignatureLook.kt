// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Story
import eu.gn33.papricot.core.model.Rect
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * How a handwritten signature looks on a page (docs/adr/0058-placing-signatures.md): its picture, and its date as text
 * below it or beside it, whichever is drawn larger in the box it goes in. Laid out in units of its own, in which the
 * signature is as large as fits in [SIGNATURE_WIDTH] by [SIGNATURE_HEIGHT], and placed smaller or larger as needed.
 */
internal object SignatureLook {
    /** A display list of [image] and [date] in [color] for a box of [box]'s proportions; its bounds hold both. */
    fun draw(image: Image, date: String, color: Int, box: Rect): DisplayList {
        val scale = minOf(SIGNATURE_WIDTH / image.width, SIGNATURE_HEIGHT / image.height)
        val width = image.width * scale
        val height = image.height * scale
        if (date.isEmpty()) return drawn(width, height) { it.fillImage(image, Matrix(width, 0f, 0f, height, 0f, 0f), 1f, 0) }
        val html = buildString {
            append("<p")
            RichText.languageOf(date)?.let { append(" lang=\"").append(it).append('"') }
            if (RichText.rightToLeft(date)) append(" dir=\"rtl\"")
            append('>').append(StampWords.escaped(date)).append("</p>")
        }
        val css = CSS.format(color)
        val dateWidth = StampWords.measure(html, css)
        val below = Layout(maxOf(width, dateWidth), height + GAP_BELOW + DATE_HEIGHT)
        val beside = Layout(width + GAP_BESIDE + dateWidth, maxOf(height, DATE_HEIGHT))
        val isBelow = below.scaleIn(box) >= beside.scaleIn(box)
        val all = if (isBelow) below else beside
        val left = if (isBelow) (all.width - width) / 2 else 0f
        val top = if (isBelow) 0f else (all.height - height) / 2
        val dateLeft = if (isBelow) (all.width - dateWidth) / 2 else width + GAP_BESIDE
        val story = Story(html, css, DATE_SIZE)
        try {
            // At the foot of the signature, as a date is written on the same line.
            val _ = story.place(FitzRect(dateLeft, all.height - DATE_HEIGHT, dateLeft + dateWidth, all.height + DATE_HEIGHT), FitzRect())
            return drawn(all.width, all.height) {
                // In a group: MuPDF takes a stamp that holds one picture for a picture alone, and draws it again without the rest.
                val area = FitzRect(left, top, left + width, top + height)
                it.beginGroup(area, ColorSpace.DeviceRGB, false, false, Device.BLEND_NORMAL, 1f)
                it.fillImage(image, Matrix(width, 0f, 0f, height, left, top), 1f, 0)
                it.endGroup()
                story.draw(it, Matrix.Identity())
            }
        } finally {
            story.destroy()
        }
    }

    private class Layout(val width: Float, val height: Float) {
        fun scaleIn(box: Rect) = minOf(box.width / width, box.height / height)
    }

    private fun drawn(width: Float, height: Float, draw: (DisplayListDevice) -> Unit): DisplayList {
        val list = DisplayList(FitzRect(0f, 0f, width, height))
        val device = DisplayListDevice(list)
        try {
            draw(device)
            device.close()
        } finally {
            device.destroy()
        }
        return list
    }

    private const val SIGNATURE_WIDTH = 200f
    private const val SIGNATURE_HEIGHT = 80f

    /** The date's size: at the usual two inches wide, a signature's date is as large as a form's small print. */
    private const val DATE_SIZE = 13f
    private const val DATE_HEIGHT = 16f
    private const val GAP_BELOW = 2f
    private const val GAP_BESIDE = 8f

    /** On one line, in the font text boxes are written in. */
    private const val CSS = "@page{margin:0} body{margin:0;line-height:1.2;font-family:Helvetica;color:#%06x}" +
        "p{margin:0;text-align:center;white-space:nowrap}"
}
