// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import org.junit.Test
import java.text.Bidi
import kotlin.random.Random

/** Lines as they are written, shown as Android shows them, and read back from where the letters are. */
class ReadingOrderTest {
    private fun shown(written: String): List<LineChar> =
        shownOrder(
            written,
            Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT
        ).mapIndexed { index, from -> letter(written[from], index.toFloat(), index + 1f) }

    /** The index of each character in [written], from left to right. */
    private fun shownOrder(written: String, direction: Int): List<Int> {
        val bidi = Bidi(written, direction)
        val levels = ByteArray(written.length) { bidi.getLevelAt(it).toByte() }
        return Array<Any>(written.length) { it }.also { Bidi.reorderVisually(levels, 0, it, 0, it.size) }.map { it as Int }
    }

    private fun letter(char: Char, from: Float, to: Float) = LineChar(char.code, Quad.of(Rect(from, 0f, to, 1f)))

    private fun read(line: List<LineChar>) = ReadingOrder.of(line, dirX = 1f, dirY = 0f)

    private fun List<LineChar>.text() = joinToString("") { it.code.toChar().toString() }

    @Test
    fun linesReadAsTheyWereWritten() {
        val lines = listOf(
            "שלום עולם",
            "בשנת 1948 קמה המדינה",
            "המחיר הוא 3.50 שקלים, או 12,000 בשנה.",
            "אני קורא PDF files במחשב",
            "גרסה 2 של Papricot יצאה",
            "السلام عليكم ورحمة الله",
            "קניתי לחם (טרי) בשוק",
            "The word שלום means peace",
            "He said שלום עולם to me 3 times",
        )
        for (line in lines) {
            assertWithMessage("drawn from left to right").that(read(shown(line)).text()).isEqualTo(line)
            assertWithMessage("drawn in any order").that(read(shown(line).shuffled(Random(1))).text()).isEqualTo(line)
        }
    }

    @Test
    fun bracketsThatAreGivenByTheirShapeReadAsWritten() {
        val shown = shown("קניתי לחם (טרי) בשוק").map { char ->
            LineChar(
                when (char.code.toChar()) { '(' -> ')'.code
                    ')' -> '('.code
                    else -> char.code },
                char.quad
            )
        }
        assertWithMessage("shapes").that(read(shown).text()).isEqualTo("קניתי לחם (טרי) בשוק")
    }

    @Test
    fun bracketsOfTurnedLinesReadAsWritten() {
        val written = "קניתי לחם (טרי) בשוק"
        val other = mapOf('(' to ')', ')' to '(')
        for ((dirX, dirY) in listOf(0f to 1f, 0f to -1f, -1f to 0f)) {
            fun turned(point: Point) = Point(point.x * dirX - point.y * dirY, point.x * dirY + point.y * dirX)
            val line = shown(written).map { char ->
                val quad = char.quad.run { Quad(turned(upperLeft), turned(upperRight), turned(lowerLeft), turned(lowerRight)) }
                val code = char.code.toChar()
                LineChar((other[code] ?: code).code, quad)
            }
            assertWithMessage("toward $dirX, $dirY").that(ReadingOrder.of(line, dirX, dirY).text()).isEqualTo(written)
        }
    }

    @Test
    fun linesWithoutLettersFromRightToLeftStayAsTheyAre() {
        val line = shown("Only English").shuffled(Random(SEED))
        assertWithMessage("order").that(read(line)).isEqualTo(line)
    }

    /** Any line reads back as one that is shown the same. */
    @Test
    fun linesAreShownAsTheyWere() {
        val random = Random(SEED)
        for (letters in listOf("אבג  abc12,.-", "سلم  abc12,.-", "אב  12,.-%", "سل  12,.-%")) {
            repeat(LINES) {
                val written = String(CharArray(random.nextInt(1, 14)) { letters.random(random) })
                for (direction in listOf(Bidi.DIRECTION_LEFT_TO_RIGHT, Bidi.DIRECTION_RIGHT_TO_LEFT)) {
                    val shown = shownOrder(written, direction).map { written[it] }
                    val order = WrittenOrder(shown.map { it.code }).indices(direction == Bidi.DIRECTION_RIGHT_TO_LEFT)
                    val read = String(CharArray(shown.size) { shown[order[it]] })
                    assertWithMessage("\"$written\" read as \"$read\", direction $direction")
                        .that(shownOrder(read, direction).map { read[it] }).isEqualTo(shown)
                }
            }
        }
    }

    @Test
    fun lettersFromRightToLeftStartAtTheRight() {
        val read = read(shown("שלום 12"))
        assertWithMessage("starts").that(read.map { it.quad.upperLeft.x }).containsExactly(7f, 6f, 5f, 4f, 3f, 0f, 1f).inOrder()
        assertWithMessage("ends").that(read.map { it.quad.upperRight.x }).containsExactly(6f, 5f, 4f, 3f, 2f, 1f, 2f).inOrder()
    }

    /** Lamed with a vowel point over it, drawn before it and after it, and a ligature of two letters. */
    @Test
    fun partsOfALetterStayWithIt() {
        val alef = letter('א', 4f, 5f)
        val lamed = letter('ל', 3f, 4f)
        val point = letter('ָ', 3.5f, 3.5f)
        val last = letter('ם', 2f, 3f)
        for (line in listOf(listOf(last, point, lamed, alef), listOf(alef, lamed, point, last))) {
            assertWithMessage("point").that(read(line).text()).isEqualTo("אלָם")
        }
        val lamAlef = listOf(letter('س', 2f, 3f), letter('ل', 1f, 2f), letter('ا', 2f, 2f), letter('م', 0f, 1f))
        assertWithMessage("ligature").that(read(lamAlef).text()).isEqualTo("سلام")
    }

    private companion object {
        const val SEED = 7
        const val LINES = 5_000
    }
}
