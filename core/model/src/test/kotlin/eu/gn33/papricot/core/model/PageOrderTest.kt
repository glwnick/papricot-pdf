// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class PageOrderTest {
    /** Of five pages, the second is gone, the last came first and a new one is third. */
    private val order = PageOrder.of(intArrayOf(4, 0, PageOrder.NEW, 2, 3), previousCount = 5)

    @Test
    fun saysWhereEachPageCameFromAndWent() {
        assertThat((0 until 5).map { order.originOf(PageIndex(it))?.value }).containsExactly(4, 0, null, 2, 3).inOrder()
        assertThat((0 until 5).map { order.placeOf(PageIndex(it))?.value }).containsExactly(1, null, 3, 4, 0).inOrder()
        assertThat(order.isUnchanged).isFalse()
        assertThat(PageOrder.unchanged(3).isUnchanged).isTrue()
    }

    @Test
    fun aPageThatIsGoneIsReplacedByTheOneThatFollowedIt() {
        assertThat(order.nearestTo(PageIndex(1))).isEqualTo(PageIndex(3))
        assertThat(order.nearestTo(PageIndex(4))).isEqualTo(PageIndex(0))
        val withoutTheEnd = PageOrder.of(intArrayOf(0, 1), previousCount = 4)
        assertThat(withoutTheEnd.nearestTo(PageIndex(3))).isEqualTo(PageIndex(1))
    }

    @Test
    fun theInverseLeadsBack() {
        val back = order.inverse()
        assertThat(back.toIntArray().toList()).containsExactly(1, PageOrder.NEW, 3, 4, 0).inOrder()
        assertThat(back.previousCount).isEqualTo(5)
        assertThat(back.inverse()).isEqualTo(order)
        val shorter = PageOrder.of(intArrayOf(2), previousCount = 3)
        assertThat(shorter.inverse().pageCount).isEqualTo(3)
        assertThat(shorter.inverse().inverse()).isEqualTo(shorter)
    }

    @Test
    fun noPageIsNamedTwiceOrOutsideTheDocument() {
        assertThrows(IllegalArgumentException::class.java) { PageOrder.of(intArrayOf(0, 0), 2) }
        assertThrows(IllegalArgumentException::class.java) { PageOrder.of(intArrayOf(2), 2) }
        assertThrows(IllegalArgumentException::class.java) { PageOrder.of(intArrayOf(-2), 2) }
        assertThrows(IllegalArgumentException::class.java) { PageOrder.of(intArrayOf(), 2) }
    }
}
