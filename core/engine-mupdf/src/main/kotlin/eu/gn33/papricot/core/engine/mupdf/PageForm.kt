// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.PDFWidget
import eu.gn33.papricot.core.model.ChoiceOption
import eu.gn33.papricot.core.model.FieldAlignment
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FieldText
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.model.WidgetId
import kotlin.math.roundToInt
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Reads the form widgets of one PDF page (docs/adr/0049-forms-in-the-engine.md), in page coordinates as
 * [PageAnnotations] gives them. A widget's id is the number of its object in the file; one without an object of its own
 * cannot be named, so it is not reported, nor is a hidden one. Called under the document lock.
 */
internal class PageForm(val page: PDFPage, private val origin: FitzRect = page.bounds) {
    /** How far the page is turned clockwise when shown (`/Rotate`, inherited). */
    private val pageRotation: Int by lazy {
        page.getObject().using { it.getInheritable(ROTATE).using { rotate -> if (rotate.isNumber) rotate.asInteger() else 0 } }
    }

    /**
     * The reported widgets, the page's first [limit], in the order a reader goes through them ([TabOrder]); one too large
     * to report is left out.
     */
    fun read(limit: Int): List<FormWidget> = withWidgets { widgets ->
        val read = widgets.asSequence().mapNotNull { widget -> widgetOf(widget)?.let { widget to it } }.take(limit).toList()
        TabOrder(page).of(read.map { it.first }, read.map { it.second.bounds }).map { read[it].second }
    }

    /** Runs [block] with the reported widget [id], or throws [IllegalArgumentException] if there is none. */
    fun <T> withWidget(id: WidgetId, block: (PDFWidget) -> T): T = withWidgets { widgets ->
        block(requireNotNull(widgets.firstOrNull { idOf(it) == id }) { "No widget $id on this page" })
    }

    /** The rows of the list box [id] as MuPDF draws them; null for a widget without a usable rectangle. */
    fun rowsOf(id: WidgetId): ListRows? = withWidget(id, ::rowsOf)

    /** The rows of the list box [widget] as MuPDF draws them, in its appearance's space; null without a usable rectangle. */
    fun rowsOf(widget: PDFWidget): ListRows? = widget.getObject().using { dictionary ->
        val rect = PdfBox.of(dictionary.get("Rect").using { it.numbers() }) ?: return@using null
        val sideways = Math.floorMod(widgetRotationOf(widget), HALF_TURN) == QUARTER
        val top = dictionary.getInheritable("TI").using { if (it.isNumber) it.asInteger().coerceAtLeast(0) else 0 }
        ListRows(
            width = if (sideways) rect.height else rect.width,
            height = if (sideways) rect.width else rect.height,
            border = widget.borderWidth.takeIf { it.isFinite() && it > 0f } ?: 0f,
            fontSize = widget.defaultAppearance?.size?.takeIf { it.isFinite() && it > 0f } ?: 0f,
            topIndex = top,
        )
    }

    /** The reported widget [id] as [FormWidget]; throws [IllegalArgumentException] if there is none. */
    fun widget(id: WidgetId): FormWidget = withWidget(id) { requireNotNull(widgetOf(it)) { "Widget $id cannot be reported" } }

    private fun <T> withWidgets(block: (List<PDFWidget>) -> T): T {
        val widgets = page.widgets.orEmpty().toList()
        try {
            return block(widgets.filter { it.flags and (PDFAnnotation.IS_HIDDEN or PDFAnnotation.IS_NO_VIEW) == 0 })
        } finally {
            widgets.forEach { it.destroy() }
        }
    }

    /** What [widget] shows and holds; null if it has no id, no usable rectangle, or is too large to report. */
    private fun widgetOf(widget: PDFWidget): FormWidget? {
        val id = idOf(widget) ?: return null
        val bounds = widget.rect.toModelOrNull(origin) ?: return null
        val kind = kindOf(widget.fieldType) ?: return null
        val held = heldBy(widget, kind)
        val name = widget.name.orEmpty()
        val label = FormValues.labelOf(widget)
        if (held.options.size > FormWidget.MAX_OPTIONS || name.length + label.length + held.length > FormWidget.MAX_TEXT) return null
        return FormWidget(
            id = id,
            bounds = bounds,
            kind = kind,
            name = name,
            label = label,
            value = held.value,
            onState = held.onState,
            options = held.options,
            flags = flagsOf(widget.fieldFlags, kind),
            maxLength = if (kind == FieldKind.Text) widget.maxLen.coerceAtLeast(0) else 0,
            format = if (held.datePattern.isNotEmpty()) TextFormat.Date else formatOf(widget, kind),
            text = if (kind == FieldKind.Text || kind == FieldKind.ComboBox) textOf(widget) else FieldText(),
            chosen = held.chosen,
            datePattern = held.datePattern,
            isSigned = kind == FieldKind.Signature && widget.isSigned,
        )
    }

    /** What [widget], of [kind], holds and offers. */
    private fun heldBy(widget: PDFWidget, kind: FieldKind): Held {
        val options = if (kind == FieldKind.ComboBox || kind == FieldKind.ListBox) FormValues.optionsOf(widget) else emptyList()
        if (kind == FieldKind.ListBox) {
            val chosen = FormValues.chosenOf(widget, options)
            return Held(chosen.firstOrNull().orEmpty(), null, options, chosen)
        }
        val (value, onState) = valueOf(widget, kind)
        val datePattern = if (kind == FieldKind.Text) FieldScripts.datePatternOf(widget) else ""
        return Held(value, onState, options, datePattern = datePattern)
    }

    /** A field's [value], the [onState] of a button, the [options] of a choice, those [chosen] and a [datePattern]. */
    private class Held(
        val value: String,
        val onState: String?,
        val options: List<ChoiceOption>,
        val chosen: List<String> = emptyList(),
        val datePattern: String = "",
    ) {
        /** Their characters together, which [FormWidget.MAX_TEXT] bounds with the name and label. */
        val length: Int = value.length + (onState?.length ?: 0) + options.sumOf { it.value.length + it.shown.length } +
            chosen.sumOf { it.length } + datePattern.length
    }

    /** What [widget], of [kind], holds, and the state a button is on in. */
    private fun valueOf(widget: PDFWidget, kind: FieldKind): Pair<String, String?> = when (kind) {
        FieldKind.Checkbox, FieldKind.RadioButton -> FormValues.buttonValueOf(widget) to (FormValues.onStateOf(widget) ?: FormValues.YES)
        FieldKind.PushButton, FieldKind.Signature -> "" to null
        else -> widget.value.orEmpty() to null
    }

    /** How [widget] writes its text, as MuPDF reads it to draw it: `/DA`, inherited, `/Q` and the border's width. */
    private fun textOf(widget: PDFWidget): FieldText {
        val appearance = widget.defaultAppearance
        val size = appearance?.size?.takeIf { it.isFinite() && it > 0f } ?: 0f
        val border = widget.borderWidth.takeIf { it.isFinite() && it > 0f } ?: 0f
        return FieldText(
            fontSize = size.coerceAtMost(FieldText.MAX_FONT_SIZE),
            color = rgbOf(appearance?.color),
            alignment = when (widget.quadding) {
                CENTERED -> FieldAlignment.Center
                END -> FieldAlignment.End
                else -> FieldAlignment.Start
            },
            borderWidth = border.coerceAtMost(FieldText.MAX_BORDER),
            rotation = quarterTurn(widgetRotationOf(widget) - pageRotation),
        )
    }

    companion object {
        private const val ROTATE = "Rotate"
        private const val QUARTER = 90
        private const val WHOLE = 360
        private const val HALF_TURN = 180

        /** [degrees], counterclockwise, as the nearest quarter turn from 0 to 270. */
        fun quarterTurn(degrees: Int): Int = Math.floorMod(Math.round(degrees / QUARTER.toFloat()) * QUARTER, WHOLE)

        /** How far [widget]'s appearance turns its text counterclockwise (`/MK /R`), as MuPDF writes it. */
        private fun widgetRotationOf(widget: PDFWidget): Int = widget.getObject().using { dictionary ->
            dictionary.get("MK").using { mk -> mk.get("R").using { r -> if (r.isNumber) r.asInteger() else 0 } }
        }

        private const val CENTERED = 1
        private const val END = 2
        private const val GRAY = 1
        private const val RGB = 3
        private const val CMYK = 4

        /** Where black is in a CMYK color, which darkens the other three. */
        private const val BLACK = 3
        private const val CHANNEL = 255f
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8

        /** [components] of a gray, RGB or CMYK color as opaque RGB; black for anything else. */
        fun rgbOf(components: FloatArray?): Int {
            val c = components?.map { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f } ?: return 0
            val (red, green, blue) = when (c.size) {
                GRAY -> Triple(c[0], c[0], c[0])
                RGB -> Triple(c[0], c[1], c[2])
                CMYK -> (1 - c[BLACK]).let { k -> Triple((1 - c[0]) * k, (1 - c[1]) * k, (1 - c[2]) * k) }
                else -> Triple(0f, 0f, 0f)
            }
            fun channel(value: Float) = (value * CHANNEL).roundToInt()
            return (channel(red) shl RED_SHIFT) or (channel(green) shl GREEN_SHIFT) or channel(blue)
        }

        /** The id of [widget]: the number of its object; null for one without an object of its own. */
        fun idOf(widget: PDFWidget): WidgetId? = widget.getObject().using { dictionary ->
            if (dictionary.isIndirect) dictionary.asIndirect().takeIf { it > 0 }?.let(::WidgetId) else null
        }

        fun kindOf(type: Int): FieldKind? = when (type) {
            PDFWidget.TYPE_TEXT -> FieldKind.Text
            PDFWidget.TYPE_CHECKBOX -> FieldKind.Checkbox
            PDFWidget.TYPE_RADIOBUTTON -> FieldKind.RadioButton
            PDFWidget.TYPE_BUTTON -> FieldKind.PushButton
            PDFWidget.TYPE_COMBOBOX -> FieldKind.ComboBox
            PDFWidget.TYPE_LISTBOX -> FieldKind.ListBox
            PDFWidget.TYPE_SIGNATURE -> FieldKind.Signature
            else -> null
        }

        private fun flagsOf(flags: Int, kind: FieldKind): FieldFlags {
            fun has(flag: Int) = flags and flag != 0
            val text = kind == FieldKind.Text
            return FieldFlags(
                readOnly = has(PDFWidget.FIELD_IS_READ_ONLY),
                required = has(PDFWidget.FIELD_IS_REQUIRED),
                multiline = text && has(PDFWidget.TX_FIELD_IS_MULTILINE),
                password = text && has(PDFWidget.TX_FIELD_IS_PASSWORD),
                comb = text && has(PDFWidget.TX_FIELD_IS_COMB),
                multiSelect = kind == FieldKind.ListBox && has(PDFWidget.CH_FIELD_IS_MULTI_SELECT),
                editable = kind == FieldKind.ComboBox && has(PDFWidget.CH_FIELD_IS_EDIT),
                keepsOneOn = kind == FieldKind.RadioButton && has(PDFWidget.BTN_FIELD_IS_NO_TOGGLE_TO_OFF),
            )
        }

        private fun formatOf(widget: PDFWidget, kind: FieldKind): TextFormat =
            if (kind == FieldKind.Text) formatOf(widget.textFormat) else TextFormat.None

        private fun formatOf(format: Int): TextFormat = when (format) {
            PDFWidget.TX_FORMAT_NUMBER -> TextFormat.Number
            PDFWidget.TX_FORMAT_SPECIAL -> TextFormat.Special
            PDFWidget.TX_FORMAT_DATE -> TextFormat.Date
            PDFWidget.TX_FORMAT_TIME -> TextFormat.Time
            else -> TextFormat.None
        }
    }
}

/**
 * Values of form fields that MuPDF's binding cannot pass to Java safely: names, which hold any bytes, are read from
 * their printed form, as a name that is not modified UTF-8 aborts the process when the binding makes a string of it
 * (docs/adr/0024-accessibility.md). Called under the document lock.
 */
internal object FormValues {
    private const val OFF = "Off"

    /** The on state of a button without a drawing to name it, as MuPDF takes it. */
    const val YES = "Yes"

    /** The state a checkbox or radio button field is in: the name of its value, inherited as fields inherit it. */
    fun buttonValueOf(widget: PDFWidget): String = widget.getObject().using { dictionary ->
        dictionary.getInheritable("V").using { nameOf(it) } ?: OFF
    }

    /** The state [widget] sets its field to when it is on: the first of its appearances that is not Off, as MuPDF reads it. */
    fun onStateOf(widget: PDFWidget): String? = widget.getObject().using(::onStateOf)

    /** As the other [onStateOf], for the dictionary of a widget. */
    fun onStateOf(widget: PDFObject): String? = widget.get("AP").using { appearances ->
        appearances.get("N").using { normal ->
            // One drawing for every state names none, though a stream has a dictionary too.
            if (!normal.isDictionary || normal.isStream) return@using null
            normal.iterator().asSequence().map { key -> key.using(::nameOf) }.firstOrNull { it != null && it != OFF }
        }
    }

    /**
     * The values chosen in a list box, in the order of its [options]: its value (`/V`, inherited), one text or an array of
     * them; values it has no option for are left out.
     */
    fun chosenOf(widget: PDFWidget, options: List<ChoiceOption>): List<String> = widget.getObject().using { dictionary ->
        val values = dictionary.getInheritable("V").using { value ->
            when {
                value.isString -> setOf(value.asString().orEmpty())
                value.isArray -> (0 until minOf(value.size(), FormWidget.MAX_OPTIONS)).mapTo(HashSet()) { value.get(it).using(::textOf) }
                else -> emptySet()
            }
        }
        options.map { it.value }.filter { it in values }.distinct()
    }

    /** The options of a combo or list box: what each sets the field to, and what it shows. */
    fun optionsOf(widget: PDFWidget): List<ChoiceOption> = widget.getObject().using { dictionary ->
        dictionary.getInheritable("Opt").using { options ->
            if (!options.isArray) return@using emptyList()
            (0 until minOf(options.size(), FormWidget.MAX_OPTIONS + 1)).mapNotNull { index ->
                options.get(index).using { option ->
                    when {
                        option.isString -> option.asString().orEmpty().let { ChoiceOption(it, it) }
                        option.isArray && option.size() == 2 -> ChoiceOption(
                            option.get(0).using(::textOf),
                            option.get(1).using(::textOf),
                        )
                        else -> null
                    }
                }
            }
        }
    }

    /** The label of [widget]'s field (its tooltip, `/TU`), empty for none; MuPDF's own falls back to the field's name. */
    fun labelOf(widget: PDFWidget): String = widget.getObject().using { dictionary -> dictionary.getInheritable("TU").using(::textOf) }

    private fun textOf(text: PDFObject): String = if (text.isString) text.asString().orEmpty() else ""

    /** What [value], of a field, holds, to compare it: nothing, an empty text or list and a button that is off are the same. */
    fun heldBy(value: PDFObject): String = when {
        value.isNull || value.isArray && value.size() == 0 -> ""
        value.isString -> value.asString().orEmpty()
        value.isName -> nameOf(value).takeIf { it != OFF }.orEmpty()
        else -> value.toString(true, true)
    }

    /** The name [name] is, its bytes read as UTF-8; null if it is no name. */
    fun nameOf(name: PDFObject): String? {
        if (!name.isName) return null
        if (name.isIndirect) return name.resolve().using(::nameOf)
        val printed = name.toString(true, true)
        return String(StructureNames.decode(printed.removePrefix("/")), Charsets.UTF_8)
    }
}
