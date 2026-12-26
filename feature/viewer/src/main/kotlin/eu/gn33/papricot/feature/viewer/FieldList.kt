// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.TreeMap

/**
 * What a row of the list of fields shows of a field to fill in or sign (docs/adr/0052-field-navigation.md): the widget [id] on
 * [page] it is first shown at, its [name] in the file and its [label], its [kind], and what it [holds] as its page shows
 * it: empty for nothing, for a button that is on, and for a password, which is never kept here.
 */
@Immutable
internal data class ListedField(
    val page: Int,
    val id: WidgetId,
    val name: String,
    val label: String,
    val kind: FieldKind,
    val isDate: Boolean,
    val holds: String,
    val isFilled: Boolean,
    val isPassword: Boolean,
    val isRequired: Boolean,
) {
    /** What makes it one field: its name, which each of its widgets has, or the widget where it has none. */
    val key: String get() = name.ifEmpty { "${id.value}" }

    /** Whether the form asks for a value the field does not have yet. */
    val isMissing: Boolean get() = isRequired && !isFilled

    companion object {
        /** More of a value than its row shows, at most. */
        private const val MAX_TEXT = 200

        /** The value of a button that is off. */
        private const val OFF = "Off"

        fun of(page: Int, widget: FormWidget): ListedField {
            val isButton = widget.kind == FieldKind.Checkbox || widget.kind == FieldKind.RadioButton
            val shown = when {
                isButton || widget.flags.password -> ""
                widget.kind == FieldKind.ListBox -> widget.chosen.joinToString(", ") { widget.shownOf(it) }
                else -> widget.shownOf(widget.value)
            }
            return ListedField(
                page = page,
                id = widget.id,
                name = widget.name,
                label = widget.label,
                kind = widget.kind,
                isDate = widget.isDate,
                holds = shown.trim().take(MAX_TEXT),
                isFilled = widget.value.isNotEmpty() && !(isButton && widget.value == OFF),
                isPassword = widget.flags.password,
                // A signature by hand lies over its field, which stays empty: it is not asked for again.
                isRequired = widget.flags.required && !widget.isSignable,
            )
        }
    }
}

/**
 * The fields to fill in or sign of [session]'s document as a list (docs/adr/0052-field-navigation.md), one row for each however
 * many places show it, in the order a reader goes through them: read page by page while it is [open], from the reader's
 * page to the end and then from the start, each page once [untilIdle] says the pages on screen are drawn, and read again
 * where [versions] says a page changed since. Used on the main thread, with [scope] running its coroutines there.
 * [onEngineDied] runs if the engine does not survive the reading.
 */
@Stable
internal class DocumentFieldList(
    private val session: DocumentSession,
    private val scope: CoroutineScope,
    private val untilIdle: suspend () -> Unit,
    private val versions: PageVersions,
    private val onEngineDied: () -> Unit,
) {
    /** Whether every page was read, and is as it is now. */
    var isRead: Boolean by mutableStateOf(false)
        private set

    /** Every field read so far. */
    var rows: List<ListedField> by mutableStateOf(emptyList())
        private set

    /** Whether only the fields still to be filled in are shown. */
    var onlyMissing: Boolean by mutableStateOf(false)

    private val byPage = TreeMap<Int, List<ListedField>>()
    private val readAt = HashMap<Int, Int>()
    private var job: Job? = null

    /** Reads what is not read yet, or changed since, from [page] on, until [close]. */
    fun open(page: Int = 0) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                // Each change of the document reads the pages it changed again.
                snapshotFlow { versions.latest }.collectLatest { readOutdated(page) }
            } catch (e: CancellationException) {
                throw e
            } catch (expected: EngineDiedException) {
                onEngineDied()
            } catch (expected: IllegalStateException) {
                // Closed meanwhile: there is nothing left to read.
            }
        }
    }

    /** The pages moved: what was read of them is of others by now, and is read again. */
    fun forgetPages() {
        byPage.clear()
        readAt.clear()
        rows = emptyList()
        isRead = false
    }

    /** Stops reading; what was read stays, and [open] goes on from there. */
    fun close() {
        job?.cancel()
        job = null
    }

    private suspend fun readOutdated(from: Int) {
        val count = session.pageCount
        val start = from.coerceIn(0, maxOf(0, count - 1))
        for (page in (start until count).asSequence() + (0 until start)) {
            val version = versions.of(page)
            if (readAt[page] == version) continue
            untilIdle()
            val read = fieldsOn(page)
            // Changed or moved while it was read: it is read again with the rest.
            if (versions.of(page) != version) return
            readAt[page] = version
            val before = byPage[page]
            if (read.isEmpty()) byPage.remove(page) else byPage[page] = read
            if (read != before.orEmpty()) rows = byPage.values.flatten().distinctBy { it.key }
        }
        isRead = true
    }

    private suspend fun fieldsOn(page: Int): List<ListedField> = try {
        session.formWidgets(PageIndex(page)).filter { it.isFillable || it.isSignable }.map { ListedField.of(page, it) }
    } catch (expected: DocumentDamagedException) {
        emptyList()
    }
}
