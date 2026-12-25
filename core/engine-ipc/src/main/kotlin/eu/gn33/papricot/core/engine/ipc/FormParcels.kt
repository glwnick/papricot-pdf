// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.model.ChoiceOption
import eu.gn33.papricot.core.model.FieldAlignment
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FieldText
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.model.WidgetId

/** Form widgets as [FormWidgetParcel]s, each way across the binder (docs/adr/0049-forms-in-the-engine.md). */
internal object FormParcels {
    private const val FLAG_READ_ONLY = 1
    private const val FLAG_REQUIRED = 1 shl 1
    private const val FLAG_MULTILINE = 1 shl 2
    private const val FLAG_PASSWORD = 1 shl 3
    private const val FLAG_COMB = 1 shl 4
    private const val FLAG_MULTI_SELECT = 1 shl 5
    private const val FLAG_EDITABLE = 1 shl 6
    private const val FLAG_KEEPS_ONE_ON = 1 shl 7

    /** A parcel's own size beyond its texts: its numbers, and the length and end of each string. */
    private const val PARCEL_BYTES = 128L
    private const val STRING_BYTES = 8L

    fun encode(widget: FormWidget): FormWidgetParcel = FormWidgetParcel().apply {
        id = widget.id.value
        kind = widget.kind.ordinal
        left = widget.bounds.left
        top = widget.bounds.top
        right = widget.bounds.right
        bottom = widget.bounds.bottom
        name = widget.name
        label = widget.label
        value = widget.value
        onState = widget.onState
        optionValues = widget.options.map { it.value }.toTypedArray()
        optionsShown = widget.options.map { it.shown }.toTypedArray()
        flags = flagsOf(widget.flags)
        maxLength = widget.maxLength
        format = widget.format.ordinal
        fontSize = widget.text.fontSize
        textColor = widget.text.color
        alignment = widget.text.alignment.ordinal
        borderWidth = widget.text.borderWidth
        rotation = widget.text.rotation
        chosen = widget.chosen.toTypedArray()
        datePattern = widget.datePattern
        signed = widget.isSigned
    }

    /** How many bytes [parcel] takes in a reply, about. */
    fun bytesOf(parcel: FormWidgetParcel): Long {
        val texts = listOf(parcel.name, parcel.label, parcel.value, parcel.onState, parcel.datePattern) +
            parcel.optionValues.orEmpty() + parcel.optionsShown.orEmpty() + parcel.chosen.orEmpty()
        return PARCEL_BYTES + texts.sumOf { (it?.length ?: 0).toLong() * Char.SIZE_BYTES + STRING_BYTES }
    }

    /** The widget [parcel] says; one of the wrong shape throws [IllegalArgumentException]. */
    fun decode(parcel: FormWidgetParcel): FormWidget {
        val values = parcel.optionValues.orEmpty()
        val shown = parcel.optionsShown.orEmpty()
        require(values.size == shown.size) { "Options of the wrong shape" }
        val bounds = Rect(parcel.left, parcel.top, parcel.right, parcel.bottom)
        require(
            listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() } && bounds.width >= 0f && bounds.height >= 0f
        ) {
            "A widget's bounds are a finite box"
        }
        return FormWidget(
            id = WidgetId(parcel.id),
            bounds = bounds,
            kind = requireNotNull(FieldKind.entries.getOrNull(parcel.kind)) { "Unknown field kind ${parcel.kind}" },
            name = parcel.name.orEmpty(),
            label = parcel.label.orEmpty(),
            value = parcel.value.orEmpty(),
            onState = parcel.onState,
            options = values.indices.map { ChoiceOption(values[it].orEmpty(), shown[it].orEmpty()) },
            flags = decodeFlags(parcel.flags),
            maxLength = parcel.maxLength,
            format = requireNotNull(TextFormat.entries.getOrNull(parcel.format)) { "Unknown text format ${parcel.format}" },
            text = FieldText(
                fontSize = parcel.fontSize,
                color = parcel.textColor,
                alignment = requireNotNull(FieldAlignment.entries.getOrNull(parcel.alignment)) { "Unknown alignment ${parcel.alignment}" },
                borderWidth = parcel.borderWidth,
                rotation = parcel.rotation,
            ),
            chosen = parcel.chosen.orEmpty().map { it.orEmpty() },
            datePattern = parcel.datePattern.orEmpty(),
            isSigned = parcel.signed,
        )
    }

    private fun flagsOf(flags: FieldFlags): Int = listOf(
        flags.readOnly to FLAG_READ_ONLY,
        flags.required to FLAG_REQUIRED,
        flags.multiline to FLAG_MULTILINE,
        flags.password to FLAG_PASSWORD,
        flags.comb to FLAG_COMB,
        flags.multiSelect to FLAG_MULTI_SELECT,
        flags.editable to FLAG_EDITABLE,
        flags.keepsOneOn to FLAG_KEEPS_ONE_ON,
    ).sumOf { (set, bit) -> if (set) bit else 0 }

    private fun decodeFlags(bits: Int): FieldFlags {
        fun has(bit: Int) = bits and bit != 0
        return FieldFlags(
            readOnly = has(FLAG_READ_ONLY),
            required = has(FLAG_REQUIRED),
            multiline = has(FLAG_MULTILINE),
            password = has(FLAG_PASSWORD),
            comb = has(FLAG_COMB),
            multiSelect = has(FLAG_MULTI_SELECT),
            editable = has(FLAG_EDITABLE),
            keepsOneOn = has(FLAG_KEEPS_ONE_ON),
        )
    }
}
