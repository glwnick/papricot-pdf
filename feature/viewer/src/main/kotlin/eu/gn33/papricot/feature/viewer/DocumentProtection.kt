// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.Protection

/** What the reader asked for: [protection], as the owner of the document if [owner] is given. */
internal class ProtectionRequest(val protection: Protection, val owner: DocumentPassword?)

/**
 * Has [rewrite] give the document of [changes] another protection (docs/adr/0074-password-protection.md).
 * The passwords are held in memory only, and no longer than that takes.
 */
internal class DocumentProtection(private val changes: DocumentChanges, val rewrite: DocumentRewrite) {
    /** Writes the document as [request] says, into its own file, or, [asCopy], into the one the reader is asked for. */
    fun start(request: ProtectionRequest, asCopy: Boolean) = rewrite.start(asCopy) { target ->
        if (changes.session.protect(request.protection, target, request.owner)) {
            opening(request.protection as? Protection.Passwords)
        } else {
            rewrite.refuse(RewriteProblem.WrongOwner)
            null
        }
    }

    /** Whoever protects a document is its owner; one that opens without a password is opened so. */
    private fun opening(passwords: Protection.Passwords?): NewVersion {
        val news = if (passwords == null) R.string.viewer_protect_removed else R.string.viewer_protect_done
        return NewVersion(passwords?.owner?.takeIf { passwords.open != null }, News(news))
    }
}
