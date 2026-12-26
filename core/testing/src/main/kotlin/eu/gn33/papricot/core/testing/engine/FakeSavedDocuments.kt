// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import java.io.IOException

/**
 * The files fake sessions save: a short marker naming the saved [FakeDocument], which only the engine that wrote it
 * reads back. A file whose bytes are anything else is not a document to it.
 */
internal class FakeSavedDocuments {
    private val documents = mutableListOf<FakeDocument>()

    /** The pages of the file [edit] puts in, which a fake session wrote. */
    fun pagesOf(edit: DocumentEdit.InsertPages): FakePages {
        val file = try {
            read(edit.file)
        } catch (e: IOException) {
            throw DocumentDamagedException(null, e)
        }
        if (file == null || file.password != null || file.pages.size != edit.count) throw DocumentDamagedException(null)
        return FakePages(file.pages, file.outline, emptyList())
    }

    /** Writes [document] into [target], filled up to [size] bytes; throws [IOException] if [target] cannot be written. */
    fun write(document: FakeDocument, target: WritableDocumentFile, size: Int = 0) {
        val number = synchronized(documents) {
            documents += document
            documents.size - 1
        }
        val bytes = "$MARKER$number".padEnd((size - 1).coerceAtLeast(0)).plus("\n").encodeToByteArray()
        target.truncate(0)
        target.write(0, bytes, 0, bytes.size)
        target.sync()
    }

    /** The document [source] holds, or null if it holds none; throws [IOException] if it cannot be read. */
    fun read(source: DocumentSource): FakeDocument? {
        if (source.size > MAX_BYTES) return null
        val bytes = ByteArray(source.size.toInt())
        var read = 0
        while (read < bytes.size) {
            val count = source.read(read.toLong(), bytes, read, bytes.size - read)
            if (count < 0) break
            read += count
        }
        val text = bytes.decodeToString(0, read)
        if (!text.startsWith(MARKER) || !text.endsWith("\n")) return null
        val number = text.substring(MARKER.length, text.length - 1).trimEnd().toIntOrNull() ?: return null
        return synchronized(documents) { documents.getOrNull(number) }
    }

    private companion object {
        const val MARKER = "%PDF-papricot-fake-saved "
        const val MAX_BYTES = 1L shl 20
    }
}
