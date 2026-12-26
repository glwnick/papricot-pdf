// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.gn33.papricot.core.model.FieldAlignment
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.ui.PrivateKeyboard
import kotlin.math.roundToInt

/** Test tag of the text field a form field is filled in with. */
const val FORM_FIELD_EDITOR_TAG: String = "form_field_editor"

/**
 * A text field of a form being filled in on [page] (docs/adr/0050-fill-mode.md): its [widget] as it was read, and what
 * the reader writes in it, starting from the field's value.
 */
@Stable
class FieldDraft(page: Int, val widget: FormWidget) {
    /** Its page now, which moves as pages do. */
    var page: Int by mutableIntStateOf(page)
        internal set

    val text: TextFieldState = TextFieldState(widget.value)

    /** What the field holds now. */
    val value: String get() = text.text.toString()

    /** Whether the reader changed what the field holds. */
    val changed: Boolean get() = value != widget.value
}

/**
 * Filling in text fields on the pages: the [open] one takes the keyboard, and those [pending], filled in but not yet in
 * the page images, are drawn as they were written until they are. [onNext] goes on to the next field, as the keyboard's
 * Next does; [label] names a field for TalkBack while it has no label of its own.
 */
@Stable
class CanvasFilling(val open: FieldDraft?, val pending: List<FieldDraft>, val label: String, val onNext: () -> Unit)

/**
 * The fields [filling] fills in, over the pages of [state]: each where its widget is, its old text covered with the
 * paper, in the reading mode's [colors], and its text where the engine will write it, as large, aligned and padded as the
 * widget's default appearance says, as MuPDF lays out a field's text (`pdf-appearance.c`): a comb field's characters one
 * in each box.
 */
@Composable
internal fun FieldEditors(state: DocumentCanvasState, filling: CanvasFilling, colors: PageColors?) {
    val measurer = rememberTextMeasurer()
    // Fields lie on the page, which has no layout direction: they are placed from the canvas's top left and laid out
    // left to right whichever way the screen's layout goes (their text takes its own direction, and alignments are the
    // page's), or a line in a right-to-left layout scrolls from the right, past room kept there for the cursor.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            for (draft in filling.pending) FieldText(state, draft, colors, measurer, filling, editing = false)
            filling.open?.let { FieldText(state, it, colors, measurer, filling, editing = true) }
        }
    }
}

@Composable
private fun FieldText(
    state: DocumentCanvasState,
    draft: FieldDraft,
    colors: PageColors?,
    measurer: TextMeasurer,
    filling: CanvasFilling,
    editing: Boolean,
) {
    val origin = state.screenPlaceOf(draft.page, Point(0f, 0f)) ?: return
    val density = LocalDensity.current
    val place = FieldPlace(draft.widget, state.pointScale(draft.page))
    val paper = Color(OPAQUE or (colors?.paper ?: WHITE))
    val ink = Color(OPAQUE or (colors?.shown(draft.widget.text.color) ?: draft.widget.text.color))
    val bounds = draft.widget.bounds
    val top = origin.y + bounds.top * place.scale
    val bottom = origin.y + bounds.bottom * place.scale
    // The box of the text's lines, unturned, in the middle of the widget, then turned as the engine turns its text.
    val left = origin.x + bounds.left * place.scale + (bounds.width * place.scale - place.width) / 2
    val lineTop = top + (bounds.height * place.scale - place.height) / 2
    val style = place.textStyle(draft.value, measurer, density, ink)
    // The text's first baseline where the engine writes it.
    val textTop = place.firstBaseline(style, density) - measurer.measure(PROBE, style).firstBaseline
    fun dp(pixels: Float) = with(density) { pixels.toDp() }
    Box(
        Modifier
            .absoluteOffset { IntOffset(left.roundToInt(), lineTop.roundToInt()) }
            // As large as the field, even wider than the screen (zoomed in, or turned), from where it is placed.
            .wrapContentSize(AbsoluteAlignment.TopLeft, unbounded = true)
            .size(dp(place.width), dp(place.height))
            .graphicsLayer { rotationZ = -draft.widget.text.rotation.toFloat() }
            .then(if (editing) Modifier.outlined(onPaperColor()) else Modifier),
    ) {
        // The old text the page image shows is covered inside the border, as the engine writes the new one there.
        Box(
            Modifier.fillMaxSize().absolutePadding(dp(place.border), dp(place.border), dp(place.border), dp(place.border)).background(paper)
        )
        val text = Modifier.absoluteOffset(dp(place.padding), dp(textTop)).width(dp(place.innerWidth))
        if (editing) {
            Editor(draft, style, ink, filling, place, text)
        } else {
            BasicText(shownText(draft), text, style = style, maxLines = if (place.multiline) Int.MAX_VALUE else 1)
        }
    }
    if (editing) KeepInSight(state, top, bottom)
}

/** An outline in [color] just outside the element, so it covers none of the field's text. */
private fun Modifier.outlined(color: Color): Modifier = drawWithContent {
    drawContent()
    val width = EDIT_OUTLINE.toPx()
    drawRect(color, Offset(-width / 2, -width / 2), Size(size.width + width, size.height + width), style = Stroke(width))
}

/** What a field filled in shows: its text, but a password's only as dots. */
private fun shownText(draft: FieldDraft): String =
    if (draft.widget.flags.password) PASSWORD_DOT.toString().repeat(draft.value.codePointCount(0, draft.value.length)) else draft.value

/**
 * The text field [draft] is filled in with, focused with the keyboard as soon as it is placed: one line or several, at
 * most as many characters as the field takes, with the keyboard for what it holds; a password is never shown nor learned.
 */
@Composable
private fun Editor(draft: FieldDraft, style: TextStyle, cursor: Color, filling: CanvasFilling, place: FieldPlace, modifier: Modifier) {
    val widget = draft.widget
    val focus = remember(draft) { FocusRequester() }
    var asked by remember(draft) { mutableStateOf(false) }
    val label = widget.label.ifBlank { widget.name.ifBlank { filling.label } }
    val field = modifier
        .testTag(FORM_FIELD_EDITOR_TAG)
        .semantics { contentDescription = label }
        .focusRequester(focus)
        // A focus request made while the field composes can be lost; once it is placed, it is not.
        .onPlaced {
            if (!asked) {
                asked = true
                focus.requestFocus()
            }
        }
    val input = remember(widget) { FieldInput(widget) }
    val keyboard = keyboardOf(widget)
    val next = KeyboardActionHandler { filling.onNext() }
    val brush = SolidColor(cursor)
    if (widget.flags.password) {
        PrivateKeyboard {
            BasicSecureTextField(
                state = draft.text,
                modifier = field,
                inputTransformation = input,
                textStyle = style,
                keyboardOptions = keyboard,
                onKeyboardAction = next,
                cursorBrush = brush,
                textObfuscationMode = TextObfuscationMode.Hidden,
                textObfuscationCharacter = PASSWORD_DOT,
            )
        }
    } else {
        BasicTextField(
            state = draft.text,
            modifier = field,
            inputTransformation = input,
            textStyle = style,
            keyboardOptions = keyboard,
            onKeyboardAction = next,
            lineLimits = if (place.multiline) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.SingleLine,
            cursorBrush = brush,
        )
    }
}

/** The keyboard for what [widget] holds: numbers, a phone number, a password, or text; Next ends one line and goes on to the next field. */
internal fun keyboardOf(widget: FormWidget): KeyboardOptions = KeyboardOptions(
    keyboardType = when {
        widget.flags.password -> KeyboardType.Password
        widget.format == TextFormat.Number -> KeyboardType.Decimal
        // Postal codes, phone and social security numbers: digits with their separators.
        widget.format == TextFormat.Special -> KeyboardType.Phone
        else -> KeyboardType.Text
    },
    autoCorrectEnabled = !widget.flags.password && widget.format == TextFormat.None,
    imeAction = if (widget.flags.multiline) ImeAction.Default else ImeAction.Next,
)

/**
 * What a field takes as it is typed in: one line, unless it has several, and at most its maximum length in characters
 * (code points, as the engine counts them). What goes beyond is cut from the end of what was typed or pasted; a value
 * longer than that already, from the file, can be shortened, but grows no longer.
 */
internal class FieldInput(private val widget: FormWidget) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (!widget.flags.multiline) {
            var index = indexOfLineBreak(asCharSequence())
            while (index >= 0) {
                replace(index, index + 1, " ")
                index = indexOfLineBreak(asCharSequence())
            }
        }
        if (widget.maxLength > 0) keepWithin(maxOf(widget.maxLength, codePoints(originalText)))
    }

    /** Cuts what goes beyond [limit] characters from the end of the last change, or takes back every change if that is not enough. */
    private fun TextFieldBuffer.keepWithin(limit: Int) {
        var over = codePoints(asCharSequence()) - limit
        if (over <= 0) return
        val last = changes.changeCount - 1
        if (last < 0) return revertAllChanges()
        val added = changes.getRange(last)
        val text = asCharSequence()
        var start = added.max
        while (over > 0 && start > added.min) {
            start = Character.offsetByCodePoints(text, start, -1)
            over--
        }
        if (over > 0) revertAllChanges() else replace(start, added.max, "")
    }

    private fun codePoints(text: CharSequence): Int = Character.codePointCount(text, 0, text.length)

    private fun indexOfLineBreak(text: CharSequence): Int = text.indexOfFirst { it == '\n' || it == '\r' }
}

/**
 * Where [widget]'s text goes on screen, [scale] pixels a point: inside its border, from twice its width in, as MuPDF
 * writes a field's appearance, in a box as wide as its lines run ([width], [height]: across the widget, or along it when
 * its text is turned a quarter turn).
 */
private class FieldPlace(private val widget: FormWidget, val scale: Float) {
    private val sideways = widget.text.rotation % HALF_TURN != 0
    val width = (if (sideways) widget.bounds.height else widget.bounds.width) * scale
    val height = (if (sideways) widget.bounds.width else widget.bounds.height) * scale
    val multiline = widget.flags.multiline

    /** A comb's characters go one in each box across the whole widget, without padding. */
    private val comb = widget.flags.comb && widget.maxLength > 0 && !multiline
    val border = widget.text.borderWidth * scale

    /** How far in from the widget's edges the text is: twice the border, or nothing for a comb. */
    val padding = if (comb) 0f else 2 * border
    val innerWidth = (width - 2 * padding).coerceAtLeast(0f)
    private val innerHeight = (height - 2 * padding).coerceAtLeast(0f)

    /**
     * Where MuPDF puts the first baseline of text in [style], down from the widget's top: one line in the middle of the
     * room inside the padding, 0.8 of its size below its top; several from the top, each 1.116 times its size lower.
     */
    fun firstBaseline(style: TextStyle, density: Density): Float {
        val size = with(density) { style.fontSize.toPx() }
        return padding + if (multiline) MULTILINE_LEADING * size else (innerHeight - size) / 2 + ONE_LINE_BASELINE * size
    }

    /** [text] in [color], as large as the widget writes it and from its side, in pixels at [density]. */
    fun textStyle(text: String, measurer: TextMeasurer, density: Density, color: Color): TextStyle {
        val family = if (comb) FontFamily.Monospace else FontFamily.SansSerif
        val pixels = fontPixels(text, family, measurer)
        val base = textStyleOf(pixels, density, color, family, if (multiline) MULTILINE_LEADING else 1f)
        if (!comb) return base.copy(textAlign = alignOf(widget.text.alignment))
        // One character in the middle of each of the comb's boxes.
        val cell = innerWidth / widget.maxLength
        val advance = measurer.measure("0", base).size.width.toFloat()
        val gap = (cell - advance).coerceAtLeast(0f)
        return base.copy(letterSpacing = spOf(gap, density), textIndent = TextIndent(firstLine = spOf(gap / 2, density)))
    }

    /**
     * How high the text is, in pixels: the widget's size, or with none (0) 12 points for several lines and, for one line,
     * as large as fits the width, but no higher than the widget inside its padding.
     */
    private fun fontPixels(text: String, family: FontFamily, measurer: TextMeasurer): Float {
        val size = widget.text.fontSize
        if (size > 0f || multiline) return (if (size > 0f) size else AUTO_MULTILINE) * scale
        if (text.isEmpty()) return minOf(AUTO_MULTILINE * scale, innerHeight)
        val reference =
            TextStyle(fontSize = REFERENCE.sp, fontFamily = family, platformStyle = PlatformTextStyle(includeFontPadding = false))
        val measured = measurer.measure(text, reference, softWrap = false, maxLines = 1, density = Density(1f)).size.width
        val fit = if (measured > 0) innerWidth * REFERENCE / measured else AUTO_MULTILINE * scale
        return minOf(fit, innerHeight)
    }
}

/** Text [pixels] high in [color] and [family], its lines [leading] times as high, from the side its text starts on. */
private fun textStyleOf(pixels: Float, density: Density, color: Color, family: FontFamily, leading: Float): TextStyle {
    val size = spOf(pixels, density)
    return TextStyle(
        color = color,
        fontSize = size,
        lineHeight = size * leading,
        fontFamily = family,
        textDirection = TextDirection.Content,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
}

private fun spOf(pixels: Float, density: Density) = (pixels / (density.density * density.fontScale)).sp

/** The side of the widget a field's text keeps, as PDF's quadding says: left, centered or right, on the page. */
private fun alignOf(alignment: FieldAlignment): TextAlign = when (alignment) {
    FieldAlignment.Start -> TextAlign.Left
    FieldAlignment.Center -> TextAlign.Center
    FieldAlignment.End -> TextAlign.Right
}

private const val OPAQUE = -0x1000000
private const val HALF_TURN = 180
private const val WHITE = 0xFFFFFF
private const val PASSWORD_DOT = '\u2022'

/** MuPDF's size for text as large as fits, on several lines, in points; and its line height for them, in ems. */
private const val AUTO_MULTILINE = 12f
private const val MULTILINE_LEADING = 1.116f

/** Where MuPDF puts the baseline of one line, in ems below its top. */
private const val ONE_LINE_BASELINE = 0.8f

/** Text measured for the place of a first baseline, which is the same for any text in one style. */
private const val PROBE = "H"

/** The size text is measured at to find how large it fits, in pixels. */
private const val REFERENCE = 100f
private val EDIT_OUTLINE: Dp = 2.dp
