// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import java.lang.Character.UnicodeScript

/**
 * Finds what was redacted in titles, which often repeat it (docs/adr/0080-redaction.md): each of [pieces], text that was under
 * marks, and the words of short ones, as a title may have a name the other way round.
 */
class RedactedWords(pieces: List<String>) {
    private val pattern: Regex? = pieces.map { trimmed(joined(it)) }.filter { it.length >= SHORTEST || it.any(::isWrittenTogether) }
        .flatMap { piece -> wordsOf(piece) + piece }
        .distinct()
        // The longest first, as a whole name is one thing left out, not two.
        .sortedByDescending { it.length }
        .takeIf { it.isNotEmpty() }
        ?.joinToString("|", transform = ::patternOf)
        ?.let { Regex(it, RegexOption.IGNORE_CASE) }

    /** [text] with [LEFT_OUT] for all that was redacted; null if it has none of it. */
    fun leftOutOf(text: String): String? = pattern?.takeIf { it.containsMatchIn(text) }?.replace(text, LEFT_OUT)

    /** [piece] without the spaces of letters set apart from each other, which read as words of one letter. */
    private fun joined(piece: String): String {
        val words = piece.split(SPACE)
        return if (words.size >= SHORTEST && words.all { it.length == 1 }) words.joinToString("") else piece
    }

    private fun trimmed(piece: String) = piece.trim { !it.isLetterOrDigit() }

    /** The words that may stand for the whole of a short [piece]: names and numbers, not "the" and "with". */
    private fun wordsOf(piece: String): List<String> {
        val words = piece.split(SPACE)
        if (words.size !in 2..MOST_WORDS) return emptyList()
        return words.map(::trimmed).filter { it.length > SHORTEST && !it.first().isLowerCase() }
    }

    private fun patternOf(piece: String): String {
        val words = piece.split(SPACE).joinToString("\\s+") { Regex.escape(it) }
        val before = if (isWrittenTogether(piece.first())) "" else "(?<![\\p{L}\\p{N}])"
        val after = if (isWrittenTogether(piece.last())) "" else "(?![\\p{L}\\p{N}])"
        return before + words + after
    }

    /** Whether [char] is of a script that puts no spaces between words. */
    private fun isWrittenTogether(char: Char): Boolean = !char.isSurrogate() && UnicodeScript.of(char.code) in TOGETHER

    companion object {
        const val LEFT_OUT: String = "…"

        /** Anything shorter may be in any title. */
        private const val SHORTEST = 3
        private const val MOST_WORDS = 3
        private val SPACE = Regex("\\s+")
        private val TOGETHER = setOf(
            UnicodeScript.HAN,
            UnicodeScript.HIRAGANA,
            UnicodeScript.KATAKANA,
            UnicodeScript.THAI,
            UnicodeScript.LAO,
            UnicodeScript.KHMER,
            UnicodeScript.MYANMAR,
        )
    }
}
