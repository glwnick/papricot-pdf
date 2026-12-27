// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

/**
 * What is looked for by its shape, to be marked for redaction (docs/adr/0080-redaction.md).
 * They find rather too much than too little, as the reader looks through it all before anything is marked.
 */
internal enum class RedactionPattern(private val inLines: (String) -> List<IntRange>) {
    Email({ text -> EMAIL.findAll(text).map { it.range }.toList() }),
    Phone(PhoneNumbers::find),
    Card(CardNumbers::find),
    ;

    /** Where it is in [text], in order; a card number, or a phone number with its plus, also where it goes on in the next line. */
    fun find(text: String): List<IntRange> {
        val inLines = inLines(text)
        if (this == Email || LINE_END !in text) return inLines
        // Only what is surely one number: those below each other in a table are not.
        val wrapped = inLines(text.replace(LINE_END, ' ')).filter { found ->
            text.substring(found).count { it == LINE_END } == 1 && (this == Card || goesOn(text, found))
        }
        val single = inLines.filter { one -> wrapped.none { it.first <= one.last && one.first <= it.last } }
        return (single + wrapped).sortedBy { it.first }
    }

    /**
     * Whether the phone number [found] in [text] is one, not a whole number and what the next line begins with: that has a
     * word after it, as a date or an address does.
     */
    private fun goesOn(text: String, found: IntRange): Boolean {
        val isWhole = text.substring(found).substringBefore(LINE_END).count { it.isDigit() } >= WHOLE_NUMBER
        val hasWordAfter = text.getOrNull(found.last + 1) == ' ' && text.getOrNull(found.last + 2)?.isLetter() == true
        return text[found.first] == '+' && !(isWhole && hasWordAfter)
    }

    private companion object {
        const val LINE_END = '\n'

        /** What most numbers with their country's code have, or more. */
        const val WHOLE_NUMBER = 11
    }
}

/** Bounded in every part, so a text of a million letters without a space takes no longer than others. */
private val EMAIL = Regex("""[\p{L}\p{N}._%+'-]{1,64}+@[\p{L}\p{N}-]{1,63}+(?:\.[\p{L}\p{N}-]{1,63}+){1,8}""")

/** The numbers of payment cards: 13 to 19 digits, in groups or not, whose last one is right for the others. */
private object CardNumbers {
    private const val FEWEST = 13
    private const val MOST = 19
    private const val BASE = 10

    /** What cards begin with: those of banks, travel and shops. */
    private val FIRST = 2..6
    private const val SEPARATORS = " -\u00A0\u2010\u2011\u2012\u2013"

    fun find(text: String): List<IntRange> = buildList {
        val groups = DIGITS.findAll(text).map { it.range }.toList()
        var index = 0
        while (index < groups.size) {
            val last = lastGroup(text, groups, index)
            if (last != null) add(groups[index].first..groups[last].last)
            index = (last ?: index) + 1
        }
    }

    /** The last group of the longest card number that starts with group [first]; null if none does. */
    private fun lastGroup(text: String, groups: List<IntRange>, first: Int): Int? {
        var found: Int? = null
        var digits = ""
        var index = first
        while (index < groups.size && (index == first || isJoined(text, groups[index - 1], groups[index]))) {
            digits += text.substring(groups[index])
            if (digits.length > MOST) return found
            if (digits.length >= FEWEST && isCard(digits)) found = index
            index++
        }
        return found
    }

    private fun isJoined(text: String, one: IntRange, next: IntRange) = next.first - one.last == 2 && text[one.last + 1] in SEPARATORS

    private fun isCard(digits: String): Boolean {
        val values = digits.map { Character.digit(it, BASE) }
        // Every second one from the end counts twice (ISO/IEC 7812-1).
        val sum = values.asReversed().withIndex().sumOf { (place, value) ->
            if (place % 2 == 0) value else (value * 2).let { it / BASE + it % BASE }
        }
        return values.first() in FIRST && sum % BASE == 0
    }
}

/** Phone numbers as people write them, of any country: 7 to 15 digits, in groups or not, but not dates, amounts and the like. */
private object PhoneNumbers {
    private val DIGIT_COUNT = 7..15

    /** Without anything between them or a plus, fewer digits are more often a count or a reference. */
    private const val FEWEST_UNBROKEN = 9
    private const val MOST_BETWEEN = 3
    private const val BETWEEN = " .-/()\u00A0\u2010\u2011\u2012\u2013"

    /** With the year last or first. */
    private val DATES = listOf(
        Regex("""(?<!\p{Nd})\p{Nd}{1,2}([./-])\p{Nd}{1,2}\1\p{Nd}{2,4}(?!\p{Nd})"""),
        Regex("""(?<!\p{Nd})\p{Nd}{4}([./-])\p{Nd}{1,2}\1\p{Nd}{1,2}(?!\p{Nd})"""),
    )
    private val NO_PHONE = listOf(
        // Amounts, in one of the ways to group thousands.
        Regex("""\p{Nd}{1,3}(?:\.\p{Nd}{3})+"""),
        Regex("""\p{Nd}{1,2}(?:[ \u00A0]\p{Nd}{3})+"""),
        // Addresses of computers, and spans of years.
        Regex("""\p{Nd}{1,3}(?:\.\p{Nd}{1,3}){3}"""),
        Regex("""(?:19|20)\p{Nd}{2} ?[-\u2013] ?(?:19|20)\p{Nd}{2}"""),
    )

    fun find(text: String): List<IntRange> {
        val dates = DATES.flatMap { date -> date.findAll(text).map { it.range } }
        val cards = CardNumbers.find(text)
        var from = 0
        return buildList {
            for (taken in (dates + cards).sortedBy { it.first } + listOf(text.length..text.length)) {
                if (taken.first > from) for (run in runsIn(text, from until taken.first)) addAll(phonesIn(text, run))
                from = maxOf(from, taken.last + 1)
            }
        }
    }

    /** The pieces of [part] of [text] made of digits and what stands between those of a phone number. */
    private fun runsIn(text: String, part: IntRange): List<IntRange> = buildList {
        var start = -1
        var last = -1
        for (index in part) {
            val char = text[index]
            when {
                char.isDigit() -> {
                    if (start < 0) start = index
                    last = index
                }
                start < 0 -> Unit
                char !in BETWEEN || index - last > MOST_BETWEEN -> {
                    add(start..last)
                    start = -1
                }
            }
        }
        if (start >= 0) add(start..last)
    }

    private fun phonesIn(text: String, run: IntRange): List<IntRange> {
        val digits = text.substring(run).count { it.isDigit() }
        val numbers = if (digits > DIGIT_COUNT.last) numbersIn(text, run) else listOf(run)
        return numbers.filter { isPhone(text, it) }.map { withPrefix(text, it) }
    }

    /** The numbers of a [run] too long for one: each starts at a group that begins with a zero, as national numbers do. */
    private fun numbersIn(text: String, run: IntRange): List<IntRange> = buildList {
        var start = run.first
        var last = start
        var digits = 0
        for (index in run) {
            if (!text[index].isDigit()) continue
            if (digits >= DIGIT_COUNT.first && text[index] == '0' && !text[index - 1].isDigit()) {
                add(start..last)
                start = index
                digits = 0
            }
            digits++
            last = index
        }
        add(start..last)
    }

    private fun isPhone(text: String, run: IntRange): Boolean {
        val digits = run.count { text[it].isDigit() }
        val before = text.getOrNull(run.first - 1)
        val after = text.getOrNull(run.last + 1)
        val written = text.substring(run)
        return when {
            digits !in DIGIT_COUNT -> false
            // Part of a word, or of a number with a comma.
            before?.isLetter() == true || after?.isLetter() == true -> false
            before == ',' && text.getOrNull(run.first - 2)?.isDigit() == true -> false
            after == ',' && text.getOrNull(run.last + 2)?.isDigit() == true -> false
            before == '+' -> true
            written.length == digits -> digits >= FEWEST_UNBROKEN
            else -> NO_PHONE.none { it.matches(written) }
        }
    }

    /** [run] with the plus or the bracket it starts with. */
    private fun withPrefix(text: String, run: IntRange): IntRange {
        var first = run.first
        while (first > 0 && text[first - 1] in "+(") first--
        return first..run.last
    }
}

private val DIGITS = Regex("""\p{Nd}+""")
