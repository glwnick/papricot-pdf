// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.DocumentPermission
import java.text.Normalizer

/** How a session protects its document with passwords, or no longer (docs/adr/0074-password-protection.md). */
interface DocumentProtecting {
    /**
     * Writes the document with its edits and [protection], in place of the one it has, into [target], an empty private file,
     * then opens what it wrote and checks it: it takes the passwords, has the same pages and every edit.
     *
     * Only the owner changes the protection of a document that does not allow its reader everything
     * ([DocumentSecurity.denied][eu.gn33.papricot.core.model.DocumentSecurity.denied]): unless [owner] is the owner's password
     * of such a document, this returns false, having written nothing. Of any other document [owner] is ignored.
     *
     * The session goes on as before, with its unsaved edits and its undo steps, and the caller owns [target] either way.
     * Written anew, the document's signatures break, and what the session saves from then on is written in full too.
     *
     * Throws [DocumentDamagedException] if writing fails or what was written does not pass the check, and
     * [IllegalStateException] if the document is not a PDF. Cancelling the call does not stop it once it has begun.
     */
    suspend fun protect(protection: Protection, target: WritableDocumentFile, owner: DocumentPassword? = null): Boolean
}

/** The protection a document is given. */
sealed interface Protection {
    /** None: anyone opens it and does everything. */
    data object None : Protection

    /**
     * AES-256: the document opens with [open], or without a password if null, and then does not allow what is in [denied],
     * which other apps may ignore. With [owner], which may be the same if nothing is denied, everything is allowed.
     */
    class Passwords(
        val open: DocumentPassword?,
        val owner: DocumentPassword,
        val denied: Set<DocumentPermission> = emptySet(),
    ) : Protection {
        init {
            require(owner.isUsable && open?.isUsable != false) { "A password is empty or too long" }
            require(open != null || denied.isNotEmpty()) { "Nothing would be protected" }
            require(denied.isEmpty() || open?.composed != owner.composed) { "The password that opens it would allow everything" }
        }

        override fun toString(): String = "Passwords(hidden, denied=$denied)"
    }
}

/**
 * A document password. It lives only in memory and is never logged: [toString] hides it.
 * Callers must not persist it anywhere.
 */
class DocumentPassword(val value: String) {
    /**
     * The password as documents are protected with it: each accented letter one character, however the keyboard wrote it
     * (Unicode's NFC).
     */
    val composed: String get() = Normalizer.normalize(value, Normalizer.Form.NFC)

    /** Whether a document can be protected with it: not empty, and no longer than the [MAX_BYTES] that count. */
    val isUsable: Boolean get() = value.isNotEmpty() && composed.toByteArray().size <= MAX_BYTES

    override fun toString(): String = "DocumentPassword(hidden)"

    companion object {
        /** How much of a password counts, in UTF-8 (ISO 32000-2, 7.6.4.3.3): what comes after it would make no difference. */
        const val MAX_BYTES: Int = 127
    }
}
