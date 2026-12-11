// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.feature.viewer.canvas.PagePoint
import org.junit.Test

class OutlineTest {
    private fun item(title: String, page: Int, y: Float? = null, vararg children: OutlineItem) =
        OutlineItem(title, LinkTarget.Page(PageIndex(page), y?.let { Point(0f, it) }), children.toList())

    private val book = Outline.of(
        listOf(
            item("1", 2, null, item("1.1", 2, 300f), item("1.2", 4, null, item("1.2.1", 4))),
            OutlineItem("Part two", null, listOf(item("2", 10))),
            OutlineItem("Website", LinkTarget.External("https://example.org")),
        ),
    )

    private fun titles(entries: Sequence<OutlineEntry>) = entries.map { it.title }.toList()

    private fun sectionAt(page: Int, y: Float = 0f) = book.sectionAt(PagePoint(page, y))?.title

    @Test
    fun entriesAreInOrderWithTheirNesting() {
        assertThat(book.entries.map { it.title }).containsExactly("1", "1.1", "1.2", "1.2.1", "Part two", "2", "Website").inOrder()
        assertThat(book.entries.map { it.depth }).containsExactly(0, 1, 1, 2, 0, 1, 0).inOrder()
        assertThat(book.entries.map { it.end }).containsExactly(4, 2, 4, 4, 6, 6, 7).inOrder()
        assertThat(book.entries.filter { it.hasChildren }.map { it.title }).containsExactly("1", "1.2", "Part two")
        assertThat(titles(book.above(book.entries[3]))).containsExactly("1.2", "1").inOrder()
        assertThat(book.isNested).isTrue()
        assertThat(Outline.of(listOf(item("a", 0), item("b", 1))).isNested).isFalse()
    }

    @Test
    fun onlyWhatIsInOpenEntriesShows() {
        assertThat(book.shown(emptySet()).map { it.title }).containsExactly("1", "Part two", "Website").inOrder()
        assertThat(book.shown(setOf(0)).map { it.title }).containsExactly("1", "1.1", "1.2", "Part two", "Website").inOrder()
        // Open, but inside one that is not.
        assertThat(book.shown(setOf(2)).map { it.title }).containsExactly("1", "Part two", "Website").inOrder()
    }

    @Test
    fun theSectionIsTheLastThatStartsAtOrBeforeThePlace() {
        assertThat(sectionAt(0)).isNull()
        assertThat(sectionAt(2)).isEqualTo("1")
        assertThat(sectionAt(2, 299f)).isEqualTo("1")
        assertThat(sectionAt(2, 300f)).isEqualTo("1.1")
        assertThat(sectionAt(3)).isEqualTo("1.1")
        // Of sections that start together, the innermost.
        assertThat(sectionAt(4)).isEqualTo("1.2.1")
        assertThat(sectionAt(99)).isEqualTo("2")
    }

    @Test
    fun ofSectionsThatStartTogetherTheChosenOneCounts() {
        assertThat(book.sectionAt(PagePoint(4, 0f), chosen = 2)?.title).isEqualTo("1.2")
        // Until the reader moves on.
        assertThat(book.sectionAt(PagePoint(4, 10f), chosen = 2)?.title).isEqualTo("1.2.1")
        assertThat(book.sectionAt(PagePoint(2, 0f), chosen = 2)?.title).isEqualTo("1")
        // One that leads to no page.
        assertThat(book.sectionAt(PagePoint(4, 0f), chosen = 6)?.title).isEqualTo("1.2.1")
    }

    @Test
    fun entriesOutOfOrderStillMarkTheRightSection() {
        val shuffled = Outline.of(listOf(item("later", 8), item("sooner", 3), item("last", 9)))
        assertThat(shuffled.sectionAt(PagePoint(5, 0f))?.title).isEqualTo("sooner")
        assertThat(shuffled.sectionAt(PagePoint(8, 0f))?.title).isEqualTo("later")
    }

    @Test
    fun anOutlineThatLeadsNowhereHasNoSection() {
        assertThat(Outline.of(listOf(OutlineItem("a", null))).sectionAt(PagePoint(5, 0f))).isNull()
        assertThat(Outline.of(emptyList()).sectionAt(PagePoint(5, 0f))).isNull()
    }

    @Test
    fun aShortOutlineIsOpenAndALongOneShowsItsChapters() {
        assertThat(book.shown(book.openAtFirst())).hasSize(book.entries.size)

        val chapters = List(10) { chapter -> item("$chapter", chapter, null, *Array(10) { item("$chapter.$it", chapter) }) }
        val long = Outline.of(chapters)
        assertThat(long.shown(long.openAtFirst())).hasSize(10)
        // Below the title of the book, its chapters show, not only the title.
        val titled = Outline.of(listOf(item("Book", 0, null, *chapters.toTypedArray())))
        assertThat(titled.shown(titled.openAtFirst())).hasSize(11)
        // Even more chapters than a short list has.
        val many = Outline.of(listOf(item("Book", 0, null, *Array(100) { item("$it", it) })))
        assertThat(many.shown(many.openAtFirst())).hasSize(101)
    }

    @Test
    fun titlesAreOnOneLineWithoutControlCharacters() {
        val outline = Outline.of(listOf(item("  Two\r\nlines\tand\u0000more\u00a0\u2028 ", 0), item("\u0001", 1)))
        assertThat(outline.entries.map { it.title }).containsExactly("Two lines and more", "").inOrder()
    }
}
