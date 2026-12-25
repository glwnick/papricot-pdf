// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** Bytes, such as a digest or a part of a signature. */
parcelable BytesReply {
    int error;
    @nullable byte[] bytes;
}
