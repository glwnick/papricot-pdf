// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.DocumentMetadata

/** What a reader can change of what a document says of itself: each under [key] in its information dictionary. */
internal enum class Detail(val key: String) {
    Title("Title"),
    Author("Author"),
    Subject("Subject"),
    Keywords("Keywords"),
}

/**
 * What a document says of itself (docs/adr/0073-tools-and-document-details.md): its information dictionary, and its XMP
 * metadata ([XmpPacket]). Used under the document lock.
 */
internal object DocumentDetails {
    /**
     * What the information dictionary says. MuPDF's `getMetaData` cuts a text after 255 bytes, in the middle of a letter if it
     * comes to that, so a PDF's dictionary is read itself.
     */
    fun inDictionaryOf(document: Document): DocumentMetadata {
        if (document !is PDFDocument) return DocumentMetadata(title = document.getMetaData(Document.META_INFO_TITLE)?.beginning())
        return document.trailer.using { trailer ->
            trailer.get(INFO).using { info ->
                DocumentMetadata(
                    title = info.textOf(Detail.Title.key),
                    author = info.textOf(Detail.Author.key),
                    subject = info.textOf(Detail.Subject.key),
                    keywords = info.textOf(Detail.Keywords.key),
                    creator = info.textOf("Creator"),
                    producer = info.textOf("Producer"),
                    creationDate = info.textOf("CreationDate"),
                    modificationDate = info.textOf("ModDate"),
                )
            }
        }
    }

    /** What the information dictionary says, and what only the XMP metadata does. */
    fun of(document: Document): DocumentMetadata {
        val written = inDictionaryOf(document)
        val isWhole = listOf(written.title, written.author, written.subject, written.keywords).none { it == null }
        if (document !is PDFDocument || isWhole) return written
        val packet = packetOf(document)?.let(XmpPacket::read).orEmpty()
        return written.copy(
            title = written.title ?: packet[Detail.Title]?.beginning(),
            author = written.author ?: packet[Detail.Author]?.beginning(),
            subject = written.subject ?: packet[Detail.Subject]?.beginning(),
            keywords = written.keywords ?: packet[Detail.Keywords]?.beginning(),
        )
    }

    /** What [edit] changes in [document], each with its new text, empty for none. */
    fun changes(document: PDFDocument, edit: DocumentEdit.SetDetails): Map<Detail, String> {
        val now = of(document)
        fun MutableMap<Detail, String>.note(detail: Detail, old: String?, new: String) {
            // A blank text is none, as readers take it.
            if (new.ifBlank { "" } != old.orEmpty()) put(detail, new.ifBlank { "" })
        }
        return buildMap {
            note(Detail.Title, now.title, edit.title)
            note(Detail.Author, now.author, edit.author)
            note(Detail.Subject, now.subject, edit.subject)
            note(Detail.Keywords, now.keywords, edit.keywords)
        }
    }

    /** Writes [changes] into both, inside an operation of the journal; the rest of both stays as it is. */
    fun write(document: PDFDocument, changes: Map<Detail, String>) {
        // PDF/A-4 allows them in the XMP only: a dictionary it has all the same loses them, and it gets none.
        val isInXmpOnly = document.archivePart() == LAST_ARCHIVE_PART
        val hasInfo = document.trailer.using { trailer -> trailer.get(INFO).using { it.isDictionary } }
        if (hasInfo || !isInXmpOnly) {
            document.withInfo { info ->
                for ((detail, text) in changes) {
                    val goes = isInXmpOnly || text.isEmpty()
                    if (goes) info.forget(detail.key) else document.newString(text).using { info.put(detail.key, it) }
                }
            }
        }
        val packet = XmpPacket.write(packetOf(document), changes)
        document.newDictionary().using { look ->
            look.put("Type", document.newName("Metadata"))
            look.put("Subtype", document.newName("XML"))
            // A stream of its own: the journal keeps the old one as it was, for an undo.
            document.addOwnObject(look).using { stream ->
                val buffer = Buffer()
                try {
                    buffer.writeBytes(packet)
                    stream.writeStream(buffer)
                } finally {
                    buffer.destroy()
                }
                document.trailer.using { trailer -> trailer.get("Root").using { it.put(METADATA, stream) } }
            }
        }
    }

    /** Empties the information dictionary, inside a journal operation. */
    fun clear(document: PDFDocument) = document.withInfo { info -> for (key in info.keyList()) key.using(info::delete) }

    /** Runs [block] on the information dictionary, a new one if the document has none that the journal can follow. */
    private fun PDFDocument.withInfo(block: (PDFObject) -> Unit) = trailer.using { it.get(INFO) }.using { info ->
        if (info.isIndirect && info.isDictionary) return@using block(info)
        newDictionary().using { entries ->
            info.forEachEntry { key, value -> entries.put(key, value) }
            addOwnObject(entries).using { own ->
                // Only now, as MuPDF takes a copy of the trailer for its changes once there is a first one.
                trailer.using { it.put(INFO, own) }
                block(own)
            }
        }
    }

    /** The document's XMP metadata as its stream holds it; null if there is none, or none that can be read. */
    fun packetOf(document: PDFDocument): ByteArray? = try {
        document.trailer.using { trailer ->
            trailer.get("Root").using { root ->
                root.get(METADATA).using { stream -> if (stream.isStream) stream.readStream() else null }
            }
        }
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        null
    }

    private fun PDFObject.textOf(key: String): String? =
        if (isDictionary) get(key).using { if (it.isString) it.asString()?.beginning() else null } else null

    /** The text as far as [DocumentMetadata] holds it, never with half a letter at its end; null if that is blank. */
    private fun String.beginning(): String? {
        val cut = take(DocumentMetadata.MAX_TEXT)
        val whole = if (cut.length < length && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        return whole.ifBlank { null }
    }

    private const val INFO = "Info"
    private const val METADATA = "Metadata"
    private const val LAST_ARCHIVE_PART = 4
}
