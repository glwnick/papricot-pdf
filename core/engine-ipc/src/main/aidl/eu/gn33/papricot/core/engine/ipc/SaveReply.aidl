// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** The outcome of a save (docs/adr/0036-saving.md): whether it wrote only the changes, the written file's size, and
 * the pages whose added text became part of them (docs/adr/0079-text-on-pages.md). */
parcelable SaveReply {
    int error;
    boolean incremental;
    long size;
    @nullable int[] settled;
}
