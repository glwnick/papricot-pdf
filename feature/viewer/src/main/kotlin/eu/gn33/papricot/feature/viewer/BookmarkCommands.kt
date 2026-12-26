// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.Bookmark
import eu.gn33.papricot.core.storage.BookmarkChange
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Test tag of the field in the dialog that names a bookmark. */
internal const val BOOKMARK_NAME_FIELD_TAG: String = "bookmark_name_field"

/**
 * What the reader does with the [bookmarks] of [document] (ADR 0026), and what they are told: bookmarking a page offers to
 * name it, removing it from the top bar offers to bring it back, and a change that cannot be kept says why, in
 * [messages]. [naming] is the page whose bookmark is being named, if any.
 */
@Stable
internal class BookmarkCommands(
    private val document: ShownDocument,
    val bookmarks: DocumentBookmarks,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
    private val resources: Resources,
    naming: MutableState<Int?>,
) {
    var naming: Int? by naming

    /** Bookmarks [page], or removes its bookmark. */
    fun toggle(page: Int) {
        val asked = document.changes.pageIds
        // By the page it is on now, wherever that is once the bookmark is made.
        val name = name(page)
        scope.launch {
            val (removed, change) = bookmarks.toggle(page)
            when {
                change != BookmarkChange.Done -> report(change)
                removed == null -> {
                    val added = resources.getString(R.string.viewer_bookmark_added, name)
                    if (tell(added, R.string.viewer_bookmark_name_action)) naming = document.changes.pageIds.follow(page, asked)
                }
                tell(resources.getString(R.string.viewer_bookmark_removed, name), R.string.viewer_undo) -> {
                    document.changes.pageIds.follow(page, asked)?.let { restore(removed.copy(page = it)) }
                }
            }
        }
    }

    /** The pages moved: the bookmark being named goes with its page, or away with it. */
    fun pagesMoved(pages: MovedPages) {
        naming = naming?.let(pages::of)
    }

    fun rename(page: Int, name: String) {
        scope.launch {
            val change = bookmarks.rename(page, name)
            // Removed meanwhile, as in another window: the name has nowhere to go.
            if (change == BookmarkChange.Unchanged) tell(resources.getString(R.string.viewer_bookmark_gone)) else report(change)
        }
    }

    /** Removes [bookmark] from the panel, which offers to bring it back ([DocumentBookmarks.removed]). */
    fun removeInPanel(bookmark: Bookmark) {
        scope.launch {
            val change = bookmarks.remove(bookmark)
            if (change == BookmarkChange.Done) bookmarks.removed = bookmark else report(change)
        }
    }

    fun restore(bookmark: Bookmark) {
        if (bookmarks.removed == bookmark) bookmarks.removed = null
        scope.launch { report(bookmarks.restore(bookmark)) }
    }

    /** Whether the bookmarks can go into the document's own contents: a PDF's. */
    val canAddToContents: Boolean get() = document.properties.info.version != null

    /**
     * Adds [shown] to the document's contents (docs/adr/0046-outline-stamps-flattening.md), under a heading named as the
     * panel, each titled as the panel shows it, once editing is allowed; those already there are not added again.
     */
    fun addToContents(shown: List<Bookmark>) {
        val entries = shown.take(DocumentEdit.MAX_OUTLINE_ENTRIES).map { bookmark ->
            DocumentEdit.OutlineEntry(entryTitle(bookmark), PageIndex(bookmark.page))
        }
        if (entries.isEmpty()) return
        val heading = resources.getString(R.string.viewer_bookmarks)
        document.changes.consent.startEditing {
            scope.launch {
                try {
                    val result = document.file.edit(DocumentEdit.AddOutlineEntries(heading, entries))
                    if (!result.changedAnything) {
                        tell(resources.getString(R.string.viewer_bookmarks_in_contents))
                    } else {
                        val added = resources.getString(R.string.viewer_bookmarks_added_to_contents, heading)
                        val _ = offerUndo(document.file, messages, resources, added)
                    }
                } catch (expected: EngineException) {
                    // The viewer says so: the engine stopped, or the document is damaged.
                } catch (expected: IllegalStateException) {
                    // Nothing left to undo: another change took it already.
                }
            }
        }
    }

    /** What [bookmark] is called in the contents: its name, or else its page, by the document's own label if it has one. */
    private fun entryTitle(bookmark: Bookmark): String {
        val page = document.pageLabels.label(PageIndex(bookmark.page)).trim().ifEmpty { (bookmark.page + 1).toString() }
        val title = bookmark.name?.trim()?.takeIf { it.isNotEmpty() } ?: resources.getString(R.string.viewer_bookmarks_entry_page, page)
        // Never through the middle of a character written as two.
        val cut = title.take(DocumentEdit.MAX_TITLE).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        return cut.trim()
    }

    private fun name(page: Int): String = pageName(page, document.pageLabels)

    /** Shows [text], with an [action] if there is one; whether the reader took it. */
    private suspend fun tell(text: String, action: Int? = null): Boolean {
        messages.currentSnackbarData?.dismiss()
        val result = messages.showSnackbar(
            text,
            actionLabel = action?.let(resources::getString),
            // Time to read it and decide; Android keeps one with an action longer still while TalkBack is on.
            duration = SnackbarDuration.Long,
        )
        return result == SnackbarResult.ActionPerformed
    }

    /** Tells the reader why a change was not made; nothing for one that was, or one already made (as in another window). */
    private suspend fun report(change: BookmarkChange) {
        when (change) {
            BookmarkChange.Done, BookmarkChange.Unchanged -> Unit
            BookmarkChange.NotKept -> tell(resources.getString(R.string.viewer_bookmarks_not_kept))
            BookmarkChange.Incognito -> tell(resources.getString(R.string.viewer_bookmarks_incognito))
            BookmarkChange.NotSaved -> tell(resources.getString(R.string.viewer_bookmark_not_saved))
        }
    }
}

/** The commands for the [bookmarks] of [document], telling the reader in [messages]; the naming dialog survives rotation. */
@Composable
internal fun rememberBookmarkCommands(
    document: ShownDocument,
    bookmarks: DocumentBookmarks,
    messages: SnackbarHostState
): BookmarkCommands {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val naming = rememberSaveable(document) { mutableStateOf<Int?>(null) }
    return remember(document, bookmarks, messages, resources) { BookmarkCommands(document, bookmarks, scope, messages, resources, naming) }
}

/** Ctrl+D bookmarks the page [page] gives, or removes its bookmark, as in browsers. */
internal fun Modifier.bookmarkKey(commands: BookmarkCommands, page: () -> Int): Modifier = onPreviewKeyEvent { event ->
    val isBookmarkKey = event.isCtrlPressed && event.key == Key.D
    if (isBookmarkKey && event.type == KeyEventType.KeyDown) commands.toggle(page())
    isBookmarkKey
}

/** The dialog that names the bookmark on the page [commands] is naming, if there is one. */
@Composable
internal fun BookmarkNaming(commands: BookmarkCommands, document: ShownDocument) {
    val page = commands.naming ?: return
    // Restored after Android ended the app, it waits for the bookmarks, to start from the name the bookmark has.
    if (commands.bookmarks.state is BookmarksState.Reading) return
    // A bookmark removed meanwhile (by Ctrl+D, say) has nothing left to name.
    val bookmark = commands.bookmarks.on(page)
    if (bookmark == null) {
        LaunchedEffect(Unit) { commands.naming = null }
        return
    }
    BookmarkNameDialog(
        name = bookmark.name.orEmpty(),
        caption = pageCaption(page, document.pageLabels),
        onSave = {
            commands.naming = null
            commands.rename(page, it)
        },
        onDismiss = { commands.naming = null },
    )
}

/** Asks for a bookmark's name, starting from its [name], all selected; [caption] says which page it is on. */
@Composable
private fun BookmarkNameDialog(name: String, caption: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val input = rememberTextFieldState(name, TextRange(0, name.length))
    val focus = remember { FocusRequester() }
    // A focus request before the dialog's field is placed is lost (no keyboard), so it asks once the field is placed.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    val save = { onSave(input.text.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_bookmark_name_title)) },
        text = {
            OutlinedTextField(
                state = input,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onPlaced { placed = true }
                    .testTag(BOOKMARK_NAME_FIELD_TAG),
                label = { Text(stringResource(R.string.viewer_bookmark_name_label)) },
                supportingText = { Text(caption + "\n" + stringResource(R.string.viewer_bookmark_name_help)) },
                inputTransformation = NameLength,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                onKeyboardAction = { save() },
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = save) { Text(stringResource(R.string.viewer_bookmark_save)) }
            }
        },
    )
}

/** Cuts a name at [Bookmark.MAX_NAME_LENGTH] characters, never in the middle of one ([Bookmark.cut]). */
private object NameLength : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (length > Bookmark.MAX_NAME_LENGTH) {
            val kept = Bookmark.cut(asCharSequence().toString())
            replace(kept.length, length, "")
        }
    }
}
