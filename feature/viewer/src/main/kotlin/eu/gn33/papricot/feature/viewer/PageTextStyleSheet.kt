// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.TextAlignment
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.pageFontFamily
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the sheet with how text on the page is written. */
internal const val PAGE_TEXT_STYLE_SHEET_TAG: String = "page_text_style_sheet"

/**
 * How text on the page is written (docs/adr/0079-text-on-pages.md): its font, one of the app's or of the [fonts] the reader
 * added, bold and italic where the font has such letters, its size, color and alignment, as [look] says now. Each choice
 * applies at once through [onChange], and the sheet stays for the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageTextStyleSheet(
    look: PageTextLook,
    fonts: AddedFonts,
    onDismiss: () -> Unit,
    onChange: (change: (PageTextLook) -> PageTextLook) -> Unit,
) {
    val restyle = { change: (PageTextStyle) -> PageTextStyle -> onChange { it.copy(style = change(it.style)) } }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(PAGE_TEXT_STYLE_SHEET_TAG),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.viewer_page_text_style),
                modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            FontGroup(look.style.font, fonts) { font -> restyle { it.copy(font = font) } }
            LettersGroup(look.style, restyle)
            FontSizeGroup(look.size) { size -> onChange { it.copy(size = size) } }
            ColorGroup(look.color) { color -> onChange { it.copy(color = color) } }
            Group(R.string.viewer_style_alignment) {
                for (alignment in TextAlignment.entries) {
                    val isChosen = look.style.alignment == alignment
                    IconChoice(alignment.icon, stringResource(alignment.label), isChosen) { restyle { it.copy(alignment = alignment) } }
                }
            }
        }
    }
}

/** The app's fonts, each named in its own letters, and those the reader added, whose files only the engine opens. */
@Composable
private fun FontGroup(chosen: PageFont, fonts: AddedFonts, onChoose: (PageFont) -> Unit) {
    val added by fonts.all.collectAsStateWithLifecycle()
    Group(R.string.viewer_style_font) {
        for (font in BundledFont.entries) {
            val each = PageFont.Bundled(font)
            val name = stringResource(font.label)
            Choice(name, selected = chosen == each, onSelect = { onChoose(each) }) {
                FontName(name, PageTextStyle(each), chosen == each)
            }
        }
        for (font in added.orEmpty()) {
            val each = PageFont.Added(font.id)
            val name = font.details.run { if (style.isEmpty()) family else stringResource(R.string.viewer_font_name, family, style) }
            Choice(name, selected = chosen == each, onSelect = { onChoose(each) }) { FontName(name, style = null, chosen == each) }
        }
    }
}

@Composable
private fun FontName(name: String, style: PageTextStyle?, isChosen: Boolean) {
    Text(
        text = name,
        color = if (isChosen) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = style?.let { pageFontFamily(it) },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyLarge,
    )
}

/** Bold and italic, where the font of [style] has such letters: a font the reader added is one kind of letters only. */
@Composable
private fun LettersGroup(style: PageTextStyle, onChange: ((PageTextStyle) -> PageTextStyle) -> Unit) {
    val font = (style.font as? PageFont.Bundled)?.font ?: return
    Group(R.string.viewer_style_letters, isChoice = false) {
        ToggleButton(UiR.drawable.ic_format_bold_24, stringResource(R.string.viewer_style_bold), style.bold) { on ->
            onChange { it.copy(bold = on) }
        }
        if (font != BundledFont.Mono) {
            ToggleButton(UiR.drawable.ic_format_italic_24, stringResource(R.string.viewer_style_italic), style.italic) { on ->
                onChange { it.copy(italic = on) }
            }
        }
    }
}

/** A [Choice] shown by its [icon]. */
@Composable
private fun IconChoice(@DrawableRes icon: Int, label: String, isChosen: Boolean, onSelect: () -> Unit) {
    Choice(label, selected = isChosen, onSelect = onSelect) {
        val tint = if (isChosen) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        BitmapIcon(icon, contentDescription = null, tint = tint)
    }
}

@get:StringRes
private val BundledFont.label: Int
    get() = when (this) {
        BundledFont.Sans -> R.string.viewer_font_sans
        BundledFont.Serif -> R.string.viewer_font_serif
        BundledFont.Mono -> R.string.viewer_font_mono
    }

@get:StringRes
private val TextAlignment.label: Int
    get() = when (this) {
        TextAlignment.Start -> R.string.viewer_align_start
        TextAlignment.Center -> R.string.viewer_align_center
        TextAlignment.End -> R.string.viewer_align_end
    }

@get:DrawableRes
private val TextAlignment.icon: Int
    get() = when (this) {
        TextAlignment.Start -> UiR.drawable.ic_format_align_left_24
        TextAlignment.Center -> UiR.drawable.ic_format_align_center_24
        TextAlignment.End -> UiR.drawable.ic_format_align_right_24
    }
