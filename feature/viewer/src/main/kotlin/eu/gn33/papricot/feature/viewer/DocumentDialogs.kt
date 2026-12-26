// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable

/**
 * The dialogs and sheets over a shown document: a bookmark's name, a link's address, a note, a new note's text, and the
 * question before an edit of the whole document, how far writing its pages into files is, and what the scripts of its form ask and say.
 */
@Composable
internal fun DocumentDialogs(
    document: ShownDocument,
    bookmarks: BookmarkCommands,
    links: LinkFollower,
    messages: SnackbarHostState,
    notes: NoteCommands,
    annotate: AnnotateMode,
    wholeEdits: WholeEditCommands,
    fill: FillMode,
) {
    BookmarkNaming(bookmarks, document)
    LinkAddressDialog(links, messages)
    OpenNoteSheet(notes)
    if (annotate.isOn) NewNoteDialog(annotate.notes)
    WholeEditDialog(wholeEdits)
    ExportProgressDialog(document, messages)
    // Last, so over any other: what waits for a script's question waits for its answer.
    val fields = document.contents.fields
    FormScriptDialogs(document.changes.scripts, fields) { fill.writeAgain(it, fields) }
}
