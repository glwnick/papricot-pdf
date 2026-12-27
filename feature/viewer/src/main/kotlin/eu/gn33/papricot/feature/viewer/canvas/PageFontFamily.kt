// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import eu.gn33.papricot.core.fonts.BundledFonts
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle

/**
 * The letters of [style] on screen: those of the app's own fonts, which the engine writes with too. A font the reader added is
 * opened by the engine alone (docs/adr/0078-fonts-for-added-text.md), so Noto Sans stands for it.
 */
@Composable
internal fun pageFontFamily(style: PageTextStyle): FontFamily {
    val assets = LocalContext.current.assets
    val font = (style.font as? PageFont.Bundled)?.font ?: BundledFont.Sans
    // Each file is taken as it is: asked for as bold or slanted, Android would thicken or slant what it does not know to be.
    return remember(assets, font, style.bold, style.italic) {
        FontFamily(Font(BundledFonts.pathOf(font, style.bold, style.italic), assets))
    }
}
