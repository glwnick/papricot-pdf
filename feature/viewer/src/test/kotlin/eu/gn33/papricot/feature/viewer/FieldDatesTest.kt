// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime

class FieldDatesTest {
    private val morning = LocalDateTime.of(2026, 3, 7, 9, 5, 4)
    private val evening = LocalDateTime.of(1999, 12, 24, 21, 30)

    @Test
    fun datesAreWrittenInTheFieldsOwnPattern() {
        assertThat(FieldDates.format(morning, "dd/mm/yyyy")).isEqualTo("07/03/2026")
        assertThat(FieldDates.format(morning, "m/d/yy")).isEqualTo("3/7/26")
        assertThat(FieldDates.format(morning, "yyyy-mm-dd")).isEqualTo("2026-03-07")
        assertThat(FieldDates.format(morning, "mmm d, yyyy")).isEqualTo("Mar 7, 2026")
        assertThat(FieldDates.format(morning, "dddd, mmmm d, yyyy")).isEqualTo("Saturday, March 7, 2026")
        assertThat(FieldDates.format(morning, "ddd d-mmm-yy")).isEqualTo("Sat 7-Mar-26")
        assertThat(FieldDates.format(evening, "m/d/yy h:MM tt")).isEqualTo("12/24/99 9:30 pm")
        assertThat(FieldDates.format(morning, "HH:MM:ss t")).isEqualTo("09:05:04 a")
        assertThat(FieldDates.format(LocalDateTime.of(2026, 1, 1, 0, 0), "h tt")).isEqualTo("12 am")
    }

    @Test
    fun aBackslashAndOtherLettersStandForThemselves() {
        assertThat(FieldDates.format(morning, """\d\a\y d""")).isEqualTo("day 7")
        assertThat(FieldDates.format(morning, "y yyy yyyyy")).isEqualTo("y 26y 2026y")
        assertThat(FieldDates.format(morning, "dd.mm.yyyy г.")).isEqualTo("07.03.2026 г.")
    }

    @Test
    fun datesAreReadBackInTheSamePattern() {
        for (pattern in listOf("dd/mm/yyyy", "m/d/yy", "yyyy-mm-dd", "mmm d, yyyy", "dddd, mmmm d, yyyy", "d-mmm-yy")) {
            val written = FieldDates.format(morning, pattern)
            assertThat(FieldDates.parse(written, pattern)).isEqualTo(morning.toLocalDate().atStartOfDay())
        }
        assertThat(FieldDates.parse("12/24/99 9:30 pm", "m/d/yy h:MM tt")).isEqualTo(evening)
        assertThat(FieldDates.parse("12/24/99 12:30 am", "m/d/yy h:MM tt")).isEqualTo(LocalDateTime.of(1999, 12, 24, 0, 30))
        assertThat(FieldDates.parse("  march 7,   2026 ", "mmmm d, yyyy")).isEqualTo(morning.toLocalDate().atStartOfDay())
        assertThat(FieldDates.parse("1/2/49", "m/d/yy")).isEqualTo(LocalDateTime.of(2049, 1, 2, 0, 0))
        assertThat(FieldDates.parse("1/2/50", "m/d/yy")).isEqualTo(LocalDateTime.of(1950, 1, 2, 0, 0))
    }

    @Test
    fun textNotInThePatternOrNoDateIsNotRead() {
        assertThat(FieldDates.parse("", "dd/mm/yyyy")).isNull()
        assertThat(FieldDates.parse("2026-03-07", "dd/mm/yyyy")).isNull()
        assertThat(FieldDates.parse("31/02/2026", "dd/mm/yyyy")).isNull()
        assertThat(FieldDates.parse("07/03/2026 and more", "dd/mm/yyyy")).isNull()
        assertThat(FieldDates.parse("Smarch 7, 2026", "mmmm d, yyyy")).isNull()
        assertThat(FieldDates.parse("13:00 pm 1/1/26", "h:MM tt m/d/yy")).isNull()
        // A pattern without a year reads no date.
        assertThat(FieldDates.parse("3/7", "m/d")).isNull()
    }
}
