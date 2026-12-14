// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentSession

/** What the reader is asked before signatures break. */
internal enum class SignatureQuestion {
    /** Before the first edit of a document that is saved in full. */
    Editing,

    /** Before the first save of a document the engine repaired while reading it, so it is saved in full after all. */
    Saving,
}

/**
 * Whether the reader accepted that saving the document of [session] breaks its signatures (docs/adr/0036-saving.md).
 * A document saved in full from the start asks before its first edit; one the engine repaired only while reading it
 * asks before its first save.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class SignatureConsent(private val session: DocumentSession) {
    private val signed = session.info.signatureCount > 0

    /** Whether a save breaks the document's signatures: it has some, and a save writes it anew. */
    val breaksSignatures: Boolean = signed && session.info.savedInFull

    /** Whether edits may be made: always, unless they would break signatures and the reader did not accept that yet. */
    var editingAllowed: Boolean by mutableStateOf(!breaksSignatures)
        private set

    /** What the reader is being asked, if anything. */
    var asking: SignatureQuestion? by mutableStateOf(null)
        private set

    private var accepted = false

    /** What to do once the reader accepted. */
    private var afterAllowing: (() -> Unit)? = null

    /** Runs [then], a way into editing, now if edits are allowed, otherwise once the reader accepted them. */
    fun startEditing(then: () -> Unit) {
        if (editingAllowed) then() else ask(SignatureQuestion.Editing, then)
    }

    /**
     * Whether a save now waits for the reader, as it would break signatures they did not accept to break: the engine
     * found the document damaged after it opened and repaired it, so it is written in full after all. If so, [then]
     * makes the same save again once they accept.
     */
    suspend fun saveWaits(then: () -> Unit): Boolean {
        if (accepted || !signed || !session.editState().savesInFull) return false
        ask(SignatureQuestion.Saving, then)
        return true
    }

    private fun ask(question: SignatureQuestion, then: () -> Unit) {
        afterAllowing = then
        asking = question
    }

    /** The reader accepted that edits break the document's signatures. */
    fun allow() {
        editingAllowed = true
        accepted = true
        asking = null
        afterAllowing?.let { start ->
            afterAllowing = null
            start()
        }
    }

    /** The reader did not accept. */
    fun dismiss() {
        afterAllowing = null
        asking = null
    }
}
