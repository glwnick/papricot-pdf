// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex

/**
 * How [FakeDocumentEngine] fills form fields, as the real engine does (docs/adr/0049-forms-in-the-engine.md): the widgets
 * of one field are those of its name, on any page; a field takes what the real one takes. A form's scripts
 * are the engine's ([FakeDocumentEngine.formScripts]).
 */
internal object FakeForms {
    private const val OFF = "Off"

    /**
     * The widgets of every page after [edit], and the areas it changed; null for an edit that changes nothing. Throws
     * [IllegalArgumentException] for one the real engine refuses.
     */
    fun fill(edit: DocumentEdit.FieldEdit, widgets: List<List<FormWidget>>): Pair<List<List<FormWidget>>, List<PageChange>>? {
        val widget = requireNotNull(widgets[edit.page.value].firstOrNull { it.id == edit.widget }) {
            "No widget ${edit.widget} on page ${edit.page.number}"
        }
        require(widget.isFillable) { "Field ${widget.name} cannot be filled" }
        val (newValue, newChosen) = when (edit) {
            is DocumentEdit.FillField -> filled(widget, edit.value) to widget.chosen
            is DocumentEdit.ChooseOptions -> chosen(widget, edit.values).let { it.firstOrNull().orEmpty() to it }
            is DocumentEdit.ToggleField -> (toggled(widget) ?: return null) to widget.chosen
        }
        if (newValue == widget.value && newChosen == widget.chosen) return null
        val after = widgets.map { page ->
            page.map { if (it.name == widget.name) it.copy(value = newValue, chosen = newChosen) else it }
        }
        val changes = widgets.mapIndexedNotNull { page, list ->
            val field = list.filter { it.name == widget.name }
            if (field.isEmpty()) null else PageChange(PageIndex(page), field.map { it.bounds })
        }
        return after to changes
    }

    private fun filled(widget: FormWidget, value: String): String {
        require(widget.kind == FieldKind.Text || widget.kind == FieldKind.ComboBox) { "A ${widget.kind} is not filled with a value" }
        if (widget.kind == FieldKind.Text) {
            require(widget.flags.multiline || '\n' !in value && '\r' !in value) { "Field ${widget.name} takes one line" }
            require(widget.maxLength == 0 || value.codePointCount(0, value.length) <= widget.maxLength) {
                "Field ${widget.name} takes ${widget.maxLength} characters"
            }
        } else {
            val chosen = value.isEmpty() || widget.options.any { it.value == value }
            require(widget.flags.editable || chosen) { "Field ${widget.name} has no choice $value" }
        }
        return value
    }

    /** The values [values] choose in the list box [widget], in the order of its options. */
    private fun chosen(widget: FormWidget, values: List<String>): List<String> {
        require(widget.kind == FieldKind.ListBox) { "A ${widget.kind} has no values to choose" }
        require(values.size <= 1 || widget.flags.multiSelect) { "Field ${widget.name} takes one value" }
        val options = widget.options.map { it.value }
        require(values.all { it in options }) { "Field ${widget.name} has no choice ${values - options.toSet()}" }
        return options.filter { it in values }.distinct()
    }

    /** The value a checkbox or radio button turned gives its field; null if it stays as it is. */
    private fun toggled(widget: FormWidget): String? {
        require(widget.kind == FieldKind.Checkbox || widget.kind == FieldKind.RadioButton) { "A ${widget.kind} does not toggle" }
        val on = checkNotNull(widget.onState) { "A button that turns on has an on state" }
        return when {
            !widget.isOn -> on
            widget.kind == FieldKind.RadioButton && widget.flags.keepsOneOn -> null
            else -> OFF
        }
    }
}
