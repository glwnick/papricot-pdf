// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.fonts

import android.content.res.AssetManager
import eu.gn33.papricot.core.model.BundledFont

/**
 * The files of the fonts that come with the app, cut to the letters of Latin, Greek and Cyrillic by
 * `tools/fonts/make_fonts.py`. They are assets, which the isolated engine can read too.
 */
class BundledFonts(private val assets: AssetManager) {
    fun read(font: BundledFont, bold: Boolean = false, italic: Boolean = false): ByteArray =
        assets.open(pathOf(font, bold, italic)).use { it.readBytes() }

    companion object {
        /** Where a font is among the assets. Noto Sans Mono has no italic letters: the upright ones stand for them. */
        fun pathOf(font: BundledFont, bold: Boolean = false, italic: Boolean = false): String {
            val name = when (font) {
                BundledFont.Sans -> "NotoSans"
                BundledFont.Serif -> "NotoSerif"
                BundledFont.Mono -> "NotoSansMono"
            }
            val slanted = italic && font != BundledFont.Mono
            val style = when {
                bold && slanted -> "BoldItalic"
                bold -> "Bold"
                slanted -> "Italic"
                else -> "Regular"
            }
            return "fonts/$name-$style.ttf"
        }
    }
}
