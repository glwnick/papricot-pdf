// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

/** An XMP packet as [XmpWalk] goes through it, written again with [changes], a text for each detail, empty for none. */
internal class XmpCopy(private val changes: Map<Detail, String>) {
    private val out = StringBuilder()

    fun toBytes(): ByteArray = out.toString().encodeToByteArray()

    /** Whether what the packet says as [property] is left out for what is new. */
    fun changes(property: XmpProperty): Boolean = property.detail in changes

    fun open(name: String, attributes: List<Pair<String, String>>) {
        out.append('<').append(name)
        for ((attribute, value) in attributes) {
            out.append(' ').append(attribute).append("=\"")
            escaped(value, inAttribute = true)
            out.append('"')
        }
        out.append('>')
    }

    fun close(name: String) {
        out.append("</").append(name).append('>')
    }

    fun text(text: String) = escaped(text, inAttribute = false)

    fun raw(start: String, text: String, end: String) {
        out.append(start).append(text).append(end)
    }

    /** A description of the document with what is new. */
    fun description() {
        open("rdf:Description", listOf("xmlns:rdf" to Xmp.RDF, "rdf:about" to ""))
        properties()
        close("rdf:Description")
    }

    /** What is new, each property with the names it needs, whatever the packet calls them. */
    fun properties() {
        for (property in XmpProperty.entries) {
            val text = changes[property.detail].orEmpty()
            if (text.isEmpty()) continue
            val name = (if (property.namespace == Xmp.PDF) "pdf:" else "dc:") + property.local
            open(name, listOf("xmlns:" + name.substringBefore(':') to property.namespace))
            when (property) {
                XmpProperty.Title, XmpProperty.Description -> list("rdf:Alt", listOf(text), listOf("xml:lang" to "x-default"))
                XmpProperty.Creator -> list("rdf:Seq", listOf(text))
                XmpProperty.Subject -> list("rdf:Bag", text.split(',', ';', '\n').map(String::trim).filter(String::isNotEmpty))
                XmpProperty.Keywords -> text(text)
            }
            close(name)
        }
    }

    private fun list(kind: String, items: List<String>, attributes: List<Pair<String, String>> = emptyList()) {
        open(kind, listOf("xmlns:rdf" to Xmp.RDF))
        for (item in items) {
            open("rdf:li", attributes)
            text(item)
            close("rdf:li")
        }
        close(kind)
    }

    /** [text] with what XML gives a meaning written otherwise, and without what it allows nowhere. */
    private fun escaped(text: String, inAttribute: Boolean) {
        var at = 0
        while (at < text.length) {
            val code = text.codePointAt(at)
            at += Character.charCount(code)
            when {
                code == '&'.code -> out.append("&amp;")
                code == '<'.code -> out.append("&lt;")
                code == '>'.code -> out.append("&gt;")
                code == '"'.code && inAttribute -> out.append("&quot;")
                // A reader would make spaces or line feeds of these.
                code == '\r'.code || (inAttribute && (code == '\n'.code || code == '\t'.code)) -> out.append("&#").append(code).append(';')
                isAllowed(code) -> out.appendCodePoint(code)
            }
        }
    }

    private fun isAllowed(code: Int): Boolean = when {
        code < ' '.code -> code == '\t'.code || code == '\n'.code
        else -> code !in SURROGATES && code != NO_CHARACTER && code != NO_CHARACTER - 1
    }

    private companion object {
        val SURROGATES = 0xD800..0xDFFF
        const val NO_CHARACTER = 0xFFFF
    }
}
