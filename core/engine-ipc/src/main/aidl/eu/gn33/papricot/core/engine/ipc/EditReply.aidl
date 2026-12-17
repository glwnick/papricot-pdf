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
    int added;
    /** Whether the document's outline changed. */
    boolean outlineChanged;
}
