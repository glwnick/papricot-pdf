// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.PageSize
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/**
 * What the properties sheet shows of a document (ADR 0027): its file's [name] and [fileSize] in bytes, and what the
 * engine read of it ([info]).
 */
class DocumentProperties(val name: String, val fileSize: Long, val info: DocumentInfo)

/**
 * A date as a PDF writes it (PDF 32000-2, 7.9.4): [epochMillis] since 1970 in UTC, and how much of it the file gives
 * ([precision]). A date without a time of day starts at midnight in the reader's time zone, whatever zone the file
 * names, so it is shown as the day, month or year the file says.
 */
internal data class PdfDate(val epochMillis: Long, val precision: Precision) {
    /** How much of a date a file gives: the year, the month, the day, or the time of day too. */
    enum class Precision { Year, Month, Day, Time }

    companion object {
        /**
         * `D:YYYYMMDDHHmmSSOHH'mm'`, where everything after the year is optional; the time zone is `Z`, or a sign with
         * hours and minutes, whose apostrophes files often leave out or write differently.
         */
        private val SYNTAX = Regex(
            """(?:D:)?(?<year>\d{4})(?<month>\d{2})?(?<day>\d{2})?(?<hour>\d{2})?(?<minute>\d{2})?(?<second>\d{2})?""" +
                """(?:(?<utc>Z)(?:00'?(?:00'?)?)?|(?<sign>[+-])(?<zoneHours>\d{2})(?:'?(?<zoneMinutes>\d{2})'?)?)?""",
        )

        /**
         * The date [text] gives, or null if it is not a date; one without a time zone is taken as one in [zone], as the
         * reader's own (the standard leaves it unknown).
         */
        fun parse(text: String, zone: ZoneId): PdfDate? {
            val parts = SYNTAX.matchEntire(text.trim())?.groups ?: return null
            fun part(name: String, absent: Int): Int = parts[name]?.value?.toInt() ?: absent
            return try {
                val local = LocalDateTime.of(
                    part("year", 0),
                    part("month", 1),
                    part("day", 1),
                    part("hour", 0),
                    part("minute", 0),
                    part("second", 0),
                )
                val sign = parts["sign"]?.value
                val offset = when {
                    parts["utc"] != null -> ZoneOffset.UTC
                    sign != null -> {
                        val direction = if (sign == "-") -1 else 1
                        ZoneOffset.ofHoursMinutes(direction * part("zoneHours", 0), direction * part("zoneMinutes", 0))
                    }
                    else -> null
                }
                val precision = when {
                    parts["hour"] != null -> Precision.Time
                    parts["day"] != null -> Precision.Day
                    parts["month"] != null -> Precision.Month
                    else -> Precision.Year
                }
                val instant = offset?.takeIf { precision == Precision.Time }?.let(local::toInstant) ?: local.atZone(zone).toInstant()
                PdfDate(instant.toEpochMilli(), precision)
            } catch (expected: DateTimeException) {
                null
            }
        }
    }
}

/** A standard paper size, which a page of either orientation may have. */
internal enum class Paper {
    A3,
    A4,
    A5,
    Letter,
    Legal,
    Tabloid,
    ;

    companion object {
        /** Each paper's short side and long side, in millimeters. */
        private val SIZES_MM: Map<Paper, Pair<Float, Float>> = mapOf(
            A3 to (297f to 420f),
            A4 to (210f to 297f),
            A5 to (148f to 210f),
            Letter to (215.9f to 279.4f),
            Legal to (215.9f to 355.6f),
            Tabloid to (279.4f to 431.8f),
        )

        /** How far, in millimeters, a page may be from a paper size and still be called by its name. */
        private const val TOLERANCE_MM = 1.5f

        /** The paper [size] is, in either orientation, if it is a standard one. */
        fun of(size: PageSize): Paper? {
            val short = millimeters(minOf(size.width, size.height))
            val long = millimeters(maxOf(size.width, size.height))
            return SIZES_MM.entries.firstOrNull { (_, sides) ->
                abs(sides.first - short) <= TOLERANCE_MM && abs(sides.second - long) <= TOLERANCE_MM
            }?.key
        }
    }
}

/** Points, PDF's unit (1/72 inch), in millimeters. */
internal fun millimeters(points: Float): Float = points / POINTS_PER_INCH * MM_PER_INCH

/** Points in inches. */
internal fun inches(points: Float): Float = points / POINTS_PER_INCH

/** Whether all [sizes] are the same, to within a point. */
internal fun sameSize(sizes: List<PageSize>): Boolean {
    val first = sizes.firstOrNull() ?: return true
    return sizes.all { abs(it.width - first.width) < 1f && abs(it.height - first.height) < 1f }
}

/**
 * The restrictions to name for [denied]: high-quality printing only when printing itself is allowed, and never text for
 * accessibility, which PDF 2.0 tells readers to allow regardless, as this app does (ADR 0027).
 */
internal fun restrictions(denied: Set<DocumentPermission>): List<Int> = buildList {
    if (DocumentPermission.Print in denied) {
        add(R.string.viewer_properties_no_print)
    } else if (DocumentPermission.PrintHighQuality in denied) {
        add(R.string.viewer_properties_no_print_high_quality)
    }
    if (DocumentPermission.Copy in denied) add(R.string.viewer_properties_no_copy)
    if (DocumentPermission.Edit in denied) add(R.string.viewer_properties_no_edit)
    if (DocumentPermission.Annotate in denied) add(R.string.viewer_properties_no_annotate)
    if (DocumentPermission.FillForms in denied) add(R.string.viewer_properties_no_fill_forms)
    if (DocumentPermission.Assemble in denied) add(R.string.viewer_properties_no_assemble)
}

private const val POINTS_PER_INCH = 72f
private const val MM_PER_INCH = 25.4f
