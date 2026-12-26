// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.feature.viewer.canvas.CanvasNoting
import eu.gn33.papricot.feature.viewer.canvas.NoteStyle
import eu.gn33.papricot.feature.viewer.canvas.PlacedNote

/**
 * The note tool of annotate mode (docs/adr/0043-notes.md): a tap places a note ([draft], kept while the activity is
 * recreated) in the tool's style, as the [settings] say, whose text the reader then writes; with text it becomes an
 * annotation through [annotate], drawn over its page until the page's images show it ([pending]). A tap on a note on the
 * page opens it instead, as with every tool ([eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing.notes]). Only used on the main thread.
 */
@Stable
internal class AnnotateNotes(
    private val settings: AnnotatingSource,
    draft: MutableState<PlacedNote?>,
    private val annotate: (page: Int, content: AnnotationContent, then: () -> Unit) -> Unit,
) {
    /** The note placed whose text is being written. */
    var draft: PlacedNote? by draft
        private set

    private val pending = mutableStateListOf<PlacedNote>()

    /** What the canvas places notes with, in the tool's style as it is now. */
    fun noting(): CanvasNoting {
        val style = settings.now().styleOf(AnnotatingTool.Note)
        return CanvasNoting(NoteStyle(style.icon, style.color, style.opacity), draft, pending) { draft = it }
    }

    /** Makes the note placed an annotation saying [text]; with no text, there is none. */
    fun add(text: String) {
        val placed = draft ?: return
        draft = null
        if (text.isBlank()) return
        val content = AnnotationContent(
            kind = AnnotationKind.Text,
            bounds = placed.bounds,
            color = placed.style.color,
            opacity = placed.style.opacity,
            text = text,
            author = settings.now().author,
            icon = placed.style.icon,
        )
        pending.add(placed)
        annotate(placed.page, content) { pending.remove(placed) }
    }

    /** The pages moved: the note placed goes with its page, or away with it. */
    fun pagesMoved(pages: MovedPages) {
        draft = draft?.let { note -> pages.of(note.page)?.let { note.copy(page = it) } }
    }

    /** Lets the note placed go, without text. */
    fun cancel() {
        draft = null
    }

    /** Where to tap, while no note is being written. */
    @get:StringRes
    val hint: Int? get() = if (draft == null) R.string.viewer_note_hint else null
}

/** Keeps a placed note while the activity is recreated. */
internal val PlacedNoteSaver = listSaver<PlacedNote?, Any>(
    save = { note ->
        note?.run { listOf(page, bounds.left, bounds.top, bounds.right, bounds.bottom, style.icon.name, style.color, style.opacity) }
            .orEmpty()
    },
    restore = { values ->
        if (values.size != PLACED_NOTE_VALUES) {
            null
        } else {
            // In the order they were saved in.
            val next = values.iterator()
            PlacedNote(
                page = next.next() as Int,
                bounds = Rect(next.next() as Float, next.next() as Float, next.next() as Float, next.next() as Float),
                style = NoteStyle(
                    icon = NoteIcon.valueOf(next.next() as String),
                    color = next.next() as Int,
                    opacity = next.next() as Float
                ),
            )
        }
    },
)

private const val PLACED_NOTE_VALUES = 8
