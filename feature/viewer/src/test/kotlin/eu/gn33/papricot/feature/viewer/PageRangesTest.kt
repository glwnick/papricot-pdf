// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class PageRangesTest {
    @Test
    fun numbersAndRangesNamePagesInTheirOrder() {
        val named = mapOf(
            "3" to listOf(2),
            "1-3, 5" to listOf(0, 1, 2, 4),
            " 5 ; 1 - 2 " to listOf(4, 0, 1),
            "3-1" to listOf(2, 1, 0),
            "8-" to listOf(7, 8, 9),
            "2\u20133" to listOf(1, 2),
            // Each once, however often it is named, and an empty part is none.
            "1-3,2,,3," to listOf(0, 1, 2),
            "\u0663" to listOf(2),
        )
        for ((text, pages) in named) assertWithMessage(text).that(pagesIn(text, count = 10)).isEqualTo(pages)
    }

    @Test
    fun whatNamesNoPageIsRefusedWhole() {
        for (text in listOf("", " , ", "0", "11", "1-11", "-3", "-", "1-2-3", "a", "1 2", "99999999999")) {
            assertWithMessage(text).that(pagesIn(text, count = 10)).isNull()
        }
    }
}
