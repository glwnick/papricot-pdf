// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import java.util.Locale

/** A text box's text as rich text (`/RC`), which MuPDF draws with its HTML engine (docs/adr/0042-text-boxes.md). */
internal object RichText {
    /**
     * [text] as rich text (`/RC`), XHTML as the PDF format describes it: in one paragraph, a line break for each line, in
     * the direction its text starts in, and in the language its CJK characters are written in.
     */
    fun richTextOf(text: String): String = buildString {
        append("<?xml version=\"1.0\"?><body xmlns=\"http://www.w3.org/1999/xhtml\" ")
        append("xmlns:xfa=\"http://www.xfa.org/schema/xfa-data/1.0/\" xfa:APIVersion=\"Acrobat:11.0.0\" xfa:spec=\"2.0.2\"")
        if (rightToLeft(text)) append(" dir=\"rtl\"")
        languageOf(text)?.let { append(" lang=\"").append(it).append('"') }
        append("><p>")
        text.split('\n').forEachIndexed { index, line ->
            if (index > 0) append("<br/>")
            escape(line, this)
        }
        append("</p></body>")
    }

    /**
     * The language [text]'s CJK characters are drawn in, as MuPDF chooses a font by it: Japanese with kana, Korean with
     * hangul, and Chinese characters alone as the device's language has them (Traditional where it does not say). Null
     * without CJK characters.
     */
    fun languageOf(text: String, locale: Locale = Locale.getDefault()): String? {
        val scripts = text.codePoints().toArray().map(Character.UnicodeScript::of).toSet()
        return when {
            Character.UnicodeScript.HIRAGANA in scripts || Character.UnicodeScript.KATAKANA in scripts -> "ja"
            Character.UnicodeScript.HANGUL in scripts -> "ko"
            Character.UnicodeScript.HAN in scripts || Character.UnicodeScript.BOPOMOFO in scripts -> when {
                locale.language == "ja" -> "ja"
                locale.language == "ko" -> "ko"
                locale.language == "zh" && simplified(locale) -> "zh-Hans"
                else -> "zh-Hant"
            }
            else -> null
        }
    }

    private fun simplified(locale: Locale): Boolean =
        locale.script == "Hans" || (locale.script.isEmpty() && locale.country in SIMPLIFIED_REGIONS)

    /** Whether [text] starts right to left: its first character with a direction of its own is written so. */
    fun rightToLeft(text: String): Boolean {
        for (codePoint in text.codePoints()) {
            when (Character.getDirectionality(codePoint)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
                else -> Unit
            }
        }
        return false
    }

    /** [text] with its line ends as `\n`, and without characters XML cannot hold. */
    fun cleaned(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').filter { c ->
        c == '\n' || c == '\t' || (c >= ' ' && c != '\uFFFE' && c != '\uFFFF')
    }

    private fun escape(text: String, into: StringBuilder) {
        for (c in text) {
            when (c) {
                '<' -> into.append("&lt;")
                '>' -> into.append("&gt;")
                '&' -> into.append("&amp;")
                else -> into.append(c)
            }
        }
    }

    private val SIMPLIFIED_REGIONS = setOf("CN", "SG", "MY")
}
