// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.settings.CustomColors
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingMode
import eu.gn33.papricot.feature.viewer.canvas.PageColors
import kotlin.math.ceil
import kotlin.math.max

/** Test tag of the reading mode sheet. */
internal const val READING_MODE_SHEET_TAG: String = "reading_mode_sheet"

/**
 * How pages are colored for reading (ADR 0025): the document's own colors, night, sepia, or paper and text colors of the
 * reader's choice. Each change applies at once, so the reader sees it behind the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingModeSheet(colors: ReadingColors, onChange: ((ReadingColors) -> ReadingColors) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(READING_MODE_SHEET_TAG),
        // Hidden until shown, then only fully open: no half-open stop.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // The sheet reaches the bottom edge, and its content keeps clear of the navigation bar itself: with the default,
        // the sheet stops above the bar and leaves there a strip of its scrim, too small a target to tap.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.viewer_reading_mode),
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Column(Modifier.selectableGroup()) {
                for (mode in ReadingMode.entries) {
                    ModeRow(mode, PageColors.of(colors.copy(mode = mode)), selected = mode == colors.mode) {
                        onChange { it.copy(mode = mode) }
                    }
                }
            }
            if (colors.mode == ReadingMode.Custom) {
                CustomChoices(
                    colors.custom ?: PageColors.DEFAULT_CUSTOM
                ) { change -> onChange { it.copy(custom = change(it.custom ?: PageColors.DEFAULT_CUSTOM)) } }
            }
            Text(
                text = stringResource(R.string.viewer_reading_pictures),
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A mode to choose, with a sample of its [colors] (none for the document's own, which shows as white paper). */
@Composable
private fun ModeRow(mode: ReadingMode, colors: PageColors?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row is the control; the button only shows its state.
        RadioButton(selected = selected, onClick = null)
        Text(
            stringResource(mode.label),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
        Sample(paper = Color(colors?.paper ?: WHITE), ink = Color(colors?.ink ?: BLACK))
    }
}

/** "Aa" in [ink] on [paper]: what text looks like in a mode. Decoration only, as the row says which mode it is. */
@Composable
private fun Sample(paper: Color, ink: Color) {
    Box(
        modifier = Modifier
            // At least this size, and larger with large text, which it keeps room around.
            .defaultMinSize(minWidth = 48.dp, minHeight = 32.dp)
            .background(paper, SAMPLE_SHAPE)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, SAMPLE_SHAPE)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.viewer_reading_sample),
            color = ink,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** The colors of the custom mode: paper and text, each from a row of swatches, with a word when they are hard to tell apart. */
@Composable
private fun CustomChoices(custom: CustomColors, onChange: ((CustomColors) -> CustomColors) -> Unit) {
    Swatches(R.string.viewer_reading_paper, PAPERS, chosen = custom.paper) { paper -> onChange { it.copy(paper = paper) } }
    Swatches(R.string.viewer_reading_ink, INKS, chosen = custom.ink) { ink -> onChange { it.copy(ink = ink) } }
    if (PageColors.contrast(custom.paper, custom.ink) < MIN_CONTRAST) {
        Text(
            text = stringResource(R.string.viewer_reading_low_contrast),
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun Swatches(@StringRes title: Int, swatches: List<Swatch>, chosen: Int, onChoose: (Int) -> Unit) {
    Text(
        text = stringResource(title),
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .padding(top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        // As many to a row as fit, in rows of the same length, so the swatches line up in columns.
        val fit = max(1, ((maxWidth + SWATCH_GAP) / (SWATCH_SIZE + SWATCH_GAP)).toInt())
        val rows = ceil(swatches.size / fit.toFloat()).toInt()
        val perRow = ceil(swatches.size / rows.toFloat()).toInt()
        Column(Modifier.selectableGroup()) {
            for (row in swatches.chunked(perRow)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (swatch in row) {
                        val name = stringResource(swatch.name)
                        SwatchButton(swatch.color, selected = swatch.color == chosen, name) { onChoose(swatch.color) }
                    }
                    // A short last row keeps its swatches in the columns above.
                    repeat(perRow - row.size) { Spacer(Modifier.size(SWATCH_SIZE)) }
                }
            }
        }
    }
}

/**
 * A circle of [color] to choose, 48 dp to touch. The chosen one has a check in it and a ring around it, so it does not
 * depend on color alone.
 */
@Composable
private fun SwatchButton(argb: Int, selected: Boolean, name: String, onSelect: () -> Unit) {
    val ring = MaterialTheme.colorScheme.primary
    val hairline = MaterialTheme.colorScheme.outlineVariant
    val color = Color(argb)
    // The check in the color that shows on the swatch.
    val check = if (PageColors.luminance(argb) > CHECK_LUMINANCE) Color.Black else Color.White
    Box(
        modifier = Modifier
            .size(SWATCH_SIZE)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(40.dp)) {
            val radius = size.minDimension / 2
            if (selected) drawCircle(ring, radius = radius - RING_WIDTH.toPx() / 2, style = Stroke(RING_WIDTH.toPx()))
            val inner = radius - (RING_WIDTH + RING_GAP).toPx()
            drawCircle(color, radius = inner)
            drawCircle(hairline, radius = inner, style = Stroke(1.dp.toPx()))
            if (selected) {
                val unit = inner / 2
                val path = Path().apply {
                    moveTo(center.x - unit * CHECK_LEFT, center.y)
                    lineTo(center.x - unit * CHECK_BOTTOM_X, center.y + unit * CHECK_BOTTOM_Y)
                    lineTo(center.x + unit * CHECK_RIGHT_X, center.y - unit * CHECK_RIGHT_Y)
                }
                drawPath(path, check, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private val ReadingMode.label: Int
    get() = when (this) {
        ReadingMode.Original -> R.string.viewer_reading_original
        ReadingMode.Night -> R.string.viewer_reading_night
        ReadingMode.Sepia -> R.string.viewer_reading_sepia
        ReadingMode.Custom -> R.string.viewer_reading_custom
    }

/** A color to choose and its [name] for TalkBack. */
private class Swatch(val color: Int, @StringRes val name: Int)

private val PAPERS = listOf(
    Swatch(0xFFFFFFFF.toInt(), R.string.viewer_color_white),
    Swatch(0xFFFBF5E6.toInt(), R.string.viewer_color_cream),
    Swatch(0xFFE6E6E6.toInt(), R.string.viewer_color_light_gray),
    Swatch(0xFFE4F0E2.toInt(), R.string.viewer_color_pale_green),
    Swatch(0xFFE3EDF7.toInt(), R.string.viewer_color_pale_blue),
    Swatch(0xFF2B2F36.toInt(), R.string.viewer_color_slate),
    Swatch(0xFF12203A.toInt(), R.string.viewer_color_navy),
    Swatch(0xFF000000.toInt(), R.string.viewer_color_black),
)

private val INKS = listOf(
    Swatch(0xFF000000.toInt(), R.string.viewer_color_black),
    Swatch(0xFF333333.toInt(), R.string.viewer_color_dark_gray),
    Swatch(0xFF4A3626.toInt(), R.string.viewer_color_brown),
    Swatch(0xFF1B2A49.toInt(), R.string.viewer_color_dark_blue),
    Swatch(0xFFD0D0D0.toInt(), R.string.viewer_color_light_gray),
    Swatch(0xFFFFFFFF.toInt(), R.string.viewer_color_white),
    Swatch(0xFFFFC870.toInt(), R.string.viewer_color_amber),
    Swatch(0xFFA6E3A1.toInt(), R.string.viewer_color_light_green),
)

private val SAMPLE_SHAPE = RoundedCornerShape(8.dp)
private val RING_WIDTH = 2.dp
private val RING_GAP = 2.dp

/** A swatch's size, which is also its touch target, and the least room between two in a row. */
private val SWATCH_SIZE = 48.dp
private val SWATCH_GAP = 4.dp

/** WCAG AA for body text. */
private const val MIN_CONTRAST = 4.5f

/** Above this luminance a swatch is light, and its check black. */
private const val CHECK_LUMINANCE = 0.4

private const val WHITE = 0xFFFFFFFF.toInt()
private const val BLACK = 0xFF000000.toInt()

// The check's corners, in halves of the swatch's radius from its middle.
private const val CHECK_LEFT = 0.55f
private const val CHECK_BOTTOM_X = 0.15f
private const val CHECK_BOTTOM_Y = 0.4f
private const val CHECK_RIGHT_X = 0.6f
private const val CHECK_RIGHT_Y = 0.45f
