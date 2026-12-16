// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.text.BidiFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.TonalButton
import eu.gn33.papricot.feature.viewer.canvas.NoteStyle
import eu.gn33.papricot.feature.viewer.canvas.NoteThread
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of a note's sheet. */
internal const val NOTE_SHEET_TAG: String = "note_sheet"

/** The open note's sheet and the dialog writing for it, if a note is open; nothing once it is gone. */
@Composable
internal fun OpenNoteSheet(commands: NoteCommands) {
    if (commands.open == null) return
    val thread = commands.shown
    if (thread == null) {
        // Deleted, or taken back by an undo, meanwhile.
        LaunchedEffect(Unit) { commands.close() }
        return
    }
    NoteSheet(thread, commands)
    val writing = commands.writing ?: return
    val start = commands.startingText(writing, thread)
    if (start == null) {
        LaunchedEffect(writing) { commands.stopWriting() }
        return
    }
    NoteTextDialog(
        title = if (writing.kind == NoteWriting.Kind.Reply) R.string.viewer_note_reply_title else R.string.viewer_note_edit_title,
        start = start,
        save = if (writing.kind == NoteWriting.Kind.Reply) R.string.viewer_note_reply_send else R.string.viewer_note_save,
        onSave = { commands.write(writing, thread, it) },
        onDismiss = commands::stopWriting,
    )
}

/**
 * A note's [thread]: its icon, author and time, its status, its text and the replies, which the reader can select and
 * copy; in a PDF, what [commands] can do to it: reply, change its status, edit and delete it, and edit and delete a reply.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteSheet(thread: NoteThread, commands: NoteCommands) {
    ModalBottomSheet(
        onDismissRequest = commands::close,
        modifier = Modifier.testTag(NOTE_SHEET_TAG),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // As the other sheets: it reaches the bottom edge, its content clear of the navigation bar.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            val edits = commands.canEdit
            NoteHeader(thread.note, heading = true, icon = thread.note.content) {
                if (edits) {
                    EntryMenu(
                        onEdit = { commands.startEdit(thread, thread.note) },
                        onDelete = { commands.delete(thread, thread.note) }
                    )
                }
            }
            thread.state?.takeIf { it != NoteState.None }?.let { state -> StatusLabel(state, thread.status?.content?.author.orEmpty()) }
            NoteText(thread.note.content.text)
            if (edits) NoteActions(thread, commands)
            if (thread.replies.isNotEmpty()) {
                Text(
                    text = pluralStringResource(R.plurals.viewer_note_replies, thread.replies.size, thread.replies.size),
                    modifier = Modifier.padding(top = 24.dp, bottom = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                for ((index, reply) in thread.replies.withIndex()) {
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    NoteHeader(reply, heading = false, icon = null) {
                        if (edits) EntryMenu(onEdit = { commands.startEdit(thread, reply) }, onDelete = { commands.delete(thread, reply) })
                    }
                    NoteText(reply.content.text)
                }
            }
        }
    }
}

/**
 * Who wrote [entry] and when, with the note's [icon] for the note itself, a [heading] for TalkBack, and its [menu] at the
 * end.
 */
@Composable
private fun NoteHeader(entry: Annotation, heading: Boolean, icon: AnnotationContent?, menu: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            NoteIconSample(NoteStyle(icon.icon, icon.color ?: DEFAULT_NOTE_COLOR, icon.opacity))
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            val author = entry.content.author
            Text(
                text = author.ifBlank { stringResource(if (heading) R.string.viewer_note else R.string.viewer_note_reply) },
                modifier = if (heading) Modifier.semantics { heading() } else Modifier,
                style = documentText(if (heading) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall),
            )
            (entry.modified ?: entry.created)?.let { time ->
                Text(
                    text = remember(time) { formatted(time) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        menu()
    }
}

/** The text of a note or reply, to select and copy; one without text says so. */
@Composable
private fun NoteText(text: String) {
    if (text.isBlank()) {
        Text(
            text = stringResource(R.string.viewer_note_no_text),
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        SelectionContainer(Modifier.padding(top = 4.dp)) {
            Text(text, Modifier.fillMaxWidth(), style = documentText(MaterialTheme.typography.bodyLarge))
        }
    }
}

/** [style] for text from the document, which keeps its own direction but starts where the sheet's text does. */
@Composable
private fun documentText(style: TextStyle): TextStyle {
    val start = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
    return style.copy(textDirection = TextDirection.Content, textAlign = start)
}

/** The review [state] set last, and by whom. */
@Composable
private fun StatusLabel(state: NoteState, by: String) {
    val name = stringResource(stateName(state))
    Surface(
        modifier = Modifier.padding(vertical = 8.dp),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            // The name, from the document, keeps its own direction within the app's words.
            text = if (by.isBlank()) {
                name
            } else {
                stringResource(
                    R.string.viewer_note_state_by,
                    name,
                    BidiFormatter.getInstance().unicodeWrap(by)
                )
            },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/** Reply to the note of [thread], and set its status from a menu. */
@Composable
private fun NoteActions(thread: NoteThread, commands: NoteCommands) {
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TonalButton(onClick = { commands.startReply(thread) }) { Text(stringResource(R.string.viewer_note_reply_action)) }
        Box {
            var choosing by rememberSaveable { mutableStateOf(false) }
            PlainButton(onClick = { choosing = true }) { Text(stringResource(R.string.viewer_note_status)) }
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                for (state in REVIEW_STATES) {
                    DropdownMenuItem(
                        text = { Text(stringResource(stateName(state))) },
                        leadingIcon = { RadioButton(selected = (thread.state ?: NoteState.None) == state, onClick = null) },
                        onClick = {
                            choosing = false
                            commands.setState(thread, state)
                        },
                    )
                }
            }
        }
    }
}

/** A menu of what can be done to an entry: edit and delete it. */
@Composable
private fun EntryMenu(onEdit: () -> Unit, onDelete: () -> Unit) {
    Box {
        var open by rememberSaveable { mutableStateOf(false) }
        BarButton(UiR.drawable.ic_more_vert_24, stringResource(R.string.viewer_note_more), onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.viewer_note_edit)) },
                leadingIcon = { BitmapIcon(UiR.drawable.ic_edit_24, contentDescription = null) },
                onClick = {
                    open = false
                    onEdit()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.viewer_note_delete)) },
                leadingIcon = { BitmapIcon(UiR.drawable.ic_delete_24, contentDescription = null) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}

/** [time] as the reader's locale writes a date and time. */
private fun formatted(time: Instant): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date.from(time))

/** The states a note's review can be in, as other apps offer them. */
private val REVIEW_STATES = listOf(NoteState.None, NoteState.Accepted, NoteState.Rejected, NoteState.Cancelled, NoteState.Completed)

/** The color MuPDF gives a note that has none. */
private const val DEFAULT_NOTE_COLOR = 0xFFFF00
