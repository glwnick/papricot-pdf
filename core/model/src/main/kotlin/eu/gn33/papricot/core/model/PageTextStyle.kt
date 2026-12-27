// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * The font text is written on a page in (docs/adr/0079-text-on-pages.md): one that comes with the app or one the reader added.
 * [key] names it in settings and files, and [of] finds it by that.
 */
sealed interface PageFont {
    val key: String

    data class Bundled(val font: BundledFont) : PageFont {
        override val key: String get() = font.name.lowercase()
    }

    /** A font the reader added, by its id (docs/adr/0078-fonts-for-added-text.md). */
    data class Added(val id: String) : PageFont {
        init {
            require(ID.matches(id)) { "Not the id of an added font: $id" }
        }

        override val key: String get() = PREFIX + id
    }

    companion object {
        private const val PREFIX = "added:"
        private val ID = Regex("[0-9a-z]{1,64}")

        val DEFAULT: PageFont = Bundled(BundledFont.Sans)

        /** The font with this [key]; null if there is none. */
        fun of(key: String): PageFont? = if (key.startsWith(PREFIX)) {
            key.removePrefix(PREFIX).takeIf(ID::matches)?.let(::Added)
        } else {
            BundledFont.entries.firstOrNull { it.name.lowercase() == key }?.let(::Bundled)
        }
    }
}

/** Where the lines of a text stand in its box: at the side it starts on, which is the right for Hebrew, in the middle, or opposite. */
enum class TextAlignment { Start, Center, End }

/**
 * How text on a page is written, besides its color and size: in [font], [bold] or [italic] where the font has such letters,
 * its lines standing at [alignment].
 */
data class PageTextStyle(
    val font: PageFont = PageFont.DEFAULT,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val alignment: TextAlignment = TextAlignment.Start,
) {
    companion object {
        /** How far apart lines are, in sizes of the text: as much as the fonts of the app are high, so nothing is cut. */
        const val LINE_HEIGHT: Float = 1.4f

        /** The room left and right of the text in its box, in sizes of the text, for letters that reach over their place. */
        const val SIDE_PADDING: Float = 0.15f
    }
}
