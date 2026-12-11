// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the field with what to look for. */
internal const val SEARCH_FIELD_TAG: String = "search_field"

/** In place of the viewer's top bar, and as high ([height]): what to look for, and how. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchBar(mode: SearchMode, height: Dp, onClose: () -> Unit) {
    val input = mode.input
    Column {
        TopAppBar(
            title = { SearchField(mode) },
            navigationIcon = { BarButton(UiR.drawable.ic_arrow_back_24, stringResource(R.string.viewer_search_close), onClose) },
            actions = {
                if (input.text.text.isNotEmpty()) {
                    BarButton(
                        R.drawable.ic_clear_24,
                        stringResource(R.string.viewer_search_clear),
                        onClick = {
                            input.text.clearText()
                            mode.fieldFocus.requestFocus()
                        },
                    )
                }
                SearchOptions(input)
            },
            expandedHeight = height,
            windowInsets = ViewerBars.insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun SearchField(mode: SearchMode) {
    TextField(
        state = mode.input.text,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(mode.fieldFocus)
            .onFocusChanged { mode.isTyping = it.isFocused }
            .onPlaced {
                if (mode.isFieldWanted) {
                    mode.isFieldWanted = false
                    mode.fieldFocus.requestFocus()
                }
            }
            .testTag(SEARCH_FIELD_TAG),
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text(stringResource(R.string.viewer_search_hint), maxLines = 1) },
        inputTransformation = InputTransformation.maxLengthTrim(SearchQuery.MAX_LENGTH),
        lineLimits = TextFieldLineLimits.SingleLine,
        // The bar is its container.
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        contentPadding = PaddingValues(),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        // It searches as the reader types; now they want to see.
        onKeyboardAction = { mode.leaveField() },
    )
}

/** How to match. Each choice applies at once, behind the menu. */
@Composable
private fun SearchOptions(input: SearchInput) {
    var expanded by remember { mutableStateOf(false) }
    val inUse = input.matchCase || input.wholeWords
    val inUseText = stringResource(R.string.viewer_search_options_on)
    Box {
        BarButton(
            UiR.drawable.ic_more_vert_24,
            stringResource(R.string.viewer_search_options),
            onClick = { expanded = true },
            modifier = if (inUse) Modifier.semantics { stateDescription = inUseText } else Modifier,
            tint = if (inUse) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Option(stringResource(R.string.viewer_search_match_case), input.matchCase) { input.matchCase = it }
            Option(stringResource(R.string.viewer_search_whole_words), input.wholeWords) { input.wholeWords = it }
        }
    }
}

@Composable
private fun Option(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = { onChange(!checked) },
        modifier = Modifier.semantics { toggleableState = ToggleableState(checked) },
        trailingIcon = { Checkbox(checked, onCheckedChange = null, Modifier.clearAndSetSemantics {}) },
    )
}
