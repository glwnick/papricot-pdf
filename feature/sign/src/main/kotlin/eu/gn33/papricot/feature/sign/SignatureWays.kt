// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.ui.LinedButton
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the pad a signature is drawn on. */
internal const val PAD_TAG: String = "signature_pad"

@Composable
internal fun Drawing(draft: SignatureDraft) {
    val hint = stringResource(R.string.sign_draw_hint)
    val pad = stringResource(R.string.sign_pad)
    Box(Modifier.pad(), contentAlignment = Alignment.Center) {
        if (draft.strokes.isEmpty()) {
            Text(
                hint,
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = HINT_ON_PAPER,
                textAlign = TextAlign.Center,
            )
        }
        AndroidView(
            factory = ::SignaturePadView,
            modifier = Modifier
                .fillMaxSize()
                // A stroke started at the screen's edge is not Android's back gesture.
                .systemGestureExclusion()
                .testTag(PAD_TAG)
                .semantics { contentDescription = pad },
            update = { view ->
                view.color = draft.color.rgb
                view.onDrawn = draft::addStroke
                view.strokes = draft.strokes
            },
        )
    }
    Row(
        Modifier
            .widthIn(max = PAD_WIDTH)
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InkColors(draft, Modifier.weight(1f))
        PlainButton(onClick = draft::undoStroke, enabled = draft.strokes.isNotEmpty()) { Text(stringResource(UiR.string.ui_undo)) }
        PlainButton(onClick = draft::clearStrokes, enabled = draft.strokes.isNotEmpty()) { Text(stringResource(R.string.sign_clear)) }
    }
}

@Composable
internal fun Typing(draft: SignatureDraft) {
    OutlinedTextField(
        value = draft.text,
        onValueChange = draft::type,
        label = { Text(stringResource(R.string.sign_type_label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false),
        modifier = Modifier
            .widthIn(max = PAD_WIDTH)
            .fillMaxWidth(),
    )
    InkColors(
        draft,
        Modifier
            .widthIn(max = PAD_WIDTH)
            .fillMaxWidth()
            .padding(top = 8.dp),
    )
    val sample = draft.text.trim().ifEmpty { stringResource(R.string.sign_type_sample) }
    Column(
        Modifier
            .padding(top = 8.dp)
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (handwriting in Handwriting.entries) HandwritingChoice(draft, handwriting, sample)
    }
}

/** [sample] in one of the fonts, on paper; the chosen one has a frame in `primary`. */
@Composable
private fun HandwritingChoice(draft: SignatureDraft, handwriting: Handwriting, sample: String) {
    val selected = draft.handwriting == handwriting
    val font = remember(handwriting) { FontFamily(Font(handwriting.font)) }
    Box(
        Modifier
            .widthIn(max = PAD_WIDTH)
            .fillMaxWidth()
            .height(SAMPLE_HEIGHT)
            .paper(chosen = selected)
            .selectable(selected, role = Role.RadioButton, onClick = { draft.handwriting = handwriting })
            .semantics { contentDescription = handwriting.title }
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            sample,
            style = TextStyle(fontFamily = font, fontSize = 36.sp, color = Color(OPAQUE or draft.color.rgb)),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun Importing(draft: SignatureDraft, onPick: () -> Unit) {
    val found = draft.found
    val image = remember(found) {
        found?.let { pixels ->
            createBitmap(pixels.width, pixels.height)
                .apply { setPixels(pixels.argb, 0, pixels.width, 0, 0, pixels.width, pixels.height) }
                .asImageBitmap()
        }
    }
    Box(Modifier.pad(), contentAlignment = Alignment.Center) {
        if (image == null) {
            Text(
                stringResource(R.string.sign_picture_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = HINT_ON_PAPER,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            Image(
                image,
                contentDescription = stringResource(R.string.sign_picture_found),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentScale = ContentScale.Fit,
            )
        }
    }
    draft.problem?.let {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .widthIn(max = PAD_WIDTH)
                .fillMaxWidth()
                .padding(top = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (found != null || draft.problem == R.string.sign_picture_empty) Strength(draft)
    LinedButton(onClick = onPick, enabled = !draft.reading, modifier = Modifier.padding(top = 8.dp)) {
        Text(stringResource(if (found == null) R.string.sign_picture_choose else R.string.sign_picture_choose_another))
    }
}

/** How much of the picture's background goes, applied once the thumb is let go. */
@Composable
private fun Strength(draft: SignatureDraft) {
    val state = remember(draft) { SliderState(value = draft.strength) }
    val label = stringResource(R.string.sign_picture_strength)
    Column(
        Modifier
            .widthIn(max = PAD_WIDTH)
            .fillMaxWidth()
            .padding(top = 16.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(
            state = state,
            onValueChange = { state.value = it },
            onValueChangeFinished = { draft.changeStrength(state.value) },
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

/** The ink's colors as dots 32 dp wide, 48 dp to touch; the chosen one has a ring. */
@Composable
private fun InkColors(draft: SignatureDraft, modifier: Modifier = Modifier) {
    Row(modifier.selectableGroup()) {
        for (color in InkColor.entries) {
            val label = stringResource(color.title)
            val selected = draft.color == color
            val ring = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .selectable(selected, role = Role.RadioButton, onClick = { draft.chooseColor(color) })
                    .semantics { contentDescription = label }
                    .padding(4.dp)
                    .border(2.dp, ring, CircleShape)
                    .padding(4.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .background(Color(OPAQUE or color.rgb), CircleShape),
            )
        }
    }
}

/** The paper a signature is made on: [PAD_HEIGHT] high, as wide as the screen up to [PAD_WIDTH]. */
@Composable
private fun Modifier.pad() = this
    .widthIn(max = PAD_WIDTH)
    .fillMaxWidth()
    .height(PAD_HEIGHT)
    .paper()

/** Gray that reads well on white paper, which is white in both themes. */
private val HINT_ON_PAPER = Color(0xFF5F5F5F)
private val PAD_WIDTH = 560.dp
private val PAD_HEIGHT = 200.dp
private val SAMPLE_HEIGHT = 72.dp
private const val OPAQUE = -0x1000000
