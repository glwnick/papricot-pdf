// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.model.DocumentMetadata

/** What a document says of itself, each way across the binder. */
internal object MetadataReplies {
    fun encode(metadata: DocumentMetadata): MetadataReply = MetadataReply().apply {
        title = metadata.title
        author = metadata.author
        subject = metadata.subject
        keywords = metadata.keywords
        creator = metadata.creator
        producer = metadata.producer
        creationDate = metadata.creationDate
        modificationDate = metadata.modificationDate
    }

    fun decode(reply: MetadataReply): DocumentMetadata = DocumentMetadata(
        title = reply.title,
        author = reply.author,
        subject = reply.subject,
        keywords = reply.keywords,
        creator = reply.creator,
        producer = reply.producer,
        creationDate = reply.creationDate,
        modificationDate = reply.modificationDate,
    )
}
