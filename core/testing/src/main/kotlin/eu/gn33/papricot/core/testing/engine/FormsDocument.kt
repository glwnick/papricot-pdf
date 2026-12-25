// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.ChoiceOption
import eu.gn33.papricot.core.model.FieldAlignment
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FieldText
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.model.WidgetId

/**
 * What `forms.pdf` contains (written by `tools/fixtures/make_forms.py`), so [DocumentFormsContract] can check that an
 * engine reads and fills forms, and the [FakeDocument] twin the fake engine opens.
 *
 * Page 1 (A4) holds one field of each kind, [PAGE_ONE], and a hidden field that is not reported; page 2 holds a second
 * widget of the "name" field, a field whose text is turned a quarter turn and two more date fields, [PAGE_TWO]. Text and choice fields have
 * no appearance streams; buttons have theirs.
 */
object FormsDocument {
    const val ASSET: String = "papricot-fixtures/forms.pdf"

    private const val PAGE_HEIGHT = 842f
    private const val BLUE_TEXT = 0x0000FF

    /** Half gray, `0.5 g`, rounded to the nearest channel value. */
    private const val GRAY_TEXT = 0x808080

    /**
     * A widget whose rectangle the file writes as [file]: x0, y0, x1, y1, from the page's lower left. Text fields and
     * combo boxes write their text as the form's `/DA` says (as large as fits, black), inside MuPDF's border of 1 point.
     */
    private fun widget(id: Int, file: IntArray, kind: FieldKind, name: String) = FormWidget(
        id = WidgetId(id),
        bounds = Rect(file[0].toFloat(), PAGE_HEIGHT - file[3], file[2].toFloat(), PAGE_HEIGHT - file[1]),
        kind = kind,
        name = name,
        text = if (kind == FieldKind.Text || kind == FieldKind.ComboBox) FieldText(borderWidth = 1f) else FieldText(),
    )

    val NAME: FormWidget = widget(11, intArrayOf(72, 760, 300, 780), FieldKind.Text, "name")
        .copy(label = "Your name", value = "Dana Levi")
    val NAME_ON_PAGE_TWO: FormWidget = NAME.copy(id = WidgetId(12))

    /** Text written upwards (`/MK /R 90`), in a box 20 points wide and 220 high. */
    val UP: FormWidget = widget(35, intArrayOf(540, 560, 560, 780), FieldKind.Text, "up")
        .copy(value = "Upwards", text = FieldText(borderWidth = 1f, rotation = 90))
    val NOTES: FormWidget = widget(13, intArrayOf(72, 680, 300, 740), FieldKind.Text, "notes")
        .copy(value = "First line\nSecond line", flags = FieldFlags(multiline = true))
    val CODE: FormWidget = widget(14, intArrayOf(320, 760, 420, 780), FieldKind.Text, "code")
        .copy(value = "12", flags = FieldFlags(comb = true), maxLength = 5)
    val PIN: FormWidget = widget(15, intArrayOf(320, 720, 420, 740), FieldKind.Text, "pin")
        .copy(flags = FieldFlags(password = true))
    val ID: FormWidget = widget(16, intArrayOf(440, 760, 520, 780), FieldKind.Text, "id")
        .copy(value = "A-17", flags = FieldFlags(readOnly = true))
    val EMAIL: FormWidget = widget(17, intArrayOf(72, 640, 300, 660), FieldKind.Text, "email")
        .copy(flags = FieldFlags(required = true), text = FieldText(10f, BLUE_TEXT, FieldAlignment.Center, borderWidth = 2f))
    val AMOUNT: FormWidget = widget(18, intArrayOf(320, 640, 420, 660), FieldKind.Text, "amount")
        .copy(format = TextFormat.Number, text = FieldText(9f, GRAY_TEXT, FieldAlignment.End, borderWidth = 1f))
    val BORN: FormWidget = widget(19, intArrayOf(440, 640, 520, 660), FieldKind.Text, "born")
        .copy(format = TextFormat.Date, datePattern = "dd/mm/yyyy")
    val CITY: FormWidget = widget(20, intArrayOf(72, 600, 300, 620), FieldKind.Text, "city")
        .copy(value = "תל אביב")
    val AGREE: FormWidget = widget(21, intArrayOf(72, 560, 88, 576), FieldKind.Checkbox, "agree")
        .copy(value = "Off", onState = "Yes")
    val NEWS: FormWidget = widget(22, intArrayOf(100, 560, 116, 576), FieldKind.Checkbox, "news")
        .copy(value = "Yes", onState = "Yes")
    private val color = FieldFlags(keepsOneOn = true)
    val RED: FormWidget = widget(24, intArrayOf(72, 520, 88, 536), FieldKind.RadioButton, "color")
        .copy(value = "Green", onState = "Red", flags = color)
    val GREEN: FormWidget = widget(25, intArrayOf(100, 520, 116, 536), FieldKind.RadioButton, "color")
        .copy(value = "Green", onState = "Green", flags = color)
    val BLUE: FormWidget = widget(26, intArrayOf(128, 520, 144, 536), FieldKind.RadioButton, "color")
        .copy(value = "Green", onState = "Blue", flags = color)
    val COUNTRY: FormWidget = widget(27, intArrayOf(72, 470, 300, 490), FieldKind.ComboBox, "country").copy(
        value = "de",
        options = listOf(ChoiceOption("fr", "France"), ChoiceOption("de", "Germany"), ChoiceOption("il", "Israel")),
        flags = FieldFlags(editable = true),
    )
    val SIZE: FormWidget = widget(28, intArrayOf(320, 420, 420, 490), FieldKind.ListBox, "size").copy(
        value = "Medium",
        options = listOf("Small", "Medium", "Large").map { ChoiceOption(it, it) },
        chosen = listOf("Medium"),
    )

    /** A list taking several values, two chosen; it shows about three rows, so "Onions" is below them. */
    val TOPPINGS: FormWidget = widget(36, intArrayOf(440, 380, 540, 420), FieldKind.ListBox, "toppings").copy(
        value = "Olives",
        options = listOf("Cheese", "Olives", "Basil", "Mushrooms", "Onions").map { ChoiceOption(it, it) },
        flags = FieldFlags(multiSelect = true),
        chosen = listOf("Olives", "Onions"),
    )
    val RESET: FormWidget = widget(29, intArrayOf(440, 470, 520, 490), FieldKind.PushButton, "reset")
    val SIGNATURE: FormWidget = widget(30, intArrayOf(72, 380, 300, 420), FieldKind.Signature, "Signature")
    val BASIC: FormWidget = widget(33, intArrayOf(72, 340, 88, 356), FieldKind.RadioButton, "plan")
        .copy(value = "Off", onState = "Basic")
    val PRO: FormWidget = widget(34, intArrayOf(100, 340, 116, 356), FieldKind.RadioButton, "plan")
        .copy(value = "Off", onState = "Pro")

    /** A date field by a numbered format, `AFDate_Format(2)`. */
    val SINCE: FormWidget = widget(37, intArrayOf(72, 700, 200, 720), FieldKind.Text, "since")
        .copy(format = TextFormat.Date, datePattern = "mm/dd/yy")

    /** A date field whose format script is a stream of its parent field. */
    val RENEWAL: FormWidget = widget(39, intArrayOf(72, 660, 200, 680), FieldKind.Text, "renewal")
        .copy(format = TextFormat.Date, datePattern = "yyyy-mm-dd")

    /**
     * Page 1's widgets in the order a reader goes through them, which is by rows, as the page asks for no other, and not
     * the file's; the hidden "secret" field is not among them.
     */
    val PAGE_ONE: List<FormWidget> = listOf(
        NAME, CODE, ID, NOTES, PIN, EMAIL, AMOUNT, BORN, CITY, AGREE, NEWS, RED, GREEN, BLUE, COUNTRY, SIZE, RESET, SIGNATURE, TOPPINGS,
        BASIC, PRO,
    )

    val PAGE_TWO: List<FormWidget> = listOf(NAME_ON_PAGE_TWO, UP, SINCE, RENEWAL)

    /** The document's one signature field. */
    const val SIGNATURE_FIELDS: Int = 1

    /** The widgets a reader can fill in: all but the read-only, push button, signature and hidden ones. */
    const val FILLABLE_WIDGETS: Int = 22

    /**
     * The values fields have by default (`/DV`), by name; the others have none. The read-only "id" has the value it has, and
     * the default of "toppings" is two options, not in their order.
     */
    val DEFAULTS: Map<String, List<String>> = mapOf(
        "name" to listOf("Dana Levi"),
        "id" to listOf("A-17"),
        "news" to listOf("Yes"),
        "color" to listOf("Red"),
        "country" to listOf("fr"),
        "toppings" to listOf("Basil", "Cheese"),
    )

    val fake: FakeDocument = FakeDocument(
        pages = listOf(FakePage(widgets = PAGE_ONE), FakePage(widgets = PAGE_TWO)),
        signatureCount = SIGNATURE_FIELDS,
        signedCount = 0,
        fieldDefaults = DEFAULTS,
    )

    /**
     * The same document, certified by a signature out of sight in a field of its own, so that only its form may be filled in
     * and its [SIGNATURE] field signed (`make_signed_form.py`).
     */
    const val CERTIFIED_ASSET: String = "papricot-fixtures/certified-form.pdf"
    val fakeCertified: FakeDocument =
        fake.copy(signatureCount = SIGNATURE_FIELDS + 1, signedCount = 1, certification = Certification.Forms)
}
