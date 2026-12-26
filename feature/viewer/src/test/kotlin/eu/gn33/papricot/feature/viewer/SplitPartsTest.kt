// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import org.junit.Test

class SplitPartsTest {
    private fun entry(title: String, page: Int?, vararg below: OutlineItem) =
        OutlineItem(title, page?.let { LinkTarget.Page(PageIndex(it)) }, below.toList())

    @Test
    fun everySoManyPagesLeavesTheRestInTheLastFile() {
        assertThat(SplitWay.Every("2").partsOf(5)?.map { it.pages }).containsExactly(listOf(0, 1), listOf(2, 3), listOf(4)).inOrder()
        for (size in listOf("", "0", "6", "-1", "x")) assertThat(SplitWay.Every(size).partsOf(5)).isNull()
    }

    @Test
    fun eachRangeIsAFile() {
        val parts = SplitWay.Ranges("1-2, 5, 2-3").partsOf(5)?.map { it.pages }
        assertThat(parts).containsExactly(listOf(0, 1), listOf(4), listOf(1, 2)).inOrder()
        assertThat(SplitWay.Ranges("1-9").partsOf(5)).isNull()
        assertThat(SplitWay.Ranges(" ").partsOf(5)).isNull()
    }

    @Test
    fun chaptersGoFromTheirPageToTheNextOnes() {
        val outline = listOf(
            entry("Two", 5),
            entry("One", 2, entry("One and a half", 3)),
            entry("Also two", 5),
            entry("A heading", null, entry("Three", 7)),
            entry("Nowhere", null),
            entry("Beyond", 40),
        )
        val parts = SplitWay.Chapters(Outline.of(outline)).partsOf(9)
        assertThat(parts).containsExactly(
            DocumentPart(listOf(0, 1)),
            DocumentPart(listOf(2, 3, 4), "One"),
            DocumentPart(listOf(5, 6), "Two"),
            DocumentPart(listOf(7, 8), "A heading"),
        ).inOrder()
        assertThat(SplitWay.Chapters(Outline.of(listOf(entry("Nowhere", null)))).partsOf(9)).isNull()
    }

    @Test
    fun aTitleOverAllChaptersIsNone() {
        val outline = Outline.of(listOf(entry("The book", 0, entry("One", 0, entry("Within", 1)), entry("Two", 2))))
        assertThat(SplitWay.Chapters(outline).partsOf(4)).containsExactly(
            DocumentPart(listOf(0, 1), "One"),
            DocumentPart(listOf(2, 3), "Two"),
        ).inOrder()
    }

    @Test
    fun filesAreNamedAfterTheirPagesOrTitles() {
        val ranges = listOf(DocumentPart(listOf(0, 1)), DocumentPart(listOf(11)), DocumentPart(listOf(0, 1)), DocumentPart(listOf(4, 3)))
        assertThat(fileNamesOf(ranges, "Report.PDF", 12)).containsExactly(
            "Report - 01-02.pdf",
            "Report - 12.pdf",
            "Report - 01-02 (2).pdf",
            "Report - 05+1.pdf",
        ).inOrder()
        val chapters = listOf(
            DocumentPart(listOf(0)),
            DocumentPart(listOf(1), "Why? A/B: \"tests\"\u202e..."),
            DocumentPart(listOf(2), " / "),
        )
        assertThat(fileNamesOf(chapters, "Report", 3)).containsExactly(
            "Report - 1 1.pdf",
            "Report - 2 Why A B tests.pdf",
            "Report - 3 3.pdf",
        ).inOrder()
    }

    @Test
    fun longNamesAreCutBetweenCharacters() {
        val title = "\ud83d\udcd6".repeat(60)
        val name = fileNamesOf(listOf(DocumentPart(listOf(0), "a$title")), "x".repeat(300) + ".pdf", 1).single()
        assertThat(name.toByteArray().size).isLessThan(255)
        assertThat(name.toByteArray().decodeToString()).isEqualTo(name)
    }
}
