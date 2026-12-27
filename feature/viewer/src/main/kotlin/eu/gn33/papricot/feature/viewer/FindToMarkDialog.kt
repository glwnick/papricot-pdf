// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.PrivateKeyboard
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import eu.gn33.papricot.core.ui.R as UiR

/** Test tags of the dialog that finds what to mark, of its field for words, and of the list of what it found. */
internal const val FIND_TO_MARK_DIALOG_TAG: String = "find_to_mark_dialog"
internal const val FIND_TO_MARK_FIELD_TAG: String = "find_to_mark_field"
internal const val FIND_TO_MARK_LIST_TAG: String = "find_to_mark_list"

/** What the reader looks for: the [words] they write, or a [pattern]. */
private class Sought(
    val words: TextFieldState,
    pattern: MutableState<RedactionPattern?>,
    matchCase: MutableState<Boolean>,
    wholeWords: MutableState<Boolean>,
) {
    var pattern: RedactionPattern? by pattern
    var matchCase: Boolean by matchCase
    var wholeWords: Boolean by wholeWords

    /** Null while nothing is written. */
    val wanted: Wanted?
        get() {
            val text = words.text.toString()
            return pattern?.let(Wanted::Shape) ?: if (text.isBlank()) null else Wanted.Words(SearchQuery(text, matchCase, wholeWords))
        }
}

/**
 * Finds words, addresses and numbers everywhere in the document to mark them for [redaction] (docs/adr/0080-redaction.md), and
 * lists them for the reader to look through first.
 */
@Composable
internal fun FindToMarkDialog(redaction: PageRedaction, onDismiss: () -> Unit) {
    val finder = redaction.finder
    val sought = Sought(
        rememberTextFieldState(),
        rememberSaveable { mutableStateOf(null) },
        rememberSaveable { mutableStateOf(false) },
        rememberSaveable { mutableStateOf(false) },
    )
    var isMarking by remember { mutableStateOf(false) }
    val wanted = sought.wanted
    // Anew also when what was found before was let go, as the document changed.
    LaunchedEffect(wanted, finder.progress == RedactionFinder.Progress.Idle) { if (!isMarking) finder.find(wanted) }
    val close = {
        finder.forget()
        onDismiss()
    }
    val isDone = finder.progress == RedactionFinder.Progress.Done || finder.progress == RedactionFinder.Progress.TooMany
    AlertDialog(
        onDismissRequest = { if (!isMarking) close() },
        modifier = Modifier.testTag(FIND_TO_MARK_DIALOG_TAG),
        title = { Text(stringResource(R.string.viewer_redact_find_title)) },
        text = {
            // Scrolled as a whole, with thousands of matches at its end.
            LazyColumn(Modifier.testTag(FIND_TO_MARK_LIST_TAG)) {
                item("sought") { SoughtChoice(sought) }
                item("state") { FinderState(finder, isMarking) }
                if (isDone && finder.found.isNotEmpty()) matches(finder, redaction.document.pageLabels, isEnabled = !isMarking)
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = close, enabled = !isMarking) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(
                    onClick = {
                        isMarking = true
                        redaction.mark(finder.chosen.map { DocumentEdit.RedactionArea(PageIndex(it.page), it.areas) }, then = close)
                    },
                    // Not before the end, or what comes after would be missed.
                    enabled = isDone && finder.chosenCount > 0 && !isMarking,
                ) { Text(stringResource(R.string.viewer_redact_mark_button)) }
            }
        },
    )
}

/** Takes what the reader looks for. */
@Composable
private fun SoughtChoice(sought: Sought) {
    Column {
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pattern in listOf(null) + RedactionPattern.entries) {
                Chip(stringResource(pattern.label), sought.pattern == pattern, Role.RadioButton) { sought.pattern = pattern }
            }
        }
        if (sought.pattern == null) {
            // What is redacted is nobody's business, the keyboard's neither.
            PrivateKeyboard {
                OutlinedTextField(
                    state = sought.words,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(FIND_TO_MARK_FIELD_TAG),
                    label = { Text(stringResource(R.string.viewer_redact_find_words)) },
                    inputTransformation = InputTransformation.maxLengthTrim(SearchQuery.MAX_LENGTH),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(stringResource(R.string.viewer_search_match_case), sought.matchCase, Role.Checkbox) {
                    sought.matchCase = !sought.matchCase
                }
                Chip(stringResource(R.string.viewer_search_whole_words), sought.wholeWords, Role.Checkbox) {
                    sought.wholeWords = !sought.wholeWords
                }
            }
        }
    }
}

private val RedactionPattern?.label: Int
    get() = when (this) {
        null -> R.string.viewer_redact_find_words
        RedactionPattern.Email -> R.string.viewer_redact_find_emails
        RedactionPattern.Phone -> R.string.viewer_redact_find_phones
        RedactionPattern.Card -> R.string.viewer_redact_find_cards
    }

@Composable
private fun Chip(label: String, isOn: Boolean, itsRole: Role, onClick: () -> Unit) {
    FilterChip(
        selected = isOn,
        onClick = onClick,
        label = { Text(label) },
        modifier = Modifier.semantics { role = itsRole },
        leadingIcon = if (isOn) {
            { BitmapIcon(UiR.drawable.ic_check_24, contentDescription = null, iconSize = FilterChipDefaults.IconSize) }
        } else {
            null
        },
    )
}

/** How far [finder] is, or what it did not find or cannot. */
@Composable
private fun FinderState(finder: RedactionFinder, isMarking: Boolean) {
    val progress = finder.progress
    if (progress == RedactionFinder.Progress.Idle && !isMarking) return
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            isMarking -> LinearProgressIndicator(Modifier.fillMaxWidth())
            progress == RedactionFinder.Progress.Searching -> AfterShortDelay {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.viewer_search_running))
                    LinearProgressIndicator(progress = { finder.portion }, Modifier.fillMaxWidth())
                }
            }
            else -> Column(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (line in outcomeOf(finder)) Text(line)
            }
        }
    }
}

/** What to know about what [finder] found, besides the list of it. */
@Composable
private fun outcomeOf(finder: RedactionFinder): List<String> = buildList {
    val marked = finder.alreadyMarked
    if (finder.progress == RedactionFinder.Progress.TooMany) add(stringResource(R.string.viewer_redact_find_too_many))
    if (marked > 0) {
        add(pluralStringResource(R.plurals.viewer_redact_find_marked, marked, marked))
    } else if (finder.found.isEmpty()) {
        add(stringResource(R.string.viewer_search_none))
    }
    val unread = finder.unreadable
    if (unread > 0) add(pluralStringResource(R.plurals.viewer_redact_find_unread, unread, unread))
    add(stringResource(R.string.viewer_redact_find_pictures))
}

/** Every match with its box to leave it out, and one for all of them. */
private fun LazyListScope.matches(finder: RedactionFinder, labels: PageLabels, isEnabled: Boolean) {
    item("all") {
        val chosen = finder.chosenCount
        val state = when (chosen) {
            0 -> ToggleableState.Off
            finder.found.size -> ToggleableState.On
            else -> ToggleableState.Indeterminate
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .heightIn(min = 48.dp)
                .triStateToggleable(state, isEnabled, Role.Checkbox) { finder.chooseAll(state != ToggleableState.On) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TriStateCheckbox(state, onClick = null, enabled = isEnabled)
            Text(
                stringResource(R.string.viewer_redact_find_all),
                Modifier.weight(1f).padding(start = 16.dp),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.viewer_search_count, chosen, finder.found.size),
                Modifier.padding(start = 16.dp),
                // It starts with a number, which says nothing about its direction.
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
            )
        }
    }
    items(finder.found, key = { it.key }, contentType = { FoundToMark::class }) { MatchRow(it, finder, labels, isEnabled) }
}

/** The words around [match], with it in bold, and its page. */
@Composable
private fun MatchRow(match: FoundToMark, finder: RedactionFinder, labels: PageLabels, isEnabled: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(finder.isChosen(match), isEnabled, Role.Checkbox) { finder.choose(match, it) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = finder.isChosen(match), onCheckedChange = null, enabled = isEnabled)
        Text(
            text = remember(match) { match.excerpt.withMatchInBold() },
            modifier = Modifier.weight(1f).padding(start = 16.dp),
            // In the document's language, whatever the app's.
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (LocalDensity.current.fontScale >= LARGE_TEXT) MAX_LINES * 2 else MAX_LINES,
            overflow = TextOverflow.Ellipsis,
        )
        val caption = pageCaption(match.page, labels)
        Text(
            text = pageName(match.page, labels),
            modifier = Modifier.padding(start = 16.dp).semantics { contentDescription = caption },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
        )
    }
}

/** Enough for the match to be on them, twice as many once text is large: nothing is marked that the reader could not see here. */
private const val MAX_LINES = 3
private const val LARGE_TEXT = 1.5f
