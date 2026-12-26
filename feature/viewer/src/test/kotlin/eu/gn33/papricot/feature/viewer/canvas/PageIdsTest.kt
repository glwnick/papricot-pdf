// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageOrder
import org.junit.Test

class PageIdsTest {
    private val opened = PageIds.opened(5)

    private fun PageIds.to(vararg origins: Int) = moved(PageOrder.of(origins, pageCount))

    @Test
    fun aPageKeepsItsIdWhereverItGoes() {
        val moved = opened.to(3, 0, 1, 2, 4)
        assertThat((0..4).map { moved.follow(it, opened) }).containsExactly(1, 2, 3, 0, 4).inOrder()
        assertThat(moved.idOf(0)).isEqualTo(opened.idOf(3))
        assertThat(moved.to(1, 2, 3, 0, 4).follow(3, opened)).isEqualTo(3)
    }

    @Test
    fun aPageThatIsGoneIsReplacedByTheNextOneOrElseTheLast() {
        val fewer = opened.to(0, 3)
        assertThat(fewer.follow(1, opened)).isNull()
        assertThat((0..4).map { fewer.nearestTo(opened.idOf(it)) }).containsExactly(0, 1, 1, 1, 1).inOrder()
        // The one in its place goes too.
        assertThat(fewer.to(0).nearestTo(opened.idOf(1))).isEqualTo(0)
    }

    @Test
    fun aNewPageHasAnIdNoOtherEverHad() {
        val deleted = opened.to(0, 1, 2, 3)
        val added = deleted.to(0, 1, 2, 3, PageOrder.NEW)
        assertThat(added.idOf(4)).isNotIn((0..4).map(opened::idOf))
        // Who read the page that was deleted stays where they went from it.
        assertThat(added.nearestTo(opened.idOf(4))).isEqualTo(3)
    }

    @Test
    fun knowsWhichPageOfTheFileEachIs() {
        val changed = opened.to(4, 0, PageOrder.NEW, 1)
        assertThat((0..3).map(changed::inFile)).containsExactly(4, 0, null, 1).inOrder()
        assertThat(changed.nearestInFile(2)).isEqualTo(0)
        assertThat((0..4).map(changed::ofFile)).containsExactly(1, 3, null, null, 0).inOrder()
        val saved = changed.saved()
        assertThat((0..3).map(saved::inFile)).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(saved.follow(0, opened)).isEqualTo(1)
    }

    @Test
    fun countsTheMovesAndTellsFilesApart() {
        val moved = opened.to(1, 0, 2, 3, 4)
        val back = moved.to(1, 0, 2, 3, 4)
        assertThat(back.hasSamePagesAs(opened)).isTrue()
        assertThat(back.moves).isEqualTo(2)
        assertThat(moved.hasSameFileAs(opened)).isTrue()
        assertThat(moved.saved().hasSameFileAs(opened)).isFalse()
        assertThat(moved.saved().idInFile(0)).isEqualTo(opened.idOf(1))
        assertThat(moved.filePageOf(opened.idOf(1))).isEqualTo(1)
    }

    @Test
    fun manyPagesAreDeletedAtOnceWithoutDelay() {
        val many = PageIds.opened(100_000)
        val fewer = many.moved(PageOrder.of(intArrayOf(99_999), 100_000))
        assertThat(fewer.nearestTo(many.idOf(0))).isEqualTo(0)
    }
}
