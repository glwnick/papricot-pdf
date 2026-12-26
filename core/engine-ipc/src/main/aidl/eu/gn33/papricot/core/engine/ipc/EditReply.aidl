// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * The outcome of an edit, undo or redo, or the edit state alone: the pages that changed (changedPages), how many areas of
 * each (areaCounts) and the areas as left, top, right, bottom; the id an added annotation got, 0 for none; whether the outline changed.
 */
parcelable EditReply {
    int error;
    @nullable int[] changedPages;
    @nullable int[] areaCounts;
    @nullable float[] areas;
    boolean canUndo;
    boolean canRedo;
    boolean hasUnsavedChanges;
    /** Whether a save now writes the document anew rather than appending to its file. */
    boolean savesInFull;
    /** Whether the document's form was flattened since it opened, and is so now. */
    boolean formFlattened;
    int added;
    /** Whether the document's outline changed. */
    boolean outlineChanged;
    /** Whether what the document says of itself changed. */
    boolean detailsChanged;
    /** Whether hidden data was removed, or came back. */
    boolean hiddenDataRemoved;
    /** For each page now, the page it was of previousPageCount, or PageOrder.NEW; null if no page was moved, turned, added or deleted. */
    @nullable int[] pageOrigins;
    int previousPageCount;
    @nullable int[] turnedPages;
    /** The ids of the annotations and widgets on copied pages. */
    @nullable int[] copiedIds;
    /** What a form's scripts say to the reader, at most ScriptMessage.MAX_MESSAGES. */
    @nullable String[] messages;
    /** What a script asks, with its buttons as the ordinal of ScriptButtons; the edit was not made. Null for nothing. */
    @nullable String question;
    int questionButtons;
    /** Whether the field refused the value, so nothing changed. */
    boolean refused;
    /** Whether the document's scripts ran for too long and no longer run. */
    boolean scriptsStopped;
}
