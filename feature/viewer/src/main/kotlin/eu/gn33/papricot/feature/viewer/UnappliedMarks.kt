// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.model.AnnotationKind
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tells the reader that the document of [session] has marks for redaction that were not applied, which hide nothing yet
 * (docs/adr/0080-redaction.md), before it is saved, through [prompts], or leaves the app another way ([asking]). Going on
 * passes it, and it is told again only once more was marked. It counts them in its [turns] with the edits, after those on
 * their way. Only used on the main thread.
 */
@Stable
internal class UnappliedMarks(
    private val session: DocumentSession,
    private val prompts: ChangesPrompts,
    private val turns: Mutex,
) {
    /** What waits for the reader, who is told of [count] marks: [goOn] does it. */
    class Waiting(val count: Int, val goOn: () -> Unit)

    /** What the document would leave the app by, while the reader is told; saves are told of by the prompts. */
    var asking: Waiting? by mutableStateOf(null)
        private set

    /** How many marks the reader was told of and went on. */
    private var accepted = 0

    /** How often the reader gave up, or the screen went away. */
    private var dismissals = 0

    /** How many marks there are, once counted; null after a change, and not used while [underWay] is not 0. */
    private var known: Int? = null

    /** How many changes wait for their turn, or are being made. */
    private var underWay = 0

    /** Makes [change], an edit or one taken back, when it is its turn; there may be other marks afterwards. */
    suspend fun <T> changing(change: suspend () -> T): T {
        underWay++
        try {
            return turns.withLock { change() }
        } finally {
            known = null
            underWay--
        }
    }

    /** [edit] was made. */
    fun made(edit: DocumentEdit) {
        val marks = edit is DocumentEdit.MarkForRedaction ||
            edit is DocumentEdit.AddAnnotation && edit.content.kind == AnnotationKind.Redact
        if (marks) accepted = 0
    }

    /**
     * Whether a save, into a [copy] or the document's file, waits for the reader. Throws
     * [eu.gn33.papricot.core.engine.api.EngineDiedException] if the engine stopped.
     */
    suspend fun saveWaits(copy: Boolean): Boolean {
        val count = countUntold()
        if (count > 0) prompts.warn(ChangesPrompt.Marks(count, copy))
        return count > 0
    }

    /**
     * Whether [goOn], by which the document leaves the app, waits for the reader, or for nothing, as the screen it is of went
     * away meanwhile; throws as [saveWaits] does.
     */
    suspend fun waits(goOn: () -> Unit): Boolean {
        val before = dismissals
        val count = countUntold()
        if (dismissals != before) return true
        asking = if (count > 0) Waiting(count, goOn) else null
        return count > 0
    }

    private suspend fun countUntold(): Int {
        val count = try {
            // Not asked again while nothing changes them: the engine may still be ending something else the reader stopped.
            known?.takeIf { underWay == 0 } ?: turns.withLock { session.pendingRedactions(withTitles = false).marks.also { known = it } }
        } catch (expected: DocumentDamagedException) {
            // It never keeps the reader from saving.
            0
        }
        return if (count <= accepted) 0 else count
    }

    /** The reader saves with the marks as they are. */
    fun accept(marks: ChangesPrompt.Marks) {
        accepted = marks.count
        prompts.warned()
    }

    /** The reader goes on with what was [asking]. */
    fun accept() {
        val waiting = asking ?: return
        accepted = waiting.count
        asking = null
        waiting.goOn()
    }

    /** The reader does not go on, or the screen that asked is gone. */
    fun dismiss() {
        dismissals++
        asking = null
    }
}
