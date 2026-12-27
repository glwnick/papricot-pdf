// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextLayout
import eu.gn33.papricot.feature.viewer.wordsUnder
import org.junit.Test

/** Pages of letters 10 points wide and lines 12 points high, unless said otherwise. */
class PageTextTest {
    private val builder = TextLayout.Builder()

    private fun line(text: String, x: Float, y: Float, rightToLeft: Boolean = false) {
        text.forEachIndexed { index, char ->
            val left = if (rightToLeft) x - (index + 1) * 10 else x + index * 10
            val quad = Quad.of(Rect(left, y, left + 10, y + 12))
            builder.append(char.code, if (rightToLeft) quad.reversed() else quad)
        }
        builder.endLine()
    }

    private fun page() = PageText(builder.build())

    private fun PageText.at(x: Float, y: Float) = offsetAt(Point(x, y)).let { text.substring(0, it) + "|" + text.substring(it) }

    private fun PageText.word(x: Float, y: Float, reach: Float = 3f) = wordAt(Point(x, y), reach)?.let { text.substring(it) }

    @Test
    fun passagesAreTheBlocksInReadingOrder() {
        line("left one", 100f, 100f)
        line("left two", 100f, 114f)
        line("right one", 240f, 100f)
        line("right two", 240f, 114f)
        val passages = page().passages()
        assertThat(passages.map { it.text }).containsExactly("left one left two", "right one right two").inOrder()
        assertThat(passages[0].bounds).isEqualTo(Rect(100f, 100f, 180f, 126f))
        assertThat(passages[1].bounds).isEqualTo(Rect(240f, 100f, 330f, 126f))
    }

    @Test
    fun aPassageJoinsAWordDividedBetweenLines() {
        line("a hyphen-", 100f, 100f)
        line("ated word, a soft hyph\u00AD", 100f, 114f)
        line("en and a Well-", 100f, 128f)
        line("Known name \uFFFDhere", 100f, 142f)
        val passage = page().passages().single()
        assertThat(passage.text).isEqualTo("a hyphenated word, a soft hyphen and a Well- Known name here")
    }

    @Test
    fun aPassageKnowsWhereItsTextIsOnThePage() {
        line("x", 100f, 50f)
        line("one hyph-", 100f, 100f)
        line("en end", 100f, 114f)
        val page = page()
        val passage = page.passages().last()
        assertThat(page.text.substring(passage.start, passage.end)).isEqualTo("one hyph-\nen end")
        val word = passage.text.indexOf("hyphen")
        assertThat(page.text.substring(passage.pageOffset(word), passage.pageOffset(word + "hyphen".length))).isEqualTo("hyph-\nen")
        assertThat(passage.indexOf(page.text.indexOf("end"))).isEqualTo(passage.text.indexOf("end"))
        // The hyphen that was left out stands at the place after it.
        assertThat(passage.indexOf(page.text.indexOf("-"))).isEqualTo(passage.text.indexOf("en end"))
        assertThat(passage.indexOf(passage.end)).isEqualTo(passage.text.length)
    }

    @Test
    fun theWordsUnderAMarkAreReadOut() {
        line("Call Dana Reed", 100f, 100f)
        line("tomorrow", 100f, 114f)
        val page = page()
        // From the middle of a letter on: only letters whose middle is under it.
        assertThat(page.wordsUnder(listOf(Rect(146f, 100f, 190f, 112f)))).isEqualTo("Dana")
        assertThat(page.wordsUnder(listOf(Rect(200f, 100f, 240f, 112f), Rect(100f, 114f, 180f, 126f)))).isEqualTo("Reed tomorrow")
        assertThat(page.wordsUnder(listOf(Rect(400f, 100f, 440f, 112f)))).isEmpty()
        assertThat(PageText(TextLayout.Builder().build()).wordsUnder(listOf(Rect(0f, 0f, 9f, 9f)))).isEmpty()
    }

    @Test
    fun keysStepByLetterWordAndLine() {
        line("one, two", 100f, 100f)
        line("three", 100f, 114f)
        val page = page()
        fun PageText.steps(from: Int, step: TextStep, forward: Boolean) =
            generateSequence(from) { step(it, step, forward) }.drop(1).map { text.substring(0, it) + "|" + text.substring(it) }.toList()
        assertThat(page.steps(0, TextStep.Word, forward = true)).containsExactly("one|, two\nthree", "one, two|\nthree", "one, two\nthree|")
            .inOrder()
        assertThat(page.steps(page.text.length, TextStep.Word, forward = false))
            .containsExactly("one, two\n|three", "one, |two\nthree", "|one, two\nthree").inOrder()
        assertThat(page.step(2, TextStep.Letter, forward = true)).isEqualTo(3)
        assertThat(page.step(0, TextStep.Letter, forward = false)).isNull()
        // Down to the same place in the next line, and up again.
        assertThat(page.step(2, TextStep.Line, forward = true)).isEqualTo(page.text.indexOf("three") + 2)
        assertThat(page.step(page.text.indexOf("three") + 4, TextStep.Line, forward = false)).isEqualTo(4)
        assertThat(page.step(2, TextStep.Line, forward = false)).isNull()
    }

    @Test
    fun aPointMeansTheNearestEndOfALetter() {
        line("some words", 100f, 100f)
        val page = page()
        assertThat(page.at(103f, 105f)).isEqualTo("|some words")
        assertThat(page.at(107f, 105f)).isEqualTo("s|ome words")
        assertThat(page.at(0f, 105f)).isEqualTo("|some words")
        assertThat(page.at(500f, 105f)).isEqualTo("some words|")
        assertThat(page.at(146f, 300f)).isEqualTo("some |words")
    }

    @Test
    fun besideAShortLineIsItsEnd() {
        line("a line as long as it gets", 100f, 100f)
        line("short", 100f, 114f)
        line("and again a long line here", 100f, 128f)
        assertThat(page().at(330f, 121f)).contains("short|\n")
    }

    @Test
    fun betweenColumnsIsTheNearerOne() {
        line("left one", 100f, 100f)
        line("left two", 100f, 114f)
        line("right one", 240f, 100f)
        line("right two", 240f, 114f)
        val page = page()
        assertThat(page.at(190f, 120f)).contains("left two|")
        assertThat(page.at(230f, 120f)).contains("|right two")
        assertThat(page.at(190f, 400f)).contains("left two|")
    }

    @Test
    fun aWordIsFoundWithinReach() {
        line("some words, here", 100f, 100f)
        val page = page()
        assertThat(page.word(155f, 105f)).isEqualTo("words")
        assertThat(page.word(199f, 105f)).isEqualTo("words")
        assertThat(page.word(205f, 105f)).isEqualTo(",")
        assertWithMessage("in the space between words").that(page.word(142f, 105f)).isEqualTo("some")
        assertThat(page.word(155f, 114f)).isEqualTo("words")
        assertThat(page.word(155f, 120f)).isNull()
        assertThat(page.word(90f, 105f)).isNull()
        assertThat(PageText(TextLayout.EMPTY).wordAt(Point(1f, 1f), 100f)).isNull()
    }

    @Test
    fun fromRightToLeftTheRightIsTheStart() {
        line("שלום עולם", 300f, 100f, rightToLeft = true)
        val page = page()
        assertThat(page.at(400f, 105f)).isEqualTo("|שלום עולם")
        assertThat(page.at(292f, 105f)).isEqualTo("ש|לום עולם")
        assertThat(page.word(280f, 105f)).isEqualTo("שלום")
        assertThat(page.areas(0, 4).single().bounds).isEqualTo(Rect(260f, 100f, 300f, 112f))
        assertThat(page.edgeAt(0, isEnd = false)).isEqualTo(TextEdge(Point(300f, 100f), Point(300f, 112f), isOnRight = true))
        assertThat(page.edgeAt(4, isEnd = true)).isEqualTo(TextEdge(Point(260f, 100f), Point(260f, 112f), isOnRight = false))
    }

    /** In "אב 12 ג", the number goes to the right, so a part of the line that ends in it is in two pieces. */
    @Test
    fun aPartOfALineInBothDirectionsCanBeInPieces() {
        fun add(char: Char, left: Float, reversed: Boolean) =
            Quad.of(Rect(left, 100f, left + 10, 112f)).let { builder.append(char.code, if (reversed) it.reversed() else it) }
        add('א', 60f, true)
        add('ב', 50f, true)
        add(' ', 40f, true)
        add('1', 20f, false)
        add('2', 30f, false)
        add(' ', 10f, true)
        add('ג', 0f, true)
        builder.endLine()
        val page = page()
        assertThat(page.areas(0, 4).map { it.bounds }.sortedBy { it.left })
            .containsExactly(Rect(20f, 100f, 30f, 112f), Rect(40f, 100f, 70f, 112f)).inOrder()
        assertThat(page.areas(0, 7).single().bounds).isEqualTo(Rect(0f, 100f, 70f, 112f))
    }

    @Test
    fun aVerticalLineStartsAtTheTop() {
        for ((column, text) in listOf("縦書き", "二行目").withIndex()) {
            text.forEachIndexed { index, char ->
                val right = 200f - column * 15
                val top = 100f + index * 10
                val quad = Quad(Point(right, top), Point(right, top + 10), Point(right - 10, top), Point(right - 10, top + 10))
                builder.append(char.code, quad)
            }
            builder.endLine()
        }
        val page = page()
        assertThat(page.at(195f, 90f)).isEqualTo("|縦書き\n二行目")
        assertThat(page.at(195f, 112f)).isEqualTo("縦|書き\n二行目")
        assertThat(page.at(180f, 500f)).isEqualTo("縦書き\n二行目|")
        assertThat(page.areas(1, 5).map { it.bounds })
            .containsExactly(Rect(190f, 110f, 200f, 130f), Rect(175f, 100f, 185f, 110f)).inOrder()
    }

    /** Marks are drawn along an area's lower edge (docs/adr/0039-text-markup.md), which must be where its letters stand. */
    @Test
    fun anAreaHasItsEdgesWhereItsLettersHaveThem() {
        line("left", 100f, 100f)
        line("שלום", 300f, 120f, rightToLeft = true)
        // A vertical line whose letters have their lower edges on the right, as the engine gives them.
        "縦書き".forEachIndexed { index, char ->
            val top = 200f + index * 10
            builder.append(char.code, Quad(Point(190f, top), Point(190f, top + 10), Point(200f, top), Point(200f, top + 10)))
        }
        builder.endLine()
        val page = page()
        assertThat(page.areas(0, 4).single()).isEqualTo(Quad.of(Rect(100f, 100f, 140f, 112f)))
        assertThat(page.areas(5, 9).single()).isEqualTo(Quad.of(Rect(260f, 120f, 300f, 132f)).reversed())
        assertThat(page.areas(10, 13).single())
            .isEqualTo(Quad(Point(190f, 200f), Point(190f, 230f), Point(200f, 200f), Point(200f, 230f)))
    }

    @Test
    fun aPartOverLinesHasAnAreaForEach() {
        line("first line", 100f, 100f)
        line("second", 100f, 114f)
        val page = page()
        assertThat(
            page.areas(6, 14).map { it.bounds }
        ).containsExactly(Rect(160f, 100f, 200f, 112f), Rect(100f, 114f, 130f, 126f)).inOrder()
        assertWithMessage("the end of a line alone").that(page.areas(10, 11)).isEmpty()
        assertWithMessage("from the end of a line").that(page.edgeAt(10, isEnd = false)?.bottom).isEqualTo(Point(100f, 126f))
        assertWithMessage("to the start of a line").that(page.edgeAt(11, isEnd = true)?.bottom).isEqualTo(Point(200f, 112f))
        assertThat(PageText(TextLayout.EMPTY).edgeAt(0, isEnd = false)).isNull()
    }

    /** A ligature is one shape, whose first letter has all of its width. */
    @Test
    fun aLigatureIsNeverDivided() {
        builder.append('o'.code, Quad.of(Rect(100f, 200f, 110f, 212f)))
        val ligature = Quad.of(Rect(110f, 200f, 130f, 212f))
        builder.append('f'.code, ligature)
        builder.append('f'.code, ligature.end)
        builder.append('i'.code, ligature.end)
        builder.append('s'.code, Quad.of(Rect(130f, 200f, 140f, 212f)))
        val page = page()
        assertThat(page.at(128f, 205f)).isEqualTo("offi|s")
        assertThat(page.at(131f, 205f)).isEqualTo("offi|s")
        assertThat(page.at(112f, 205f)).isEqualTo("o|ffis")
        assertThat(page.at(139f, 205f)).isEqualTo("offis|")
    }

    @Test
    fun aLetterWithItsAccentIsNeverDivided() {
        val letter = Quad.of(Rect(0f, 0f, 10f, 12f))
        builder.append('e'.code, letter)
        builder.append(0x301, letter.end)
        builder.append(0x1F600, Quad.of(Rect(10f, 0f, 20f, 12f)))
        val page = page()
        assertThat(page.offsetAt(Point(9f, 5f))).isEqualTo(2)
        assertThat(page.offsetAt(Point(19f, 5f))).isEqualTo(4)
    }
}
