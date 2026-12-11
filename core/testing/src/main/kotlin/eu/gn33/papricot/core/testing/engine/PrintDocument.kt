// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.PageSize

/**
 * What `print.pdf` contains (written by `tools/fixtures/make_print.py`), so print tests can tell the pages a printer
 * received (docs/adr/0028-print.md).
 *
 * Three pages ([SIZES]: US Letter twice, then A4 landscape), each with one black square in the middle of a different
 * quarter of the page ([QUARTERS]), so a page's pixels tell which page it is and that it is the right way up.
 */
object PrintDocument {
    const val ASSET: String = "papricot-fixtures/print.pdf"

    /** The same document encrypted with an owner password only: it opens without a password, and denies printing. */
    const val ENCRYPTED_ASSET: String = "papricot-fixtures/print-encrypted.pdf"

    val SIZES: List<PageSize> = listOf(PageSize(612f, 792f), PageSize(612f, 792f), PageSize(842f, 595f))

    /** The quarter of each page with the square, as (column, row) counted from the top left. */
    val QUARTERS: List<Pair<Int, Int>> = listOf(0 to 0, 1 to 0, 0 to 1)

    private const val BLACK_MOST = 0x40
    private const val WHITE_LEAST = 0xC0

    /**
     * Throws unless the pixels of a page [width] by [height] pixels ([argbAt]) are those of page [index]: dark in the
     * middle of its quarter, light in the middle of the other three.
     */
    fun assertLooksLikePage(index: Int, width: Int, height: Int, argbAt: (x: Int, y: Int) -> Int) {
        for (column in 0..1) {
            for (row in 0..1) {
                val x = width * (1 + 2 * column) / 4
                val y = height * (1 + 2 * row) / 4
                val green = argbAt(x, y) shr 8 and 0xFF
                val marked = QUARTERS[index] == column to row
                val expected = if (marked) green <= BLACK_MOST else green >= WHITE_LEAST
                if (!expected) {
                    throw AssertionError(
                        "Page ${index + 1} should be ${if (marked) "dark" else "light"} at ($x, $y) of $width x $height, " +
                            "but its green is $green",
                    )
                }
            }
        }
    }
}
