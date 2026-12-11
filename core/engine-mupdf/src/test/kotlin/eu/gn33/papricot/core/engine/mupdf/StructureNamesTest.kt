// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.mupdf.StructureNames.Companion.decode
import eu.gn33.papricot.core.engine.mupdf.StructureNames.Companion.isModifiedUtf8
import org.junit.Test

/** Which names of structure elements MuPDF's binding can pass to Java, as MuPDF prints them. */
class StructureNamesTest {
    private fun passes(printed: String) = isModifiedUtf8(decode(printed))

    @Test
    fun decodesEscapedBytes() {
        assertThat(decode("P")).isEqualTo("P".toByteArray())
        assertThat(decode("Caf#C3#A9")).isEqualTo("Café".toByteArray())
        assertThat(decode("A#23B")).isEqualTo("A#B".toByteArray())
    }

    @Test
    fun takesAsciiAndUtf8OfUpToThreeBytes() {
        assertThat(passes("Span")).isTrue()
        assertThat(passes("Caf#C3#A9")).isTrue()
        // 段 (U+6BB5) takes three bytes.
        assertThat(passes("#E6#AE#B5")).isTrue()
    }

    @Test
    fun refusesWhatAndroidWouldAbortOn() {
        // A Latin-1 é, as in veraPDF's tests of names.
        assertThat(passes("Caf#E9")).isFalse()
        assertThat(passes("#C3")).isFalse()
        assertThat(passes("#E6#AE")).isFalse()
        assertThat(passes("#80")).isFalse()
        assertThat(passes("#C3#00")).isFalse()
        // 😀 takes four bytes, which not every Android version takes.
        assertThat(passes("#F0#9F#98#80")).isFalse()
    }

    @Test
    fun endsAtAZeroByte() {
        assertThat(passes("P#00#E9")).isTrue()
    }
}
