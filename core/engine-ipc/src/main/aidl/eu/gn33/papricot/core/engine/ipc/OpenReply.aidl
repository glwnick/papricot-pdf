// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.IEngineSession;

/** Result of opening; status is one of the OpenStatus constants in OpenReplies.kt. */
parcelable OpenReply {
    int status;
    @nullable IEngineSession session;
    int pageCount;
    boolean repaired;
    @nullable String title;
    @nullable String author;
    @nullable String subject;
    @nullable String keywords;
    @nullable String creator;
    @nullable String producer;
    @nullable String creationDate;
    @nullable String modificationDate;
    /** The declared PDF version, or -1 for none. */
    int versionMajor = -1;
    int versionMinor = -1;
    /** The EncryptionMethod's ordinal, or -1 for a document that is not encrypted. */
    int encryptionMethod = -1;
    /** The key's length in bits, or -1 if not known. */
    int encryptionKeyBits = -1;
    /** The denied DocumentPermissions, one bit per ordinal. */
    int deniedPermissions;
    /** Signature fields in the document. */
    int signatureCount;
    /** Widgets of form fields a reader can fill in. */
    int fillableWidgetCount;
    int signableWidgetCount;
    /** Signature fields that are signed. */
    int signedCount;
    /** The Certification's ordinal, or -1 for a document that is not certified. */
    int certification = -1;
    /** The XfaForm's ordinal. */
    int xfa;
    /** Whether a save writes the document anew instead of appending to its file. */
    boolean savedInFull;
}
