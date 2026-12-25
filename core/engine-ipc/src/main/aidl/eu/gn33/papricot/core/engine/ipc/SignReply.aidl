// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** The outcome of a signing (docs/adr/0059-digital-signing.md): the signed field's name and the written file's size. */
parcelable SignReply {
    int error;
    @nullable String fieldName;
    long size;
}
