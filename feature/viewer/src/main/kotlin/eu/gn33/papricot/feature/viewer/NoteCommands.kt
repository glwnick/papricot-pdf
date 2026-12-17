// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalResources
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.feature.viewer.canvas.CanvasNotes
import eu.gn33.papricot.feature.viewer.canvas.DocumentNotes
import eu.gn33.papricot.feature.viewer.canvas.NoteThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/** The note on [page] whose thread is open: [id] is its annotation's. */
internal data class OpenNote(val page: Int, val id: Int)

/** What the note commands keep while the activity is recreated: the [open] note, and what is being [written] for it. */
internal class KeptNotes(val open: MutableState<OpenNote?>, val written: MutableState<NoteWriting?>)

/** What the note dialog writes: a reply to note [id] on [page], or the [Edit] of annotation [id], the note or a reply. */
internal data class NoteWriting(val kind: Kind, val page: Int, val id: Int) {
    enum class Kind { Reply, Edit }
}

/**
 * What the reader does with the notes of [document] (docs/adr/0043-notes.md): open one's thread ([open], kept while the
 * activity is recreated), and, in a PDF, reply, change a note's or reply's text, set a note's review status and delete
 * either, each one step to undo, under the author name the [annotating] settings give. A deletion is told in [messages],
 * with a way to take it back while nothing was changed since.
 */
@Stable
internal class NoteCommands(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: Resources,
    private val annotating: () -> Annotating,
    kept: KeptNotes,
) {
    /** The notes of the document's pages. */
    val notes: DocumentNotes get() = document.contents.notes

    var open: OpenNote? by kept.open
        private set

    /** What the reader writes now, if anything: a reply or another text. */
    var writing: NoteWriting? by kept.written
        private set

    /** The thread of the open note as last shown, while its page is read again. */
    private var lastShown: NoteThread? = null

    /** The version of the document: how many changes it had. */
    fun version(): Int = document.changes.steps

    /** Whether notes can be written here: in a PDF. */
    val canEdit: Boolean get() = document.properties.info.version != null

    /** The thread of the open note; null if none is open, or once it is gone (deleted, or undone). */
    val shown: NoteThread?
        get() {
            val note = open ?: return null
            return notes.threadOf(note.page, AnnotationId(note.id), lastShown).also { lastShown = it }
        }

    fun open(thread: NoteThread) {
        lastShown = thread
        open = OpenNote(thread.page, thread.id.value)
    }

    fun close() {
        open = null
        writing = null
        lastShown = null
    }

    fun startReply(thread: NoteThread) {
        writing = NoteWriting(NoteWriting.Kind.Reply, thread.page, thread.id.value)
    }

    fun startEdit(thread: NoteThread, annotation: Annotation) {
        writing = NoteWriting(NoteWriting.Kind.Edit, thread.page, annotation.id.value)
    }

    fun stopWriting() {
        writing = null
    }

    /** The text the dialog starts from for [writing] in [thread]: the text being changed, or none for a reply. */
    fun startingText(writing: NoteWriting, thread: NoteThread): String? = when (writing.kind) {
        NoteWriting.Kind.Reply -> ""
        NoteWriting.Kind.Edit -> thread.annotation(AnnotationId(writing.id))?.content?.text
    }

    /** Writes [text] as [writing] says, into [thread]. */
    fun write(writing: NoteWriting, thread: NoteThread, text: String) {
        this.writing = null
        val edit = when (writing.kind) {
            NoteWriting.Kind.Reply -> DocumentEdit.AddAnnotation(PageIndex(thread.page), answer(thread, text))
            NoteWriting.Kind.Edit -> {
                val changed = thread.annotation(AnnotationId(writing.id)) ?: return
                DocumentEdit.ChangeAnnotation(PageIndex(thread.page), changed.id, changed.content.copy(text = text))
            }
        }
        change(thread.page) { document.file.edit(edit) }
    }

    /** Sets the review [state] of [thread]'s note, as other apps do: a hidden reply that says so. */
    fun setState(thread: NoteThread, state: NoteState) {
        val author = annotating().author
        val name = resources.getString(stateName(state))
        val text = if (author.isBlank()) name else resources.getString(R.string.viewer_note_state_set_by, name, author)
        val status = answer(thread, text).copy(state = state)
        change(thread.page) { document.file.edit(DocumentEdit.AddAnnotation(PageIndex(thread.page), status)) }
    }

    /** Deletes [annotation] of [thread]: the note goes with every reply to it, a reply with the replies to it. */
    fun delete(thread: NoteThread, annotation: Annotation) {
        val isNote = annotation.id == thread.id
        if (isNote) close()
        val message = if (isNote) R.string.viewer_note_deleted else R.string.viewer_note_reply_deleted
        change(thread.page, then = { scope.launch { offerUndo(message, thread.page) } }) {
            document.file.edit(DocumentEdit.DeleteAnnotations(PageIndex(thread.page), listOf(annotation.id)))
        }
    }

    /** A reply to [thread]'s note saying [text], where the note is and in its look. */
    private fun answer(thread: NoteThread, text: String): AnnotationContent {
        val note = thread.note.content
        return AnnotationContent(
            kind = AnnotationKind.Text,
            bounds = note.bounds,
            color = note.color,
            opacity = note.opacity,
            text = text,
            author = annotating().author,
            inReplyTo = thread.id,
            icon = note.icon,
        )
    }

    /**
     * Tells the reader [message], with Undo, which takes the deletion back while it is still the last change; the message
     * goes once another change is made.
     */
    private suspend fun offerUndo(message: Int, page: Int) {
        val changes = document.changes
        val after = changes.steps
        messages.currentSnackbarData?.dismiss()
        val undone = scope.async {
            messages.showSnackbar(
                resources.getString(message),
                actionLabel = resources.getString(R.string.viewer_undo),
                // Time to read it and decide; Android keeps one with an action longer still while TalkBack is on.
                duration = SnackbarDuration.Long,
            ) == SnackbarResult.ActionPerformed
        }
        val changed = scope.async { snapshotFlow { changes.steps }.first { it != after } }
        val takeBack = select {
            undone.onAwait { it }
            changed.onAwait { false }
        }
        if (!undone.isCompleted) messages.currentSnackbarData?.dismiss()
        changed.cancel()
        if (takeBack && changes.steps == after) change(page) { document.file.undo() }
    }

    /**
     * Makes [change] once editing is allowed, then reads the notes of [page] again, for the open thread to show it, and
     * runs [then] if it was made.
     */
    private fun change(page: Int, then: () -> Unit = {}, change: suspend () -> Unit) {
        document.changes.consent.startEditing {
            scope.launch {
                try {
                    change()
                    notes.reload(page, document.changes.steps)
                    then()
                } catch (expected: EngineDiedException) {
                    // The viewer says so.
                } catch (expected: IllegalStateException) {
                    // Nothing left to undo: another change took it already.
                }
            }
        }
    }
}

/** The note itself or one of its replies, by [id]. */
internal fun NoteThread.annotation(id: AnnotationId): Annotation? =
    if (note.id == id) note else (replies + listOfNotNull(status)).firstOrNull { it.id == id }

/** What a review state is called. */
internal fun stateName(state: NoteState): Int = when (state) {
    NoteState.None -> R.string.viewer_note_state_none
    NoteState.Accepted -> R.string.viewer_note_state_accepted
    NoteState.Rejected -> R.string.viewer_note_state_rejected
    NoteState.Cancelled -> R.string.viewer_note_state_cancelled
    NoteState.Completed -> R.string.viewer_note_state_completed
    NoteState.Marked -> R.string.viewer_note_state_marked
    NoteState.Unmarked -> R.string.viewer_note_state_unmarked
}

private val OpenNoteSaver = listSaver<OpenNote?, Int>(
    save = { note -> note?.let { listOf(it.page, it.id) }.orEmpty() },
    restore = { values -> if (values.size == 2) OpenNote(values[0], values[1]) else null },
)

private val NoteWritingSaver = listSaver<NoteWriting?, Int>(
    save = { writing -> writing?.let { listOf(it.kind.ordinal, it.page, it.id) }.orEmpty() },
    restore = { values -> if (values.size == 3) NoteWriting(NoteWriting.Kind.entries[values[0]], values[1], values[2]) else null },
)

/** The note commands for [document], telling the reader in [messages]; the open thread and what is written survive rotation. */
@Composable
internal fun rememberNoteCommands(document: ShownDocument, messages: SnackbarHostState, annotating: Annotating): NoteCommands {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val current by rememberUpdatedState(annotating)
    val open = rememberSaveable(document, stateSaver = OpenNoteSaver) { mutableStateOf<OpenNote?>(null) }
    val writing = rememberSaveable(document, stateSaver = NoteWritingSaver) { mutableStateOf<NoteWriting?>(null) }
    return remember(document, messages, resources) {
        NoteCommands(document, scope, messages, resources, { current }, KeptNotes(open, writing))
    }
}

/** The notes on the pages, which open in [commands], named for TalkBack by who wrote them, what they say, the replies and status. */
@Composable
internal fun rememberCanvasNotes(commands: NoteCommands): CanvasNotes {
    val resources = LocalResources.current
    return remember(commands, resources) {
        CanvasNotes(
            commands.notes,
            version = commands::version,
            describe = { thread -> describe(thread, resources) },
            onNote = commands::open
        )
    }
}

/** What TalkBack says of a note on a page: by whom, the start of its text, how many replies it has, and its status. */
private fun describe(thread: NoteThread, resources: Resources): String {
    val author = thread.note.content.author
    val text = thread.note.content.text.trim()
    return listOfNotNull(
        if (author.isBlank()) resources.getString(R.string.viewer_note) else resources.getString(R.string.viewer_note_by, author),
        text.takeIf { it.isNotEmpty() }?.let { if (it.length > MAX_DESCRIBED) it.take(MAX_DESCRIBED) + "\u2026" else it },
        thread.replies.size.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.viewer_note_replies, it, it) },
        thread.state?.takeIf { it != NoteState.None }?.let { resources.getString(stateName(it)) },
    ).joinToString(". ")
}

/** As much of a note's text as TalkBack reads before the sheet is opened: a few lines. */
private const val MAX_DESCRIBED = 200
