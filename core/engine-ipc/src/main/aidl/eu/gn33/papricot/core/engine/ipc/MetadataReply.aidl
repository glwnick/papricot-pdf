// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** What a document says of itself, each null for nothing; error is one of EngineProtocol's ERROR_ codes. */
parcelable MetadataReply {
    int error;
    @nullable String title;
    @nullable String author;
    @nullable String subject;
    @nullable String keywords;
    @nullable String creator;
    @nullable String producer;
    @nullable String creationDate;
    @nullable String modificationDate;
}
