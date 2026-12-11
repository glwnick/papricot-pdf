// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class SearchTest {
    private fun excerpt(paragraph: String, match: String): SearchExcerpt {
        val start = paragraph.indexOf(match)
        return SearchExcerpt.of(paragraph, start, start + match.length).also {
            assertThat(it.text.substring(it.start, it.end)).isEqualTo(match)
        }
    }

    @Test
    fun aQueryHasSomethingToLookForAndAnEnd() {
        assertThrows(IllegalArgumentException::class.java) { SearchQuery(" ") }
        assertThrows(IllegalArgumentException::class.java) { SearchQuery("x".repeat(SearchQuery.MAX_LENGTH + 1)) }
    }

    @Test
    fun aShortParagraphIsItsOwnExcerpt() {
        assertThat(excerpt("The cat sat.", "cat").text).isEqualTo("The cat sat.")
        assertThat(excerpt("cat", "cat").text).isEqualTo("cat")
    }

    @Test
    fun aLongOneIsCutBetweenWords() {
        val words = List(60) { "word$it" }.joinToString(" ")
        val excerpt = excerpt(words, "word30")
        assertThat(excerpt.text).startsWith("…word")
        assertThat(excerpt.text).endsWith("…")
        assertThat(words).contains(excerpt.text.removeSurrounding("…"))
        assertThat(excerpt.text.length).isLessThan(160)
        assertThat(excerpt.start).isAtMost(42)
        assertThat(words.substringAfter(excerpt.text.removeSurrounding("…"))).startsWith(" ")
    }

    @Test
    fun whatIsFartherAwayThanItsContextMakesNoDifference() {
        for (space in listOf(" ", "")) {
            val text = List(60) { "word$it" }.joinToString(space)
            val start = text.indexOf("word30")
            val from = start - SearchExcerpt.CONTEXT
            val part = text.substring(from, start + 6 + SearchExcerpt.CONTEXT)
            assertThat(SearchExcerpt.of(part, start - from, start - from + 6)).isEqualTo(SearchExcerpt.of(text, start, start + 6))
        }
    }

    @Test
    fun textWithoutSpacesIsCutBetweenCharacters() {
        val text = "𠀀".repeat(100) + "x" + "𠀀".repeat(100)
        for (extra in listOf("", "a")) {
            val excerpt = excerpt(extra + text + extra, "x")
            assertThat(excerpt.text.removeSurrounding("…").replace("𠀀", "").replace("a", "")).isEqualTo("x")
        }
    }

    @Test
    fun anExcerptHasItsMatchInside() {
        assertThrows(IllegalArgumentException::class.java) { SearchExcerpt("cat", 1, 1) }
        assertThrows(IllegalArgumentException::class.java) { SearchExcerpt("cat", 0, 4) }
        assertThrows(IllegalArgumentException::class.java) { SearchExcerpt("cat", -1, 2) }
    }
}
