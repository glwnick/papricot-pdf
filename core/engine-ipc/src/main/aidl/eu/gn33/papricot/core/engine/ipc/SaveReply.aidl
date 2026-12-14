// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** The outcome of a save (docs/adr/0036-saving.md): whether it wrote only the changes, and the written file's size. */
parcelable SaveReply {
    int error;
    boolean incremental;
    long size;
}
