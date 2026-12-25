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

    /** The [widgets] of every page after an edit, and the areas it changed. */
    class Made(val widgets: List<List<FormWidget>>, val changes: List<PageChange>)

    /** What [edit], of a form, makes of [widgets], whose fields have [defaults] by name; null if it changes nothing. */
    fun make(edit: DocumentEdit, widgets: List<List<FormWidget>>, defaults: Map<String, List<String>>): Made? = when (edit) {
        is DocumentEdit.FieldEdit -> fill(edit, widgets)
        DocumentEdit.ResetForm -> reset(widgets, defaults)
        DocumentEdit.FlattenForm -> changed(widgets) { widget -> widget.takeIf { it.kind == FieldKind.Signature } }
        else -> error("Not an edit of a form: $edit")
    }

    /**
     * The widgets of every page after [edit], and the areas it changed; null for an edit that changes nothing. Throws
     * [IllegalArgumentException] for one the real engine refuses.
     */
    private fun fill(edit: DocumentEdit.FieldEdit, widgets: List<List<FormWidget>>): Made? {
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
            page.map { if (it.isSameFieldAs(widget)) it.copy(value = newValue, chosen = newChosen) else it }
        }
        val changes = widgets.mapIndexedNotNull { page, list ->
            val field = list.filter { it.isSameFieldAs(widget) }
            if (field.isEmpty()) null else PageChange(PageIndex(page), field.map { it.bounds })
        }
        return Made(after, changes)
    }

    /** How many fields among [widgets] are required, can be filled in and have no value. */
    fun missing(widgets: List<FormWidget>): Int =
        widgets.filter { it.isFillable && it.flags.required && (it.value.isEmpty() || isButton(it) && it.value == OFF) }
            .distinctBy { it.name }.size

    private fun isButton(widget: FormWidget) = widget.kind == FieldKind.Checkbox || widget.kind == FieldKind.RadioButton

    /**
     * The widgets of every page once each field has its default of [defaults], by name, or no value, and the areas it
     * changed; null if they all have it.
     */
    private fun reset(widgets: List<List<FormWidget>>, defaults: Map<String, List<String>>): Made? =
        changed(widgets) { widget ->
            val values = defaults[widget.name].orEmpty()
            when (widget.kind) {
                FieldKind.PushButton, FieldKind.Signature -> widget
                FieldKind.Checkbox, FieldKind.RadioButton -> widget.copy(value = values.firstOrNull() ?: OFF)
                FieldKind.ListBox -> {
                    val chosen = widget.options.map { it.value }.filter { it in values }
                    widget.copy(value = chosen.firstOrNull().orEmpty(), chosen = chosen)
                }
                FieldKind.Text, FieldKind.ComboBox -> widget.copy(value = values.firstOrNull().orEmpty())
            }
        }

    /** The widgets of every page made anew by [change], which leaves out those it gives null for, and the areas that changed. */
    private fun changed(widgets: List<List<FormWidget>>, change: (FormWidget) -> FormWidget?): Made? {
        val changes = widgets.mapIndexedNotNull { page, list ->
            list.filter { change(it) != it }.takeIf { it.isNotEmpty() }?.let { gone -> PageChange(PageIndex(page), gone.map { it.bounds }) }
        }
        return if (changes.isEmpty()) null else Made(widgets.map { it.mapNotNull(change) }, changes)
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
