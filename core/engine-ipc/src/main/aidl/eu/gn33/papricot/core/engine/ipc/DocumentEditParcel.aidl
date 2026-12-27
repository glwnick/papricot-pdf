// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * An edit of the whole document, as DocumentEdits encodes it, by EngineProtocol's EDIT_ action: for adding outline
 * entries, the heading and each entry's title and page; for one of the pages themselves, the pages, the place they go before, the
 * quarter turns, or the size of an empty one; for its details, the title, author, subject and
 * keywords, as titles. The form's scripts run while it is made if scripts is true.
 */
parcelable DocumentEditParcel {
    int action;
    @nullable String heading;
    @nullable String[] titles;
    @nullable int[] pages;
    int before;
    int quarterTurns;
    float width;
    float height;
    boolean scripts;
    /** The kinds of hidden data to remove, as ordinals of HiddenData. */
    @nullable int[] kinds;
    /** Whether titles lose what was redacted too. */
    boolean cleansTitles;
    /** What is marked for redaction on each of pages: how many quads, none for the whole page, and their corners one after another. */
    @nullable int[] quadCounts;
    @nullable float[] corners;
}
