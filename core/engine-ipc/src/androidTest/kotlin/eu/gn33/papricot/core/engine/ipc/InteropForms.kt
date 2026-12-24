// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEdit.ChooseOptions
import eu.gn33.papricot.core.engine.api.DocumentEdit.FillField
import eu.gn33.papricot.core.engine.api.DocumentEdit.ToggleField
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.pdfOf

/**
 * A form field of every kind, in each option that changes how it is drawn, alone and empty on a page, and what fills it in
 * (docs/adr/0055-saving-filled-forms.md): [InteropFilesTest] fills each, and saves it in a file of its own.
 */
internal object InteropForms {
    /** A form with one field, and the [edit] that fills it. */
    class Sample(val form: ByteArray, val edit: DocumentEdit)

    /** The samples, by the name of their files. */
    val all: Map<String, Sample> by lazy { texts + buttons + choices }

    private val texts get() = mapOf(
        "field-text" to text("Dana Levi"),
        "field-text-hebrew" to text("דנה לוי"),
        "field-text-accents" to text("Zoë Müller, Łódź"),
        "field-text-centered" to text("Dana Levi", "/Q 1"),
        "field-text-colored" to text("Dana Levi", "/DA (/Helv 14 Tf 0 0 1 rg) /MK << /BC [1 0 0] /BG [1 1 0.8] >>"),
        "field-text-turned" to text("Up", "/MK << /R 90 >>"),
        "field-multiline" to text("One line, and\nanother line below", "/Ff ${1 shl 12} /DA (/Helv 12 Tf 0 g)", height = 60),
        "field-comb" to text("12345", "/Ff ${1 shl 24} /MaxLen 8 /MK << /BC [0 0 0] >>"),
        "field-password" to text("secret", "/Ff ${1 shl 13}"),
        "field-number" to text("1234.5", "/AA << /F << /S /JavaScript /JS (AFNumber_Format\\(2, 0, 0, 0, \"$\", true\\);) >> >>"),
    )

    private val buttons get() = mapOf(
        "field-checkbox" to field("/FT /Btn /V /Off /AS /Off $STATES", ToggleField(InteropSamples.PAGE, FIELD), width = HEIGHT),
        "field-radio" to field(
            "/FT /Btn /Ff ${1 shl 15} /V /Off /AS /Off $STATES",
            ToggleField(InteropSamples.PAGE, FIELD),
            width = HEIGHT
        ),
    )

    private val choices get() = mapOf(
        "field-combo" to field("/FT /Ch /Ff ${1 shl 17} $OPTIONS", FillField(InteropSamples.PAGE, FIELD, "de")),
        "field-combo-typed" to field("/FT /Ch /Ff ${3 shl 17} $OPTIONS", FillField(InteropSamples.PAGE, FIELD, "Portugal")),
        "field-list" to field("/FT /Ch $OPTIONS $LIST_TEXT", ChooseOptions(InteropSamples.PAGE, FIELD, listOf("de")), height = 60),
        "field-list-several" to field(
            "/FT /Ch /Ff ${1 shl 21} $OPTIONS $LIST_TEXT",
            ChooseOptions(InteropSamples.PAGE, FIELD, listOf("fr", "il")),
            height = 60,
        ),
    )

    private fun text(value: String, entries: String = "", height: Int = HEIGHT) =
        field("/FT /Tx $entries", FillField(InteropSamples.PAGE, FIELD, value), height)

    private fun field(entries: String, edit: DocumentEdit, height: Int = HEIGHT, width: Int = 250) = Sample(
        pdfOf(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] /DA (/Helv 0 Tf 0 g) " +
                    "/DR << /Font << /Helv 5 0 R /ZaDb 6 0 R >> >> >> >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << >> /Annots [4 0 R] >>",
                "<< /Type /Annot /Subtype /Widget /P 3 0 R /T (field) /F 4 /Rect [100 400 ${100 + width} ${400 + height}] $entries >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /ZapfDingbats >>",
                "<< /Type /XObject /Subtype /Form /BBox [0 0 $HEIGHT $HEIGHT] /Resources << /Font << /ZaDb 6 0 R >> >> " +
                    "/Length ${ON.length} >>\nstream\n$ON\nendstream",
                "<< /Type /XObject /Subtype /Form /BBox [0 0 $HEIGHT $HEIGHT] /Length 0 >>\nstream\n\nendstream",
            ),
        ),
        edit,
    )

    private val FIELD = WidgetId(4)
    private const val HEIGHT = 24
    private const val ON = "0 g BT /ZaDb 18 Tf 4 5 Td (4) Tj ET"
    private const val STATES = "/AP << /N << /Yes 7 0 R /Off 8 0 R >> >>"
    private const val OPTIONS = "/Opt [[(fr) (France)] [(de) (Germany)] [(il) (Israel)]]"
    private const val LIST_TEXT = "/DA (/Helv 12 Tf 0 g)"
}
