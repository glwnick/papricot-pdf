// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.Rect
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Notes (Text annotations) as the engine writes and reads them (docs/adr/0043-notes.md): a note has its icon (`/Name`)
 * and a pop-up window beside it, where other readers show its text; a reply has no window of its own, as its thread is
 * shown with the note; a reply that gives a status (`/State` and `/StateModel`) is hidden on the page, as other editors
 * write them.
 */
internal object Notes {
    /** Writes [content]'s icon, window and status to [annotation], a note on [page] (whose bounds are [origin]). */
    fun write(page: PDFPage, annotation: PDFAnnotation, content: AnnotationContent, origin: FitzRect) {
        // An icon the app does not know is kept as it is, unless another is chosen.
        if (iconOf(annotation) != content.icon) annotation.icon = content.icon.name
        if (content.inReplyTo == null) {
            annotation.popup = windowBeside(content.bounds, origin).toFitz(origin)
            // PDF/A-1 asks it of every annotation, and readers never print a window.
            annotation.getObject().using { note -> note.get(POPUP) }.using { window ->
                if (window.get(FLAGS).using { it.isNull }) window.put(FLAGS, PDFAnnotation.IS_PRINT)
            }
        } else {
            removeWindow(page, annotation)
        }
        writeState(annotation, content.state)
    }

    /** [content], read as a plain annotation, with what [annotation] says as a note. */
    fun read(annotation: PDFAnnotation, content: AnnotationContent): AnnotationContent =
        content.copy(icon = iconOf(annotation), state = stateOf(annotation))

    /** Whether [annotation] is hidden on the page; a status is, and is reported all the same. */
    fun isHidden(annotation: PDFAnnotation): Boolean = annotation.flags and PDFAnnotation.IS_HIDDEN != 0

    /** The icon [annotation] is drawn as: as MuPDF reads it, a note for an icon the app does not know. */
    private fun iconOf(annotation: PDFAnnotation): NoteIcon {
        val name = if (annotation.hasIcon()) annotation.icon else null
        return NoteIcon.entries.firstOrNull { it.name == name } ?: NoteIcon.Note
    }

    private fun stateOf(annotation: PDFAnnotation): NoteState? = withDictionary(annotation) { dictionary ->
        val state = textOf(dictionary, STATE) ?: return@withDictionary null
        val model = textOf(dictionary, STATE_MODEL) ?: if (state == MARKED || state == UNMARKED) MARKED else REVIEW
        NoteState.entries.firstOrNull { it.name == state && (it.isReview == (model == REVIEW)) }
    }

    private fun writeState(annotation: PDFAnnotation, state: NoteState?) {
        val hidden = PDFAnnotation.IS_HIDDEN
        withDictionary(annotation) { dictionary ->
            if (state == null) {
                if (textOf(dictionary, STATE) != null) {
                    dictionary.delete(STATE)
                    dictionary.delete(STATE_MODEL)
                }
            } else {
                dictionary.put(STATE, state.name)
                dictionary.put(STATE_MODEL, if (state.isReview) REVIEW else MARKED)
            }
        }
        val flags = annotation.flags
        val wanted = if (state == null) flags and hidden.inv() else flags or hidden
        if (wanted != flags) annotation.flags = wanted
    }

    /**
     * Where a note at [note]'s top left shows its text in other readers: a window as large as MuPDF makes one, beside the
     * note on the side of the page with room for it, within the page ([page]'s bounds).
     */
    fun windowBeside(note: Rect, page: FitzRect): Rect {
        val width = page.x1 - page.x0
        val height = page.y1 - page.y0
        val windowWidth = minOf(WINDOW_WIDTH, width)
        val windowHeight = minOf(WINDOW_HEIGHT, height)
        val right = note.right + WINDOW_GAP
        val left = if (right + windowWidth <= width) right else maxOf(0f, note.left - WINDOW_GAP - windowWidth)
        val top = note.top.coerceIn(0f, height - windowHeight)
        return Rect(left, top, left + windowWidth, top + windowHeight)
    }

    /**
     * Takes [annotation]'s pop-up window off [page], as MuPDF does when it deletes an annotation: out of the page's
     * `/Annots`, as MuPDF does not load windows as annotations of the page.
     */
    private fun removeWindow(page: PDFPage, annotation: PDFAnnotation) = withDictionary(annotation) { dictionary ->
        val window = dictionary.get(POPUP)
        try {
            if (window.isNull) return@withDictionary
            val pageObject = page.getObject()
            try {
                val annotations = pageObject.get(ANNOTS)
                try {
                    for (index in annotations.size() - 1 downTo 0) {
                        val entry = annotations.get(index)
                        try {
                            if (entry.equals(window)) annotations.delete(index)
                        } finally {
                            entry.destroy()
                        }
                    }
                } finally {
                    annotations.destroy()
                }
            } finally {
                pageObject.destroy()
            }
            dictionary.delete(POPUP)
        } finally {
            window.destroy()
        }
    }

    private fun textOf(dictionary: PDFObject, key: String): String? {
        val value = dictionary.get(key)
        try {
            return when {
                value.isString -> value.asString()
                value.isName -> FormValues.nameOf(value)
                else -> null
            }
        } finally {
            value.destroy()
        }
    }

    private inline fun <T> withDictionary(annotation: PDFAnnotation, block: (PDFObject) -> T): T {
        val dictionary = annotation.getObject()
        try {
            return block(dictionary)
        } finally {
            dictionary.destroy()
        }
    }

    private const val STATE = "State"
    private const val STATE_MODEL = "StateModel"
    private const val POPUP = "Popup"
    private const val FLAGS = "F"
    private const val ANNOTS = "Annots"
    private const val REVIEW = "Review"
    private const val MARKED = "Marked"
    private const val UNMARKED = "Unmarked"

    /** MuPDF's own window for a new note, 200 by 100 points, a little apart from the note. */
    private const val WINDOW_WIDTH = 200f
    private const val WINDOW_HEIGHT = 100f
    private const val WINDOW_GAP = 4f
}
