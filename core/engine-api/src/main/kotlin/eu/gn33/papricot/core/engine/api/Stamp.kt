// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/**
 * How a stamp made by [DocumentEdit.AddStamp] looks (docs/adr/0046-outline-stamps-flattening.md): [Words] in a frame, or
 * a [Picture].
 */
sealed interface Stamp {
    /**
     * A [title] over a second line, [detail] (a date, for a date stamp; empty for none), centered in a rounded frame, all
     * in [color] (`0xRRGGBB`), written as given in any script. [name] is the stamp's name for other apps (its `/Name`),
     * letters and digits that start with a letter, never one of the PDF format's [standard names][STANDARD_NAMES], which
     * apps draw in their own way.
     */
    data class Words(val name: String, val title: String, val detail: String, val color: Int) : Stamp {
        init {
            require(NAME.matches(name) && name !in STANDARD_NAMES) { "A stamp's name is letters and digits, not a standard one: $name" }
            require(title.isNotBlank() && title.trim() == title && title.length <= MAX_WORDS) {
                "A stamp's title is trimmed, not empty, and at most $MAX_WORDS characters"
            }
            require(
                detail.trim() == detail && detail.length <= MAX_WORDS
            ) { "A stamp's second line is trimmed and at most $MAX_WORDS characters" }
            require(color in 0..RGB_MAX) { "A color is 0xRRGGBB: $color" }
        }
    }

    /**
     * A PNG or JPEG [image] of at most [MAX_PICTURE_BYTES], drawn over the whole stamp, which has its proportions; bytes
     * that are neither make [DocumentEdit.AddStamp] throw [IllegalArgumentException].
     */
    class Picture(val image: ByteArray) : Stamp {
        init {
            require(image.size in 1..MAX_PICTURE_BYTES) { "A picture has 1 to $MAX_PICTURE_BYTES bytes: ${image.size}" }
        }

        override fun equals(other: Any?): Boolean = other is Picture && image.contentEquals(other.image)

        override fun hashCode(): Int = image.contentHashCode()

        override fun toString(): String = "Picture(${image.size} bytes)"
    }

    /**
     * A handwritten signature (docs/adr/0058-placing-signatures.md): a PNG or JPEG [image] of it, with a transparent
     * background to look written on the page, and [date] in [color] (`0xRRGGBB`) below or beside it, wherever both are
     * larger in the box the stamp goes in; empty for none. [title] says what it is ("Signature", "Initials") to the
     * annotation list and screen readers, and is not drawn. Bytes that are no picture fail as a [Picture]'s do.
     */
    class Signature(val image: ByteArray, val title: String, val date: String = "", val color: Int = 0) : Stamp {
        init {
            require(image.size in 1..MAX_PICTURE_BYTES) { "A picture has 1 to $MAX_PICTURE_BYTES bytes: ${image.size}" }
            require(title.isNotBlank() && title.trim() == title && title.length <= MAX_WORDS) {
                "A signature's title is trimmed, not empty, and at most $MAX_WORDS characters"
            }
            require(date.trim() == date && date.length <= MAX_WORDS) { "A date is trimmed and at most $MAX_WORDS characters" }
            require(color in 0..RGB_MAX) { "A color is 0xRRGGBB: $color" }
        }

        override fun equals(other: Any?): Boolean =
            other is Signature && title == other.title && date == other.date && color == other.color && image.contentEquals(other.image)

        override fun hashCode(): Int = listOf(image.contentHashCode(), title, date, color).hashCode()

        override fun toString(): String = "Signature(${image.size} bytes, $title, $date)"
    }

    companion object {
        /** The longest title or second line of [Words]. */
        const val MAX_WORDS: Int = 100

        /** The largest [Picture], which an edit log keeps whole (docs/adr/0037-unsaved-edits.md). */
        const val MAX_PICTURE_BYTES: Int = 4 * 1024 * 1024

        /** The names the PDF format gives stamps, which MuPDF draws again in English whenever such a stamp changes. */
        val STANDARD_NAMES: Set<String> = setOf(
            "Approved", "AsIs", "Confidential", "Departmental", "Draft", "Experimental", "Expired", "Final", "ForComment",
            "ForPublicRelease", "NotApproved", "NotForPublicRelease", "Sold", "TopSecret",
        )

        private val NAME = Regex("[A-Za-z][A-Za-z0-9]{0,31}")
        private const val RGB_MAX = 0xFFFFFF
    }
}
