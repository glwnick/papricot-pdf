// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable

/**
 * The dialogs and sheets over a shown document: a bookmark's name, a link's address, a note, a new note's text, and the
 * question before flattening.
 */
@Composable
internal fun DocumentDialogs(
    document: ShownDocument,
    bookmarks: BookmarkCommands,
    links: LinkFollower,
    messages: SnackbarHostState,
    notes: NoteCommands,
    annotate: AnnotateMode,
    flatten: FlattenCommands,
) {
    BookmarkNaming(bookmarks, document)
    LinkAddressDialog(links, messages)
    OpenNoteSheet(notes)
    if (annotate.isOn) NewNoteDialog(annotate.notes)
    FlattenDialog(flatten)
}
