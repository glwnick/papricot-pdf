// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tells the reader before a save that fields the form of [session] requires are still empty, which they may have missed
 * (docs/adr/0054-reset-flatten-xfa.md): a warning in [prompts], which saving anyway passes. Only of a form they filled
 * in here, not of one they reset to be empty, and again only once they filled in more of it, or more is missing. It
 * counts them in its [turns] with the edits, after those on their way. Only used on the main thread.
 */
@Stable
internal class MissingFieldsCheck(
    private val session: DocumentSession,
    private val prompts: ChangesPrompts,
    private val turns: Mutex,
) {
    /** Whether the reader filled in the form, and whether they did since they last reset it. */
    private var everFilled = false
    private var filled = false

    /** How many missing fields the reader was told of and saved anyway. */
    private var accepted = 0

    /** [edit] was made. */
    fun made(edit: DocumentEdit) {
        when (edit) {
            is DocumentEdit.FieldEdit -> {
                everFilled = true
                filled = true
                accepted = 0
            }
            DocumentEdit.ResetForm -> filled = false
            else -> Unit
        }
    }

    /** An edit was taken back or made again: one of these may have been the reset. */
    fun stepped() {
        filled = everFilled
    }

    /**
     * Whether a save, into a [copy] or the document's file, waits for the reader, who is being told what is missing.
     * Throws [eu.gn33.papricot.core.engine.api.EngineDiedException] if the engine stopped.
     */
    suspend fun saveWaits(copy: Boolean): Boolean {
        if (!filled) return false
        val missing = try {
            turns.withLock { session.countMissingFields() }
        } catch (expected: DocumentDamagedException) {
            // It never keeps the reader from saving.
            0
        }
        if (missing <= accepted) return false
        prompts.warn(ChangesPrompt.Missing(missing, copy))
        return true
    }

    /** The reader saves with [missing] fields empty. */
    fun accept(missing: ChangesPrompt.Missing) {
        accepted = missing.count
        prompts.warned()
    }
}
