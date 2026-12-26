// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import org.xmlpull.v1.XmlPullParserException
import java.io.IOException

/**
 * What XMP metadata, the XML a PDF describes itself in besides its information dictionary (ISO 16684-1), says of [Detail]s.
 * A packet may be large and come from anywhere, so it is gone through from start to end and never held as a tree, and one
 * that declares a document type, which XMP does not allow, is taken for damaged.
 */
internal object XmpPacket {
    /** What [packet] says; nothing if it cannot be read. */
    fun read(packet: ByteArray): Map<Detail, String> = try {
        XmpWalk(packet).also { it.run() }.found
    } catch (expected: XmlPullParserException) {
        emptyMap()
    } catch (expected: IOException) {
        emptyMap()
    }

    /**
     * [packet] with [changes], a text for each detail, empty for none; everything else in it stays. One that cannot be read is of
     * no use to anyone, and a new one takes its place, as where there is none (null).
     */
    fun write(packet: ByteArray?, changes: Map<Detail, String>): ByteArray {
        if (packet == null) return changed(EMPTY.encodeToByteArray(), changes)
        return try {
            changed(packet, changes)
        } catch (expected: XmlPullParserException) {
            changed(EMPTY.encodeToByteArray(), changes)
        } catch (expected: IOException) {
            changed(EMPTY.encodeToByteArray(), changes)
        }
    }

    private fun changed(packet: ByteArray, changes: Map<Detail, String>): ByteArray {
        val copy = XmpCopy(changes)
        XmpWalk(packet, copy).run()
        return copy.toBytes()
    }

    /** The identifier in the packet's header is the same in every packet (ISO 16684-1, 7.3.2). */
    private val EMPTY = """
        <?xpacket begin="${'\uFEFF'}" id="W5M0MpCehiHzreSzNTczkc9d"?>
        <x:xmpmeta xmlns:x="adobe:ns:meta/">
        <rdf:RDF xmlns:rdf="${Xmp.RDF}">
        </rdf:RDF>
        </x:xmpmeta>
        <?xpacket end="w"?>
    """.trimIndent()
}

/** The properties of XMP that say a [Detail], with what they are written as. */
internal enum class XmpProperty(val namespace: String, val local: String, val detail: Detail) {
    Title(Xmp.DC, "title", Detail.Title),
    Creator(Xmp.DC, "creator", Detail.Author),
    Description(Xmp.DC, "description", Detail.Subject),
    Keywords(Xmp.PDF, "Keywords", Detail.Keywords),

    /** The keywords one by one; what [Keywords] says comes first. */
    Subject(Xmp.DC, "subject", Detail.Keywords),
}

/** The namespaces XMP is written in. */
internal object Xmp {
    const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    const val DC = "http://purl.org/dc/elements/1.1/"
    const val PDF = "http://ns.adobe.com/pdf/1.3/"
}
