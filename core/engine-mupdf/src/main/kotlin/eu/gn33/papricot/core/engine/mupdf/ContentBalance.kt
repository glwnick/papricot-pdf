// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

/**
 * How a page's content leaves the graphics state (docs/adr/0046-outline-stamps-flattening.md): how many `Q` it has
 * without a `q` before them ([unopened]), and how many `q` are still open at its end ([unclosed]). Something drawn after
 * the content is drawn as the page starts only once as many `q` are put before it and as many `Q` after it, as MuPDF's
 * `pdf_count_q_balance` counts for its own flattening.
 */
internal data class ContentBalance(val unopened: Int, val unclosed: Int) {
    companion object {
        /** The balance of [content], the page's content streams one after another, read as PDF content is tokenized. */
        fun of(content: ByteArray): ContentBalance = Counter(content).count()
    }

    private class Counter(private val bytes: ByteArray) {
        private var at = 0
        private var depth = 0
        private var unopened = 0

        fun count(): ContentBalance {
            while (at < bytes.size) {
                val byte = bytes[at].toInt().toChar()
                when {
                    byte.isPdfSpace() -> at++
                    byte == '%' -> skipComment()
                    byte == '(' -> skipString()
                    byte == '<' -> if (peek(1) == '<') at += 2 else skipHexString()
                    byte == '>' || byte == '[' || byte == ']' || byte == '{' || byte == '}' -> at++
                    byte == '/' -> {
                        at++
                        skipRegular()
                    }
                    else -> operator(readRegular())
                }
            }
            return ContentBalance(unopened, depth)
        }

        private fun operator(token: String) {
            when (token) {
                "q" -> depth++
                "Q" -> if (depth > 0) depth-- else unopened++
                "ID" -> skipInlineImage()
                "" -> at++ // A delimiter out of place: skipped.
            }
        }

        private fun peek(ahead: Int): Char? = bytes.getOrNull(at + ahead)?.toInt()?.toChar()

        private fun skipComment() {
            while (at < bytes.size && bytes[at] != CR && bytes[at] != LF) at++
        }

        /** A literal string, whose parentheses nest unless escaped. */
        private fun skipString() {
            var open = 0
            while (at < bytes.size) {
                when (bytes[at].toInt().toChar()) {
                    '\\' -> at++
                    '(' -> open++
                    ')' -> if (--open == 0) {
                        at++
                        return
                    }
                }
                at++
            }
        }

        private fun skipHexString() {
            while (at < bytes.size && bytes[at].toInt().toChar() != '>') at++
            at++
        }

        private fun skipRegular() {
            while (at < bytes.size && bytes[at].toInt().toChar().isRegular()) at++
        }

        private fun readRegular(): String {
            val start = at
            skipRegular()
            return String(bytes, start, at - start, Charsets.ISO_8859_1)
        }

        /**
         * The data of an inline image, after `ID` and one white-space character, up to `EI` between white space (or the
         * end), as MuPDF finds its end when it does not know the data's length.
         */
        /** Whether `EI` starts here, after white space; what follows decides whether it ends the data. */
        private fun isImageEnd(): Boolean = bytes[at] == E && peek(1) == 'I' && (at == 0 || bytes[at - 1].toInt().toChar().isPdfSpace())

        private fun skipInlineImage() {
            at++
            while (at < bytes.size) {
                if (isImageEnd()) {
                    val after = peek(2)
                    if (after == null || after.isPdfSpace() || !after.isRegular()) {
                        at += 2
                        return
                    }
                }
                at++
            }
        }

        private fun Char.isPdfSpace() = this == ' ' || this == '\n' || this == '\r' || this == '\t' || this == '\u000c' || this == '\u0000'

        private fun Char.isRegular() = !isPdfSpace() && this !in DELIMITERS

        companion object {
            const val DELIMITERS = "()<>[]{}/%"
            const val CR: Byte = 13
            const val LF: Byte = 10
            const val E: Byte = 'E'.code.toByte()
        }
    }
}
