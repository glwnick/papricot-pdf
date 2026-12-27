// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlin.math.roundToInt

/** Test tag of the field a text box is written in. */
const val TEXT_BOX_FIELD_TAG: String = "text_box_field"

/**
 * The text boxes [typing] writes, over the pages of [state] (docs/adr/0042-text-boxes.md): the open one as a field that
 * takes the keyboard, kept above it, and those written but not yet in the page images as they were. Each is drawn where
 * and as its annotation will be, in the reading mode's [colors], with the callout's line as MuPDF draws it; [label] names
 * the field for TalkBack, and [placeholder] is shown in it while it is empty.
 */
@Composable
internal fun TextBoxes(state: DocumentCanvasState, typing: CanvasTyping, colors: PageColors?, label: String, placeholder: String) {
    // Boxes are placed from the canvas's top left, whichever way the screen's layout goes.
    Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        for (draft in typing.pending) TextBox(state, draft, draft.style, colors, editing = false, label, placeholder)
        typing.draft?.let { TextBox(state, it, typing.style, colors, editing = true, label, placeholder) }
    }
}

@Composable
private fun TextBox(
    state: DocumentCanvasState,
    draft: TextBoxDraft,
    style: TextBoxStyle,
    colors: PageColors?,
    editing: Boolean,
    label: String,
    placeholder: String,
) {
    val origin = state.screenPlaceOf(draft.page, Point(0f, 0f)) ?: return
    val place = BoxPlace(origin, state.pointScale(draft.page), draft.room(style), style)
    val paint = BoxPaint(style, colors)
    val keeps = draft.keeps(style)
    var height by remember(draft) { mutableFloatStateOf(0f) }
    CalloutLine(draft, style, place, colors)
    val density = LocalDensity.current
    Box(
        Modifier
            .absoluteOffset { IntOffset(place.left.roundToInt(), place.top.roundToInt()) }
            .width(with(density) { place.width.toDp() }),
        // Where it is on the page, whichever way the screen's layout goes.
        contentAlignment = when (keeps) {
            KeptSide.Left -> AbsoluteAlignment.TopLeft
            KeptSide.Middle -> Alignment.TopCenter
            KeptSide.Right -> AbsoluteAlignment.TopRight
        },
    ) {
        Box(
            Modifier
                .widthIn(min = with(density) { place.leastWidth.toDp() }, max = with(density) { place.width.toDp() })
                .onSizeChanged { size ->
                    height = size.height.toFloat()
                    draft.size = PageSize(size.width / place.scale, size.height / place.scale)
                }
                .boxFrame(place, paint, editing, density),
        ) {
            val textStyle = textStyleOf(style, place.scale, density, paint.text, keeps)
            if (editing) {
                Field(draft, textStyle, paint.text, label, placeholder)
            } else {
                BasicText(draft.text.text.toString(), style = textStyle)
            }
        }
    }
    if (editing) KeepInSight(state, place.top, place.top + height)
}

/**
 * Where a box goes on screen: its [room] on the page at [origin], [scale] pixels a point, starting [left] and [top] and
 * [width] wide, its text from its edges as its [style] says.
 */
private class BoxPlace(val origin: Offset, val scale: Float, val room: Rect, private val style: TextBoxStyle) {
    val left = origin.x + room.left * scale
    val top = origin.y + room.top * scale
    val width = room.width * scale
    val inset = style.inset * scale
    val insetLeft = style.insetLeft * scale
    val insetRight = style.insetRight * scale

    /** The narrowest a box is: a letter wide, inside its padding. */
    val leastWidth = style.fontSize * scale + insetLeft + insetRight
}

/** The colors a box in [style] is drawn in, in the reading mode's [colors]: its [text] and border, and its [fill]. */
private class BoxPaint(style: TextBoxStyle, private val colors: PageColors?) {
    private fun shown(color: Int) = Color(OPAQUE or (colors?.shown(color) ?: color))

    val text = shown(style.color).copy(alpha = style.opacity)
    val fill = style.fill?.let { shown(it).copy(alpha = style.opacity) }
    val border = style.borderWidth
}

/** [draft]'s callout line in [style], from what it points to to where it meets the box, as the annotation draws it. */
@Composable
private fun CalloutLine(draft: TextBoxDraft, style: TextBoxStyle, place: BoxPlace, colors: PageColors?) {
    val target = draft.callout ?: return
    val box = draft.shown(style) ?: return
    val filter = remember(colors) { colors?.let { ColorFilter.colorMatrix(ColorMatrix(it.matrix())) } }
    Box(Modifier.fillMaxSize().drawBehind { drawLook(calloutLook(box, target, style), place.origin, place.scale, filter) })
}

/**
 * A box's fill and border at [place] in [paint], at the screen's [density], with its text from two border widths in, and
 * twice that at the end, as MuPDF lays it out; while [editing] a box without a border, a dashed line shows where it is.
 */
private fun Modifier.boxFrame(place: BoxPlace, paint: BoxPaint, editing: Boolean, density: Density): Modifier {
    val inset = with(density) { place.inset.toDp() }
    val left = with(density) { place.insetLeft.toDp() }
    val right = with(density) { place.insetRight.toDp() }
    return this
        .then(paint.fill?.let { Modifier.background(it) } ?: Modifier)
        .borderOf(paint.border * place.scale, paint.text, editing, density)
        .absolutePadding(left = left, top = inset, right = right, bottom = inset)
}

/** The field [draft] is written in, focused with the keyboard as soon as it is placed. */
@Composable
private fun Field(draft: TextBoxDraft, textStyle: TextStyle, cursor: Color, label: String, placeholder: String) {
    val focus = remember(draft) { FocusRequester() }
    var asked by remember(draft) { mutableStateOf(false) }
    BasicTextField(
        state = draft.text,
        modifier = Modifier
            // As wide as its text: a text field's own least width is ten letters'.
            .widthIn(min = 1.dp)
            .testTag(TEXT_BOX_FIELD_TAG)
            .semantics { contentDescription = label }
            .focusRequester(focus)
            // A focus request made while the field composes can be lost; once it is placed, it is not.
            .onPlaced {
                if (!asked) {
                    asked = true
                    focus.requestFocus()
                }
            },
        textStyle = textStyle,
        lineLimits = TextFieldLineLimits.MultiLine(),
        cursorBrush = SolidColor(cursor.copy(alpha = 1f)),
        decorator = { field ->
            Box {
                if (draft.text.text.isEmpty()) {
                    BasicText(
                        placeholder,
                        style = textStyle.copy(color = cursor.copy(alpha = PLACEHOLDER_ALPHA))
                    )
                }
                field()
            }
        },
    )
}

/**
 * Scrolls the document while the box's [bottom], in pixels down the canvas, is under what covers it, as the keyboard
 * and the tool bar on it do; a box grown too high for the room in between scrolls no further than its [top] at the top.
 */
@Composable
internal fun KeepInSight(state: DocumentCanvasState, top: Float, bottom: Float) {
    val margin = with(LocalDensity.current) { SIGHT_MARGIN.toPx() }
    val viewport = state.viewport
    LaunchedEffect(viewport, bottom) {
        val covered = minOf(bottom + margin - viewport.clearBottom, top - margin - viewport.topPadding)
        if (covered > 0f) {
            val _ = state.scrollBy(0f, covered)
        }
    }
}

/** A border [width] pixels wide in [color]; while [editing] a box without one, a dashed line to show where it is. */
private fun Modifier.borderOf(width: Float, color: Color, editing: Boolean, density: Density): Modifier = when {
    width > 0f -> border(with(density) { width.toDp() }, color)
    editing -> drawBehind {
        val line = EDIT_OUTLINE.toPx()
        drawRect(
            color.copy(alpha = OUTLINE_ALPHA),
            topLeft = Offset(line / 2, line / 2),
            size = Size(size.width - line, size.height - line),
            style = Stroke(width = line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(DASH.toPx(), DASH.toPx()))),
        )
    }
    else -> this
}

/**
 * Text in [style] at [scale] pixels a point, as the engine lays it out: lines as high as the style says with the text in
 * their middle, in the direction the text starts in, from its start, or on the page at the side it [keeps].
 */
@Composable
private fun textStyleOf(style: TextBoxStyle, scale: Float, density: Density, color: Color, keeps: KeptSide): TextStyle {
    val size: TextUnit = (style.fontSize * scale / (density.density * density.fontScale)).sp
    return TextStyle(
        color = color,
        fontSize = size,
        lineHeight = size * style.lineHeight,
        fontFamily = style.page?.let { pageFontFamily(it) } ?: FontFamily.SansSerif,
        textAlign = when {
            style.page == null -> TextAlign.Start
            keeps == KeptSide.Left -> TextAlign.Left
            keeps == KeptSide.Middle -> TextAlign.Center
            else -> TextAlign.Right
        },
        textDirection = TextDirection.Content,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
}

/** Whether [text] starts right to left, as its first character with a direction of its own is written; null without one. */
internal fun startsRightToLeft(text: CharSequence): Boolean? {
    for (c in text) {
        when (Character.getDirectionality(c)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            else -> Unit
        }
    }
    return null
}

private const val OPAQUE = -0x1000000

private const val PLACEHOLDER_ALPHA = 0.5f
private const val OUTLINE_ALPHA = 0.6f
private val EDIT_OUTLINE: Dp = 1.dp
private val DASH: Dp = 4.dp
private val SIGHT_MARGIN: Dp = 16.dp
