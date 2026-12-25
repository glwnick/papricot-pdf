// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * A digital signature in the document, but for its contents, of which it says the size: format, later and certification by
 * the ordinals of SignatureFormat, LaterChanges and Certification (-1 for none); covered, the three numbers of SignedBytes
 * or null.
 */
parcelable ReadSignatureParcel {
    @nullable String fieldName;
    int format;
    int contentsSize;
    @nullable long[] covered;
    int later;
    int certification;
    @nullable String name;
    @nullable String reason;
    @nullable String location;
    @nullable String time;
}
