// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class DocumentPropertiesTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(text: String): Instant = Instant.parse(text)

    private fun parse(text: String): PdfDate? = PdfDate.parse(text, berlin)

    @Test
    fun aDateWithItsTimeZoneIsThatMomentAnywhere() {
        assertThat(parse("D:20260314093000+01'00'")).isEqualTo(PdfDate(at("2026-03-14T08:30:00Z").toEpochMilli(), PdfDate.Precision.Time))
        assertThat(parse("D:20261201174512Z")).isEqualTo(PdfDate(at("2026-12-01T17:45:12Z").toEpochMilli(), PdfDate.Precision.Time))
        assertThat(parse("D:20260601120000-05'30'")).isEqualTo(PdfDate(at("2026-06-01T17:30:00Z").toEpochMilli(), PdfDate.Precision.Time))
    }

    @Test
    fun timeZonesWrittenInOtherWaysAreUnderstood() {
        val moment = at("2026-03-14T08:30:00Z").toEpochMilli()
        for (text in listOf("D:20260314093000+01'00", "D:20260314093000+0100", "D:20260314093000+01", "20260314093000+01'00'")) {
            assertWithMessage(text).that(parse(text)?.epochMillis).isEqualTo(moment)
        }
        assertThat(parse("D:20260314083000Z00'00'")?.epochMillis).isEqualTo(moment)
    }

    @Test
    fun aDateWithoutATimeZoneIsInTheReadersOwn() {
        val local = LocalDateTime.of(2026, 7, 4, 10, 15).atZone(berlin).toInstant().toEpochMilli()
        assertThat(parse("D:202607041015")).isEqualTo(PdfDate(local, PdfDate.Precision.Time))
    }

    @Test
    fun aDateWithoutATimeOfDayHasNone() {
        val midnight = LocalDateTime.of(2026, 7, 4, 0, 0).atZone(berlin).toInstant().toEpochMilli()
        assertThat(parse("D:20260704")).isEqualTo(PdfDate(midnight, PdfDate.Precision.Day))
        assertThat(parse("D:202607")?.precision).isEqualTo(PdfDate.Precision.Month)
        assertThat(parse("D:2026")?.precision).isEqualTo(PdfDate.Precision.Year)
    }

    @Test
    fun aDateWithoutATimeOfDayKeepsItsDayInAnyTimeZone() {
        val midnight = LocalDateTime.of(2026, 7, 4, 0, 0).atZone(berlin).toInstant().toEpochMilli()
        for (text in listOf("D:20260704Z", "D:20260704+14'00'", "D:20260704-12'00'")) {
            assertWithMessage(text).that(parse(text)).isEqualTo(PdfDate(midnight, PdfDate.Precision.Day))
        }
    }

    @Test
    fun whatIsNotADateIsNotOne() {
        for (text in listOf("", "D:", "yesterday", "D:20261301", "D:20260230", "D:20260101250000", "D:20260101+19'00'", "D:2026-01-01")) {
            assertWithMessage(text).that(parse(text)).isNull()
        }
    }

    @Test
    fun standardPapersAreNamedInEitherOrientation() {
        assertThat(Paper.of(PageSize(595f, 842f))).isEqualTo(Paper.A4)
        assertThat(Paper.of(PageSize(842f, 595f))).isEqualTo(Paper.A4)
        assertThat(Paper.of(PageSize(595.28f, 841.89f))).isEqualTo(Paper.A4)
        assertThat(Paper.of(PageSize(612f, 792f))).isEqualTo(Paper.Letter)
        assertThat(Paper.of(PageSize(612f, 1008f))).isEqualTo(Paper.Legal)
        assertThat(Paper.of(PageSize(842f, 1191f))).isEqualTo(Paper.A3)
        assertThat(Paper.of(PageSize(500f, 500f))).isNull()
    }

    @Test
    fun pointsAreConvertedToMillimetersAndInches() {
        assertThat(millimeters(72f)).isWithin(0.001f).of(25.4f)
        assertThat(inches(612f)).isWithin(0.001f).of(8.5f)
    }

    @Test
    fun pagesWithinAPointOfEachOtherAreTheSameSize() {
        assertThat(sameSize(listOf(PageSize(612f, 792f), PageSize(612.4f, 791.7f)))).isTrue()
        assertThat(sameSize(listOf(PageSize(612f, 792f), PageSize(595f, 842f)))).isFalse()
        assertThat(sameSize(emptyList())).isTrue()
    }

    @Test
    fun restrictionsNameWhatIsDeniedOnce() {
        assertThat(restrictions(emptySet())).isEmpty()
        assertThat(restrictions(setOf(DocumentPermission.Print, DocumentPermission.PrintHighQuality, DocumentPermission.Copy)))
            .containsExactly(R.string.viewer_properties_no_print, R.string.viewer_properties_no_copy).inOrder()
        assertThat(
            restrictions(setOf(DocumentPermission.PrintHighQuality))
        ).containsExactly(R.string.viewer_properties_no_print_high_quality)
        assertThat(restrictions(setOf(DocumentPermission.Accessibility))).isEmpty()
        assertThat(restrictions(DocumentPermission.entries.toSet())).hasSize(6)
    }
}
