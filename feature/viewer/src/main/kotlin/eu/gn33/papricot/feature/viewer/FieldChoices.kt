// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the sheet a combo or list box is chosen in. */
internal const val FIELD_CHOICES_TAG: String = "field_choices"

/** Test tag of the field an editable combo box takes other text in. */
internal const val FIELD_OTHER_VALUE_TAG: String = "field_other_value"

/** Test tag of the dialog a date field's date is picked in. */
internal const val FIELD_DATE_TAG: String = "field_date"

/**
 * Where the field [mode] is choosing in takes its value (docs/adr/0051-choices-and-dates.md): a combo or list box in a sheet
 * of its options, a date field in the system's date picker.
 */
@Composable
internal fun FieldChoices(mode: FillMode) {
    val choice = mode.choosing ?: return
    key(choice) {
        if (choice.widget.isDate) {
            DateDialog(
                choice.widget,
                onChoose = {
                    mode.choose(it)
                    mode.stopChoosing()
                },
                onDismiss = mode::stopChoosing,
            )
        } else {
            ChoiceSheet(choice.widget, mode)
        }
    }
}

/**
 * The options of the combo or list box [widget], one row each, the chosen one marked: a choice is made at once, and a
 * field that takes one closes the sheet with it, while a list taking several stays open. An editable combo box takes other
 * text above its options. A sheet that fits opens fully, and a long one scrolls with its chosen option in view.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceSheet(widget: FormWidget, mode: FillMode) {
    // Hidden until shown, then only fully open: no half-open stop.
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val several = widget.kind == FieldKind.ListBox && widget.flags.multiSelect
    var chosen by remember { mutableStateOf(if (widget.kind == FieldKind.ListBox) widget.chosen.toSet() else setOf(widget.value)) }
    val list = rememberLazyListState(widget.options.indexOfFirst { it.value in chosen }.coerceAtLeast(0))
    // Closes the sheet as it slides away, the choice made at once behind it.
    val chooseOne = { value: String ->
        if (widget.kind == FieldKind.ListBox) mode.chooseOptions(listOf(value)) else mode.choose(value)
        scope.launch { sheet.hide() }.invokeOnCompletion { mode.stopChoosing() }
        Unit
    }
    ModalBottomSheet(
        onDismissRequest = mode::stopChoosing,
        modifier = Modifier.testTag(FIELD_CHOICES_TAG),
        sheetState = sheet,
        // The sheet reaches the bottom edge, its rows clear of the navigation bar (as PageLayoutSheet's).
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(Modifier.imePadding()) {
            Text(
                text = widget.label.ifBlank { widget.name },
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            if (widget.kind == FieldKind.ComboBox && widget.flags.editable) OtherValue(widget, chooseOne)
            LazyColumn(
                state = list,
                modifier = Modifier.selectableGroup(),
                contentPadding = bottomPadding(),
            ) {
                items(widget.options.size, key = { it }) { index ->
                    val option = widget.options[index]
                    val selected = option.value in chosen
                    val label = option.shown.ifEmpty { option.value }
                    if (several) {
                        CheckRow(label, selected) {
                            chosen = if (selected) chosen - option.value else chosen + option.value
                            mode.chooseOptions(widget.options.map { it.value }.filter { it in chosen })
                        }
                    } else {
                        RadioRow(label, selected) { chooseOne(option.value) }
                    }
                }
            }
        }
    }
}

/** Room below the rows for the navigation bar, and the sheet's own margin. */
@Composable
private fun bottomPadding(): PaddingValues {
    val bar = WindowInsets.navigationBars.asPaddingValues()
    return PaddingValues(bottom = bar.calculateBottomPadding() + 16.dp)
}

/** Text of the reader's own for the editable combo box [widget], made its value with the keyboard's action or the button. */
@Composable
private fun OtherValue(widget: FormWidget, onChoose: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(if (widget.options.any { it.value == widget.value }) "" else widget.value) }
    val use = { if (text.isNotBlank()) onChoose(text) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(bottom = 8.dp)
            .testTag(FIELD_OTHER_VALUE_TAG),
        label = { Text(stringResource(R.string.viewer_fill_other_value)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { use() }),
        trailingIcon = {
            IconButton(onClick = use, enabled = text.isNotBlank()) {
                BitmapIcon(UiR.drawable.ic_check_24, contentDescription = stringResource(R.string.viewer_fill_use_value))
            }
        },
    )
}

/** A row choosing one option, the whole row being the control. */
@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row is the control; the button only shows its state.
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

/** A row choosing an option among others, or not, the whole row being the control. */
@Composable
private fun CheckRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * The system's date picker for the date field [widget], on its date (or today, for a field without one it can read), which
 * writes the date picked in the field's own pattern, keeping a time the field has; Clear empties a field that has a value.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(widget: FormWidget, onChoose: (String) -> Unit, onDismiss: () -> Unit) {
    val current = remember(widget) { FieldDates.parse(widget.value, widget.datePattern) }
    val years = DatePickerDefaults.YearRange
    val shown = current?.toLocalDate()?.takeIf { it.year in years }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = shown?.let(::millisOf),
        initialDisplayedMonthMillis = millisOf(shown ?: LocalDate.now()),
        yearRange = years,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(FIELD_DATE_TAG),
        confirmButton = {
            DialogButtons(Modifier.padding(horizontal = 12.dp)) {
                if (widget.value.isNotEmpty()) {
                    PlainButton(onClick = { onChoose("") }) { Text(stringResource(R.string.viewer_fill_clear)) }
                }
                PlainButton(onClick = onDismiss) { Text(stringResource(UiR.string.ui_cancel)) }
                val picked = state.selectedDateMillis
                PlainButton(
                    onClick = {
                        if (picked != null) {
                            val time = current?.toLocalTime() ?: LocalTime.MIDNIGHT
                            onChoose(FieldDates.format(dateOf(picked).atTime(time), widget.datePattern))
                        }
                    },
                    enabled = picked != null,
                ) { Text(stringResource(UiR.string.ui_ok)) }
            }
        },
    ) {
        DatePicker(state)
    }
}

/** The date picker's time of [date]: its start in UTC, as the picker counts. */
private fun millisOf(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun dateOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
