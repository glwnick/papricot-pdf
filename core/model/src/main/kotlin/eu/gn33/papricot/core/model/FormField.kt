// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * Identifies one widget of a form, the place on a page where a field is shown and filled, within its document for as
 * long as the document is open: the number of the object that holds it in the file (docs/adr/0049-forms-in-the-engine.md).
 */
@JvmInline
value class WidgetId(val value: Int) {
    init {
        require(value > 0) { "A widget id is a positive object number: $value" }
    }

    override fun toString(): String = "WidgetId($value)"
}

/** The kinds of form field, as the PDF format has them. */
enum class FieldKind {
    /** A field to type text in. */
    Text,
    Checkbox,

    /** One of a group of buttons of which at most one is on. */
    RadioButton,

    /** A button that runs an action and holds no value. */
    PushButton,

    /** A list that drops down, which may also take typed text ([FieldFlags.editable]). */
    ComboBox,

    /** A list shown open. */
    ListBox,

    /** A place for a digital signature. */
    Signature,
}

/**
 * How a text field's script formats its value, as far as the engine recognizes it: a field that keeps numbers, dates
 * or times in a form of its own says so, and a reader fills it in that form.
 */
enum class TextFormat { None, Number, Special, Date, Time }

/** One choice of a combo or list box: the [value] the field takes, and the text [shown] for it, often the same. */
data class ChoiceOption(val value: String, val shown: String)

/** The flags of a form field that change how it is filled. */
data class FieldFlags(
    /** Cannot be changed by the reader. */
    val readOnly: Boolean = false,
    /** Must have a value before the form is sent or saved, as its author asks. */
    val required: Boolean = false,
    /** A text field of several lines. */
    val multiline: Boolean = false,
    /** A text field whose text is not shown, nor kept anywhere outside the document. */
    val password: Boolean = false,
    /** A text field of [FormWidget.maxLength] equal boxes, one character in each. */
    val comb: Boolean = false,
    /** A list box in which more than one choice may be made. */
    val multiSelect: Boolean = false,
    /** A combo box that also takes text typed in. */
    val editable: Boolean = false,
    /** A radio group that always keeps one button on, once one is: tapping the one that is on leaves it on. */
    val keepsOneOn: Boolean = false,
)

/** Which side of its widget a field's text keeps, as the field's quadding (`/Q`) says. */
enum class FieldAlignment { Start, Center, End }

/**
 * How a widget writes its field's text, as its default appearance (`/DA`) says: [fontSize] points high (0 for as large
 * as fits), in [color], opaque RGB (`0xRRGGBB`), keeping [alignment], inside a border [borderWidth] points wide. The
 * engine draws the text from twice the border's width in, its lines turned [rotation] degrees counterclockwise on the
 * page as it is shown (the widget's `/MK /R` less the page's `/Rotate`): 0, 90, 180 or 270.
 */
data class FieldText(
    val fontSize: Float = 0f,
    val color: Int = 0,
    val alignment: FieldAlignment = FieldAlignment.Start,
    val borderWidth: Float = 0f,
    val rotation: Int = 0,
) {
    init {
        require(fontSize in 0f..MAX_FONT_SIZE) { "Not a font size: $fontSize" }
        require(borderWidth in 0f..MAX_BORDER) { "Not a border width: $borderWidth" }
        require(color in 0..OPAQUE_WHITE) { "Not an RGB color: $color" }
        require(rotation in ROTATIONS) { "Not a quarter turn: $rotation" }
    }

    companion object {
        /** The turns a field's text may have. */
        val ROTATIONS: List<Int> = listOf(0, 90, 180, 270)

        /** Larger than any page shows text: what a file asks beyond these is taken to be these. */
        const val MAX_FONT_SIZE: Float = 1000f
        const val MAX_BORDER: Float = 100f
        private const val OPAQUE_WHITE = 0xFFFFFF
    }
}

/**
 * One widget of a form field on a page, with its field's current state: the field's [kind], fully qualified [name],
 * [label] (its tooltip, empty for none), [value], [flags], [maxLength] (0 for no limit) and [format]; for a checkbox or
 * radio button the [onState] its widget sets the field to; for a combo or list box its [options], and for a list box the
 * values [chosen], in the order of its options ([value] is the first, or empty); for a text field or combo box, how its
 * widget writes the [text]; for a date field, the [datePattern] its script writes dates in, as Acrobat's `util.printd`
 * reads one ("mm/dd/yyyy"), empty when none is known; for a signature field, whether it [isSigned].
 *
 * A field shown in several places has one widget in each, and all of them show the same value. [bounds] are in page
 * coordinates. A widget holds at most [MAX_TEXT] characters in all and [MAX_OPTIONS] options.
 */
data class FormWidget(
    val id: WidgetId,
    val bounds: Rect,
    val kind: FieldKind,
    val name: String,
    val label: String = "",
    val value: String = "",
    val onState: String? = null,
    val options: List<ChoiceOption> = emptyList(),
    val flags: FieldFlags = FieldFlags(),
    val maxLength: Int = 0,
    val format: TextFormat = TextFormat.None,
    val text: FieldText = FieldText(),
    val chosen: List<String> = emptyList(),
    val datePattern: String = "",
    val isSigned: Boolean = false,
) {
    init {
        require(maxLength >= 0) { "A maximum length is not negative: $maxLength" }
        require(options.size <= MAX_OPTIONS) { "More than $MAX_OPTIONS options" }
        require(textLength <= MAX_TEXT) { "More than $MAX_TEXT characters" }
        require(
            onState == null || kind == FieldKind.Checkbox || kind == FieldKind.RadioButton
        ) { "Only buttons that turn on have an on state" }
        require(chosen.isEmpty() || kind == FieldKind.ListBox) { "Only list boxes have values chosen" }
        require(!isSigned || kind == FieldKind.Signature) { "Only signature fields are signed" }
        require(datePattern.isEmpty() || format == TextFormat.Date) { "Only date fields have a date pattern" }
    }

    /** Whether a checkbox or radio button is on. */
    val isOn: Boolean get() = onState != null && value == onState

    /** Whether this and [other] show one field: the same name, or, as a field without one is alone, the same widget. */
    fun isSameFieldAs(other: FormWidget): Boolean = if (name.isEmpty()) id == other.id else name == other.name

    /** Whether the reader can change the field here. */
    val isFillable: Boolean get() = !flags.readOnly && kind != FieldKind.PushButton && kind != FieldKind.Signature

    /** Whether the reader can sign here: an empty signature field. */
    val isSignable: Boolean get() = !flags.readOnly && kind == FieldKind.Signature && !isSigned

    /** The characters of its texts together, which [MAX_TEXT] bounds. */
    val textLength: Int get() = name.length + label.length + value.length + (onState?.length ?: 0) +
        options.sumOf { it.value.length + it.shown.length } + chosen.sumOf { it.length } + datePattern.length

    override fun toString(): String =
        // A password field's value is never written out, not even to a log.
        "FormWidget(id=$id, bounds=$bounds, kind=$kind, name=$name, label=$label, " +
            "value=${if (flags.password) "(hidden)" else value}, onState=$onState, options=$options, flags=$flags, " +
            "maxLength=$maxLength, format=$format, text=$text, chosen=$chosen, datePattern=$datePattern, isSigned=$isSigned)"

    companion object {
        /** Most characters of one widget's texts: far more than any form's field, and few enough for one binder reply. */
        const val MAX_TEXT: Int = 100_000

        /** Most options of one combo or list box. */
        const val MAX_OPTIONS: Int = 5_000
    }
}
