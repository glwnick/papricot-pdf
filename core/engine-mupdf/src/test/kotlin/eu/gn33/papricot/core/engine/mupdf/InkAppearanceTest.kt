// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class InkAppearanceTest {
    @Test
    fun anOutlineIsFilledInItsColorWithTheNonzeroRule() {
        val square = listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f)
        val triangle = listOf(20f to 20f, 30.5f to 20f, 25.25f to 28.125f)

        val stream = InkAppearance.stream(listOf(square, triangle), color = 0xFF8000, opacity = 1f)

        assertThat(stream).isEqualTo(
            """
            1 0.502 0 rg
            0 0 m
            10 0 l
            10 10 l
            0 10 l
            h
            20 20 m
            30.5 20 l
            25.25 28.125 l
            h
            f

            """.trimIndent(),
        )
    }

    @Test
    fun anOutlineBelowFullOpacityNamesItsGraphicsState() {
        val stream = InkAppearance.stream(listOf(listOf(0f to 0f, 1f to 0f, 0f to 1f)), color = 0x000000, opacity = 0.5f)

        assertThat(stream).startsWith("/H gs\n0 0 0 rg\n")
    }

    @Test
    fun numbersAreWrittenPlainly() {
        assertThat(InkAppearance.number(12f)).isEqualTo("12")
        assertThat(InkAppearance.number(0.1f)).isEqualTo("0.1")
        assertThat(InkAppearance.number(-3.14159f)).isEqualTo("-3.142")
        assertThat(InkAppearance.number(-0.0001f)).isEqualTo("0")
        assertThat(InkAppearance.number(1.0e-7f)).isEqualTo("0")
        assertThat(InkAppearance.number(123456.78f)).isEqualTo("123456.781")
    }
}
