// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Dates as a form's date field writes them (docs/adr/0051-choices-and-dates.md): in the pattern of its script's
 * `AFDate_FormatEx`, Acrobat's `util.printd` language, which the field's own scripts and other readers parse back. Month and
 * day names are English, as those scripts know no others.
 *
 * `d`, `dd` (day), `ddd`, `dddd` (weekday), `m`, `mm`, `mmm`, `mmmm` (month), `yy`, `yyyy` (year), `H`, `HH`, `h`, `hh`
 * (hour, 24 or 12), `M`, `MM` (minute), `s`, `ss` (second), `t`, `tt` (a or am); a backslash takes the next character as
 * it is, and any other character stands for itself.
 */
internal object FieldDates {
    /** [date] in [pattern]. */
    fun format(date: LocalDateTime, pattern: String): String = buildString {
        for (token in tokensOf(pattern)) {
            when (token) {
                is Token.Text -> append(token.text)
                is Token.Part -> append(partOf(date, token))
            }
        }
    }

    /** The date (and time) [text] says in [pattern]; null for text not in it, or a date that does not exist. */
    fun parse(text: String, pattern: String): LocalDateTime? {
        val reader = Reader(text.trim())
        val parts = Parts()
        for (token in tokensOf(pattern)) {
            val read = when (token) {
                is Token.Text -> reader.skip(token.text)
                is Token.Part -> parts.read(token, reader)
            }
            if (!read) return null
        }
        return if (reader.atEnd) parts.date() else null
    }

    private fun partOf(date: LocalDateTime, part: Token.Part): String = when (part.letter) {
        'd' -> if (part.count <= 2) numberOf(date.dayOfMonth, part.count) else nameOf(DAYS[date.dayOfWeek.ordinal], part.count)
        'm' -> if (part.count <= 2) numberOf(date.monthValue, part.count) else nameOf(MONTHS[date.monthValue - 1], part.count)
        'y' -> if (part.count == 2) twoDigits(date.year % CENTURY) else "${date.year}".padStart(FULL_YEAR, '0')
        't' -> (if (date.hour < HALF_DAY) "am" else "pm").take(part.count)
        else -> numberOf(timeOf(date, part.letter), part.count)
    }

    /** The hour (`H` on the 24-hour clock, `h` on the 12-hour one), the minute (`M`) or the second (`s`) of [date]. */
    private fun timeOf(date: LocalDateTime, letter: Char): Int = when (letter) {
        'H' -> date.hour
        'h' -> (date.hour + HALF_DAY - 1) % HALF_DAY + 1
        'M' -> date.minute
        else -> date.second
    }

    /** [value] in one digit or more ([count] 1), or at least two. */
    private fun numberOf(value: Int, count: Int): String = if (count == 1) "$value" else twoDigits(value)

    /** [name] in short ([count] 3) or whole. */
    private fun nameOf(name: String, count: Int): String = if (count == SHORT_NAME) name.take(SHORT_NAME) else name

    private fun twoDigits(value: Int): String = "$value".padStart(2, '0')

    /** The parts of [pattern]: runs of a letter as long as its longest form, at most; the rest as text. */
    private fun tokensOf(pattern: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val text = StringBuilder()
        var at = 0
        while (at < pattern.length) {
            val char = pattern[at]
            val run = runAt(pattern, at)
            when {
                char == '\\' && at + 1 < pattern.length -> text.append(pattern[at + 1])
                run == 0 -> text.append(char)
                else -> {
                    if (text.isNotEmpty()) tokens += Token.Text(text.toString()).also { text.clear() }
                    tokens += Token.Part(char, run)
                }
            }
            at += if (char == '\\') 2 else run.coerceAtLeast(1)
        }
        if (text.isNotEmpty()) tokens += Token.Text(text.toString())
        return tokens
    }

    /**
     * How many characters from [at] in [pattern] are one part: a run of one letter as long as its longest form, at most;
     * 0 for text. A year is written in two or four digits, so a single y is text, and three are two and one.
     */
    private fun runAt(pattern: String, at: Int): Int {
        val char = pattern[at]
        val longest = LONGEST[char] ?: return 0
        var run = 1
        while (run < longest && at + run < pattern.length && pattern[at + run] == char) run++
        return when {
            char != 'y' || run == FULL_YEAR -> run
            run >= 2 -> 2
            else -> 0
        }
    }

    private sealed interface Token {
        data class Text(val text: String) : Token

        data class Part(val letter: Char, val count: Int) : Token
    }

    /** What is read of a date so far. */
    private class Parts {
        var day = 1
        var month = 1
        var year = -1
        var hour = 0
        var minute = 0
        var second = 0
        var afternoon: Boolean? = null
        var twelveHours = false

        fun read(part: Token.Part, reader: Reader): Boolean = when (part.letter) {
            'd' -> if (part.count <= 2) stored(reader.number(2)) { day = it } else reader.letters()
            'm' -> stored(if (part.count <= 2) reader.number(2) else reader.month()) { month = it }
            'y' -> readYear(part, reader)
            't' -> stored(reader.halfOfDay()) { afternoon = it }
            else -> stored(reader.number(2)) { setTime(part.letter, it) }
        }

        private fun setTime(letter: Char, value: Int) {
            when (letter) {
                'H' -> hour = value
                'h' -> {
                    hour = value
                    twelveHours = true
                }
                'M' -> minute = value
                else -> second = value
            }
        }

        /** Whether a [value] was read, given to [set] if so. */
        private inline fun <T : Any> stored(value: T?, set: (T) -> Unit): Boolean = value?.let(set) != null

        private fun readYear(part: Token.Part, reader: Reader): Boolean {
            val read = reader.number(part.count) ?: return false
            // Two digits are this century's below 50, the last's from 50, as Acrobat's scripts read them.
            year = if (part.count == 2 && read < CENTURY) read + if (read < PIVOT) TWENTIES else NINETEENS else read
            return true
        }

        fun date(): LocalDateTime? {
            if (year < 0) return null
            val clockHour = when {
                !twelveHours && afternoon == null -> hour
                hour !in 1..HALF_DAY -> return null
                else -> hour % HALF_DAY + if (afternoon == true) HALF_DAY else 0
            }
            return try {
                LocalDateTime.of(LocalDate.of(year, month, day), LocalTime.of(clockHour, minute, second))
            } catch (expected: DateTimeException) {
                null
            }
        }
    }

    /** Reads [text] from the start. */
    private class Reader(private val text: String) {
        private var at = 0
        val atEnd: Boolean get() = at == text.length

        /** Skips [expected], spaces in it matching any run of spaces; false if the text has something else. */
        fun skip(expected: String): Boolean {
            for (char in expected) {
                if (char.isWhitespace()) {
                    while (at < text.length && text[at].isWhitespace()) at++
                } else if (at < text.length && text[at].equals(char, ignoreCase = true)) {
                    at++
                } else {
                    return false
                }
            }
            return true
        }

        /** A number of one to [digits] digits. */
        fun number(digits: Int): Int? {
            val start = at
            while (at < text.length && at - start < digits && text[at] in '0'..'9') at++
            return if (at == start) null else text.substring(start, at).toInt()
        }

        /** A word, read and skipped. */
        fun letters(): Boolean {
            val start = at
            while (at < text.length && text[at].isLetter()) at++
            return at > start
        }

        /** A month by its English name, whole or its first three letters: 1 to 12. */
        fun month(): Int? {
            val start = at
            if (!letters()) return null
            val word = text.substring(start, at).lowercase()
            val index = MONTHS.indexOfFirst { name ->
                val month = name.lowercase()
                month == word || (word.length == SHORT_NAME && month.startsWith(word))
            }
            return if (index < 0) null else index + 1
        }

        /** Whether the text says afternoon: `p` or `pm`, else morning by `a` or `am`. */
        fun halfOfDay(): Boolean? {
            val start = at
            if (!letters()) return null
            return when (text.substring(start, at).lowercase()) {
                "a", "am" -> false
                "p", "pm" -> true
                else -> null
            }
        }
    }

    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
    )
    private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    /** The longest run of each letter that is one part. */
    private val LONGEST = mapOf('d' to 4, 'm' to 4, 'y' to 4, 'H' to 2, 'h' to 2, 'M' to 2, 's' to 2, 't' to 2)
    private const val SHORT_NAME = 3
    private const val FULL_YEAR = 4
    private const val CENTURY = 100
    private const val PIVOT = 50
    private const val TWENTIES = 2000
    private const val NINETEENS = 1900
    private const val HALF_DAY = 12
}
