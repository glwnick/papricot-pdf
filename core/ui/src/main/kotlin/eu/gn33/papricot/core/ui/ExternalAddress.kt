// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.icu.text.IDNA

/**
 * An address outside the document, as the reader sees it and as it opens, which is the same (ADR 0021). A document can
 * write anything: invisible characters, characters that turn the text around, and letters that look like others would show
 * another address than the one that opens, so they are written in their safe form (percent-encoded, Punycode).
 *
 * [host] is where in [text] the website's name is, the part that says who is behind it. Only web, email and phone links
 * [canOpen]: others run scripts, start other apps' inner parts or reach files.
 */
class ExternalAddress private constructor(val text: String, val host: IntRange?, val canOpen: Boolean) {
    companion object {
        private val WEB = setOf("http", "https")
        private val OTHERS = setOf("mailto", "tel")
        private const val FIRST_NOT_ASCII = 0x80

        fun of(uri: String): ExternalAddress {
            val visible = visible(uri.trim())
            val scheme = visible.substringBefore(':', missingDelimiterValue = "").lowercase()
            val text = scheme + visible.drop(scheme.length)
            return when (scheme) {
                in WEB -> website(text, hostStart = "$scheme://".length)
                in OTHERS -> ExternalAddress(text, host = null, canOpen = text.length > scheme.length + 1)
                else -> ExternalAddress(text, host = null, canOpen = false)
            }
        }

        private fun website(text: String, hostStart: Int): ExternalAddress {
            val unusable = ExternalAddress(text, host = null, canOpen = false)
            if (text.length <= hostStart || !text.startsWith("://", hostStart - "://".length)) return unusable
            val end = text.indexOfAny(charArrayOf('/', '?', '#'), hostStart).let { if (it < 0) text.length else it }
            // What comes before an @ is a user name, often one made to look like another website.
            val start = text.lastIndexOf('@', end - 1).let { if (it < hostStart) hostStart else it + 1 }
            val port = Regex(":\\d*$").find(text.substring(start, end))?.value.orEmpty()
            val host = asciiName(text.substring(start, end - port.length)).orEmpty()
            if (host.isEmpty()) return unusable
            return ExternalAddress(text.take(start) + host + port + text.drop(end), start until start + host.length, canOpen = true)
        }

        /** The name browsers look up for the website [name], which no letter of another script can pass for; null for none. */
        private fun asciiName(name: String): String? {
            if (name.all { it.code < FIRST_NOT_ASCII }) return name.lowercase()
            val result = StringBuilder()
            val info = IDNA.Info()
            // Only letters, digits and hyphens: some characters would become a slash, and end the name early.
            IDNA.getUTS46Instance(IDNA.NONTRANSITIONAL_TO_ASCII or IDNA.USE_STD3_RULES).nameToASCII(name, result, info)
            return result.toString().takeUnless { info.hasErrors() }
        }

        /** [text] with everything that does not show as itself percent-encoded, as browsers do. */
        private fun visible(text: String): String = buildString {
            var index = 0
            while (index < text.length) {
                val code = text.codePointAt(index)
                index += Character.charCount(code)
                if (showsAsItself(code)) {
                    appendCodePoint(code)
                } else {
                    String(Character.toChars(code)).encodeToByteArray().forEach { append("%%%02X".format(it)) }
                }
            }
        }

        private fun showsAsItself(code: Int): Boolean = when (Character.getType(code).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
            Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
            -> false
            // Browsers read it as a slash, which would end the website's name somewhere else.
            else -> code != '\\'.code
        }
    }
}
