// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import org.junit.Assert.assertThrows
import org.junit.Test

class PagesPlanTest {
    private fun pages(vararg indexes: Int) = indexes.map(::PageIndex)

    private fun orderAfter(edit: DocumentEdit.PagesEdit, pageCount: Int = 5): List<Int>? =
        PagesPlan.of(edit, pageCount)?.order?.toIntArray()?.toList()

    @Test
    fun movedPagesKeepTheirOrderWhereverTheyGo() {
        assertThat(orderAfter(DocumentEdit.MovePages(pages(3, 1), before = 0))).containsExactly(1, 3, 0, 2, 4).inOrder()
        assertThat(orderAfter(DocumentEdit.MovePages(pages(0, 2), before = 5))).containsExactly(1, 3, 4, 0, 2).inOrder()
        assertThat(orderAfter(DocumentEdit.MovePages(pages(0, 4), before = 2))).containsExactly(1, 0, 4, 2, 3).inOrder()
    }

    @Test
    fun aMoveThatLeavesEveryPageWhereItIsIsNoChange() {
        assertThat(orderAfter(DocumentEdit.MovePages(pages(1, 2), before = 1))).isNull()
        assertThat(orderAfter(DocumentEdit.MovePages(pages(1, 2), before = 3))).isNull()
        assertThat(orderAfter(DocumentEdit.MovePages(pages(0, 1, 2, 3, 4), before = 2))).isNull()
        assertThat(orderAfter(DocumentEdit.RotatePages(pages(1), quarterTurns = 1))).isNull()
    }

    @Test
    fun deletedCopiedAndBlankPages() {
        assertThat(orderAfter(DocumentEdit.DeletePages(pages(4, 0)))).containsExactly(1, 2, 3).inOrder()
        assertThat(orderAfter(DocumentEdit.DuplicatePages(pages(2, 0))))
            .containsExactly(0, 1, 2, PageOrder.NEW, PageOrder.NEW, 3, 4).inOrder()
        val blank = DocumentEdit.InsertBlankPage(before = 5, PageSize(100f, 200f))
        assertThat(orderAfter(blank)).containsExactly(0, 1, 2, 3, 4, PageOrder.NEW).inOrder()
    }

    @Test
    fun whatIsOutsideTheDocumentIsRefused() {
        val edits = listOf(
            DocumentEdit.DeletePages(pages(0, 1, 2, 3, 4)),
            DocumentEdit.DeletePages(pages(5)),
            DocumentEdit.RotatePages(pages(5), quarterTurns = 1),
            DocumentEdit.MovePages(pages(0), before = 6),
            DocumentEdit.InsertBlankPage(before = 6, PageSize(100f, 200f)),
        )
        for (edit in edits) assertThrows(IllegalArgumentException::class.java) { PagesPlan.of(edit, 5) }
        assertThrows(IllegalArgumentException::class.java) { DocumentEdit.DeletePages(pages(1, 1)) }
        assertThrows(IllegalArgumentException::class.java) { DocumentEdit.DeletePages(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { DocumentEdit.RotatePages(pages(1), quarterTurns = 4) }
        assertThrows(IllegalArgumentException::class.java) { DocumentEdit.InsertBlankPage(0, PageSize(1f, 200f)) }
    }

    /** Ranges that start at pages 0, 1 and 3 of five. */
    @Test
    fun rangesOfPagesFollowWhatIsTakenOutAndPutIn() {
        fun shifted(edit: DocumentEdit.PagesEdit) = checkNotNull(PagesPlan.of(edit, 5)).shifted(listOf(0, 1, 3))
        assertThat(shifted(DocumentEdit.DeletePages(pages(0)))).containsExactly(null, 0, 2).inOrder()
        assertThat(shifted(DocumentEdit.DeletePages(pages(3, 4)))).containsExactly(0, 1, null).inOrder()
        assertThat(shifted(DocumentEdit.DuplicatePages(pages(2)))).containsExactly(0, 1, 4).inOrder()
        val first = DocumentEdit.InsertBlankPage(before = 0, PageSize(100f, 200f))
        assertThat(shifted(first)).containsExactly(0, 2, 4).inOrder()
        assertThat(shifted(DocumentEdit.MovePages(pages(4), before = 1))).containsExactly(0, 2, 4).inOrder()
    }
}
