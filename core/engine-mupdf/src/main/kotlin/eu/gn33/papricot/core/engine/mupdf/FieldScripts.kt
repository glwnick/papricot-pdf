// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFWidget

/**
 * What the scripts of a text field say about its value, read without running them (docs/adr/0051-choices-and-dates.md):
 * the date pattern of Acrobat's date functions. The format script (`/AA /F`) counts first, then the keystroke script
 * (`/AA /K`); each is looked for on the widget, then on the fields it belongs to, as form tools write them on either.
 * Called under the document lock.
 */
internal object FieldScripts {
    /** The date pattern [widget]'s scripts write its dates in; empty when they name none. */
    fun datePatternOf(widget: PDFWidget): String = widget.getObject().using { dictionary ->
        listOf(FORMAT, KEYSTROKE).firstNotNullOfOrNull { action -> scriptOf(dictionary, action)?.let(DatePatterns::of) }.orEmpty()
    }

    /** The script of [action] on [field] or the first of its parents that has one; null for none. */
    private fun scriptOf(field: PDFObject, action: String): String? {
        val parents = mutableListOf<PDFObject>()
        try {
            var dictionary = field
            repeat(MAX_PARENTS) {
                val script = dictionary.get("AA").using { actions -> actions.get(action).using { it.get("JS").using(::textOf) } }
                if (script != null) return script
                val parent = dictionary.get("Parent").also(parents::add)
                if (!parent.isDictionary) return null
                dictionary = parent
            }
            return null
        } finally {
            parents.forEach { it.destroy() }
        }
    }

    /** A script written as a string or a stream, its first [MAX_SCRIPT] characters; null if it is neither. */
    private fun textOf(script: PDFObject): String? = when {
        script.isString -> script.asString().orEmpty().take(MAX_SCRIPT)
        script.isStream -> decode(script.readStream())
        else -> null
    }

    /** A script stream's bytes: UTF-16 after its byte order mark, else, as PDF's own encoding mostly is, Latin-1. */
    private fun decode(bytes: ByteArray): String {
        val utf16 = bytes.size >= 2 && bytes[0] == BOM_HIGH && bytes[1] == BOM_LOW
        val text = if (utf16) String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) else String(bytes, Charsets.ISO_8859_1)
        return text.take(MAX_SCRIPT)
    }

    private const val FORMAT = "F"
    private const val KEYSTROKE = "K"

    /** More parents than any field has; a field tree with a loop stops here. */
    private const val MAX_PARENTS = 32

    /** More than any format script holds; only the beginning of a longer one is read. */
    private const val MAX_SCRIPT = 64 * 1024

    private const val BOM_HIGH = 0xFE.toByte()
    private const val BOM_LOW = 0xFF.toByte()
}

/** The date patterns Acrobat's date functions name, as their scripts call them. */
internal object DatePatterns {
    /**
     * `AFDate_Format` takes the number of one of these, as Acrobat's `AForm.js` and pdf.js number them; given text, it
     * is a pattern, as `AFDate_FormatEx` takes.
     */
    val NUMBERED: List<String> = listOf(
        "m/d", "m/d/yy", "mm/dd/yy", "mm/yy", "d-mmm", "d-mmm-yy", "dd-mmm-yy", "yy-mm-dd", "mmm-yy", "mmmm-yy",
        "mmm d, yyyy", "mmmm d, yyyy", "m/d/yy h:MM tt", "m/d/yy HH:MM",
    )

    /** At most this long: a longer argument is no date pattern. */
    private const val MAX_PATTERN = 100

    /** A call of a date function with one argument: a text in double or single quotes, or a number. */
    private val CALL = Regex(
        """\bAFDate_(?:FormatEx|Format|KeystrokeEx|Keystroke)\s*\(\s*""" +
            """(?:"((?:[^"\\]|\\.){0,$MAX_PATTERN})"|'((?:[^'\\]|\\.){0,$MAX_PATTERN})'|(\d{1,3}))\s*\)""",
    )

    /** The pattern of the first call of a date function in [script]; null if it has none, or names none of the known ones. */
    fun of(script: String): String? {
        val call = CALL.find(script) ?: return null
        val (double, single, number) = call.destructured
        return when {
            number.isNotEmpty() -> NUMBERED.getOrNull(number.toInt())
            else -> unescaped(double.ifEmpty { single }).takeIf { it.isNotBlank() }
        }
    }

    /** A JavaScript string's text: each escaped character as itself, as patterns use no other escapes. */
    private fun unescaped(text: String): String = buildString {
        var escaped = false
        for (char in text) {
            if (!escaped && char == '\\') {
                escaped = true
            } else {
                append(char)
                escaped = false
            }
        }
    }
}
