// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/**
 * One way through an XMP [packet], which finds what it says of each [Detail] ([found]) and, if there is a [copy], writes the
 * packet into it without what the copy changes. Throws [XmlPullParserException] or an [java.io.IOException] for one that is
 * damaged, or is no XMP at all.
 */
internal class XmpWalk(packet: ByteArray, private val copy: XmpCopy? = null) {
    /** Names are read as they are written, so a copy keeps them, and [namespaces] tells what they stand for. */
    private val parser: XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        setInput(packet.inputStream(), null)
    }

    /** What the prefixes stand for in each element that is open. */
    private val namespaces = ArrayDeque(listOf(mapOf("xml" to "xml")))

    private val texts = mutableMapOf<XmpProperty, String>()

    /** What the packet says, each as one text. */
    val found: Map<Detail, String>
        get() = buildMap {
            for (property in XmpProperty.entries) texts[property]?.let { putIfAbsent(property.detail, it) }
        }

    /** The depth of the element `rdf:RDF`, whose children describe the document; 0 outside it. */
    private var descriptions = 0
    private var hasDescriptions = false
    private var isWritten = false

    fun run() {
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> open()
                XmlPullParser.END_TAG -> close()
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.IGNORABLE_WHITESPACE, XmlPullParser.ENTITY_REF -> copy?.text(text())
                XmlPullParser.PROCESSING_INSTRUCTION -> copy?.raw("<?", parser.text, "?>")
                XmlPullParser.COMMENT -> copy?.raw("<!--", parser.text, "-->")
                XmlPullParser.DOCDECL -> throw XmlPullParserException("A document type in XMP")
            }
        }
        if (!hasDescriptions) throw XmlPullParserException("No XMP")
    }

    private fun open() {
        enter()
        val depth = parser.depth
        val property = if (descriptions != 0 && depth == descriptions + 2) propertyOf(parser.name) else null
        if (property != null) {
            if (copy?.changes(property) == true) skip() else if (copy == null) note(property, valueOf(property))
            // Without a copy the value was read to its end; one that stays is copied as any other element.
            if (copy?.changes(property) != false) return
        }
        val isDescription = descriptions != 0 && depth == descriptions + 1
        val attributes = attributes(isDescription)
        copy?.open(parser.name, attributes)
        if (descriptions == 0 && isNamed(parser.name, Xmp.RDF, "RDF")) {
            descriptions = depth
            hasDescriptions = true
        } else if (isDescription && !isWritten) {
            copy?.properties()
            isWritten = true
        }
    }

    private fun close() {
        if (parser.depth == descriptions) {
            // Nothing was described: what is new needs a description of its own.
            if (!isWritten) copy?.description()
            isWritten = true
            descriptions = 0
        }
        copy?.close(parser.name)
        leave()
    }

    /** The attributes of the element, but for those of a description that say what is changed; notes what the others say. */
    private fun attributes(ofDescription: Boolean): List<Pair<String, String>> = (0 until parser.attributeCount).mapNotNull { index ->
        val name = parser.getAttributeName(index)
        val value = parser.getAttributeValue(index)
        val property = if (ofDescription) propertyOf(name) else null
        if (property != null) note(property, value)
        if (property != null && copy?.changes(property) == true) null else name to value
    }

    private fun note(property: XmpProperty, text: String) {
        if (text.isNotBlank()) texts.putIfAbsent(property, text)
    }

    /** The text of the element that was opened, up to its end, which says [property]. */
    private fun valueOf(property: XmpProperty): String {
        val value = XmpValue()
        val end = parser.depth
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.START_TAG -> {
                    enter()
                    if (isNamed(parser.name, Xmp.RDF, "li")) value.item(parser.getAttributeValue(null, "xml:lang"))
                }
                XmlPullParser.END_TAG -> {
                    leave()
                    if (parser.depth == end) return value.of(property)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> value.text(text())
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("XMP without its end")
            }
        }
    }

    /** Goes on to the end of the element that was opened. */
    private fun skip() {
        val end = parser.depth
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_TAG -> if (parser.depth == end) break
                XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("XMP without its end")
            }
        }
        leave()
    }

    /** What the text just read stands for; an entity XML does not know has none, and would be lost. */
    private fun text(): String = parser.text ?: throw XmlPullParserException("An unknown entity in XMP")

    private fun enter() {
        val declared = (0 until parser.attributeCount).mapNotNull { index ->
            val name = parser.getAttributeName(index)
            when {
                name == "xmlns" -> "" to parser.getAttributeValue(index)
                name.startsWith("xmlns:") -> name.substringAfter(':') to parser.getAttributeValue(index)
                else -> null
            }
        }
        val around = namespaces.last()
        namespaces.addLast(if (declared.isEmpty()) around else around + declared)
    }

    private fun leave() {
        namespaces.removeLast()
    }

    private fun propertyOf(name: String): XmpProperty? = XmpProperty.entries.firstOrNull { isNamed(name, it.namespace, it.local) }

    private fun isNamed(name: String, namespace: String, local: String): Boolean =
        name.substringAfter(':') == local && namespaces.last()[name.substringBefore(':', "")] == namespace
}

/** The value of a property as it is read: a text of its own, or a list of them. */
private class XmpValue {
    private val plain = StringBuilder()
    private val items = mutableListOf<StringBuilder>()

    /** The item for any language, if the list has one. */
    private var default: StringBuilder? = null

    /** The next item of a list, in [language] if it says so. */
    fun item(language: String?) {
        items += StringBuilder()
        if (language == "x-default") default = items.last()
    }

    fun text(text: String) {
        (items.lastOrNull() ?: plain).append(text)
    }

    /** The text for [property]: of a list, that for any language, or all authors or keywords put together. */
    fun of(property: XmpProperty): String {
        val texts = items.map { it.trim().toString() }.filter { it.isNotEmpty() }
        return when {
            items.isEmpty() -> plain.trim().toString()
            property == XmpProperty.Creator -> texts.joinToString("; ")
            property == XmpProperty.Subject -> texts.joinToString(", ")
            else -> (default?.trim()?.toString() ?: texts.firstOrNull()).orEmpty()
        }
    }
}
