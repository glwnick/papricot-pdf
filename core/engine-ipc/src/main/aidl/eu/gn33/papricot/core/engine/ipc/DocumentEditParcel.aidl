// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * An edit of the whole document, as DocumentEdits encodes it, by EngineProtocol's EDIT_ action: for adding outline
 * entries, the heading and each entry's title and page.
 */
parcelable DocumentEditParcel {
    int action;
    @nullable String heading;
    @nullable String[] titles;
    @nullable int[] pages;
}
