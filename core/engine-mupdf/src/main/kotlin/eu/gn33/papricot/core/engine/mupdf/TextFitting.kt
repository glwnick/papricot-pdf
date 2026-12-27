// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Archive
import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Story
import com.artifex.mupdf.fitz.Rect as FitzRect

/** Lays text out with MuPDF's HTML engine to find the box it fits in (docs/adr/0042-text-boxes.md). */
internal object TextFitting {
    class Size(val width: Float, val height: Float)

    /** The text [rich], in [css] at [size] points, with the [fonts] that names, if any. */
    class Text(val rich: String, val css: String, val size: Float, val fonts: Archive? = null)

    /**
     * The room [text] takes at most [widest] points wide: as wide as its longest line, and a
     * little more, so that no word moves to the next line at that width; all of [widest] unless [narrowed].
     */
    fun fit(text: Text, widest: Float, narrowed: Boolean = true): Size {
        val laidOut = layOut(text, widest)
        if (!narrowed) return Size(widest, laidOut.height)
        val width = (laidOut.width + text.size * WIDTH_SLACK).coerceIn(text.size, widest)
        val breaks = width < widest && layOut(text, width).height > laidOut.height + HEIGHT_TOLERANCE
        return Size(if (breaks) widest else width, laidOut.height)
    }

    /** How high [text] is laid out [width] points wide, and how wide its ink is. */
    private fun layOut(text: Text, width: Float): Size {
        val story = Story(text.rich, text.css, text.size, text.fonts)
        try {
            val filled = FitzRect()
            val _ = story.place(FitzRect(0f, 0f, width, UNBOUNDED), filled)
            val list = DisplayList(FitzRect(0f, 0f, width, UNBOUNDED))
            try {
                list.drawing { story.draw(it, Matrix.Identity()) }
                return Size(linesWidth(list), if (filled.isEmpty) 0f else filled.y1 - filled.y0)
            } finally {
                list.destroy()
            }
        } finally {
            story.destroy()
        }
    }

    /** How wide the lines drawn in [list] are, from the start of the first to the end of the last across. */
    private fun linesWidth(list: DisplayList): Float {
        val text = list.toStructuredText()
        try {
            val lines = text.blocks.orEmpty().flatMap { it.lines.orEmpty().asList() }.map { it.bbox }
            if (lines.isEmpty()) return 0f
            return lines.maxOf { it.x1 } - lines.minOf { it.x0 }
        } finally {
            text.destroy()
        }
    }

    private const val WIDTH_SLACK = 0.25f
    private const val HEIGHT_TOLERANCE = 0.01f

    /** Longer than any line; PDF/A-1 knows no number above 32,767. */
    private const val UNBOUNDED = 30_000f
}

/** Draws into this list with [draw]. */
internal inline fun DisplayList.drawing(draw: (DisplayListDevice) -> Unit) {
    val device = DisplayListDevice(this)
    try {
        draw(device)
        device.close()
    } finally {
        device.destroy()
    }
}
