// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * A digital signature to make, as SignatureParcels encodes it: the widget of the field it goes in, or the box (left, top,
 * right, bottom) of a new one, what it says, and the room it takes. Its picture goes in shared memory beside it.
 */
parcelable SignatureParcel {
    int widget;
    @nullable float[] bounds;
    @nullable String[] lines;
    @nullable String signerName;
    @nullable String reason;
    @nullable String location;
    int maxBytes;
}
