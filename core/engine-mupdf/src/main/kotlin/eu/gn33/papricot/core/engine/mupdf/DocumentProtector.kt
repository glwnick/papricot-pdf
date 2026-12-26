// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import java.io.IOException
import java.text.Normalizer

/**
 * Writes a document with another protection (docs/adr/0074-password-protection.md).
 * Only used under the session's document lock.
 */
internal object DocumentProtector {
    /**
     * Whether whoever opened [document] with [opened] may change its protection, being allowed everything or knowing the
     * [owner]'s password. The document stays open as it was.
     */
    fun mayProtect(document: Document, opened: DocumentPassword?, owner: DocumentPassword?): Boolean {
        if (securityOf(document).denied.isEmpty()) return true
        if (owner == null) return false
        // MuPDF reads with the password given last, and a wrong one leaves it unable to.
        try {
            return document.opensWith(owner) && securityOf(document).denied.isEmpty()
        } finally {
            // As the document was opened: without a password if that is possible, whatever was given.
            val _ = document.authenticatePassword("") || opened != null && document.opensWith(opened)
        }
    }

    /**
     * Writes [document], which has the edits [saves] knows of, into [target] with [protection], and checks it there.
     * Without the objects nothing refers to any more: the old protection is one of them. Throws as
     * [DocumentJournal.writeChecked] does.
     */
    fun write(journal: DocumentJournal, document: PDFDocument, target: WritableDocumentFile, protection: Protection, saves: SessionSaves) {
        journal.writing { DocumentWriter.write(document, target, optionsFor(protection)) }
        journal.writtenInFull()
        val passwords = protection as? Protection.Passwords
        val written = WrittenDocumentCheck.reopen(target, passwords?.open, document, saves.editedPages, saves.pagesChanged)
        try {
            if (securityOf(written) != securityIn(protection)) throw IOException("The written document has another protection")
            if (passwords != null && !(written.opensWith(passwords.owner) && securityOf(written).denied.isEmpty())) {
                throw IOException("The written document does not take its owner's password")
            }
        } finally {
            written.destroy()
        }
    }

    private fun securityIn(protection: Protection): DocumentSecurity = when (protection) {
        Protection.None -> DocumentSecurity()
        is Protection.Passwords -> DocumentSecurity(Encryption(EncryptionMethod.Aes, KEY_BITS), protection.denied)
    }

    /** MuPDF's options as the query of an address, where any byte can be written, so a password can hold anything. */
    private fun optionsFor(protection: Protection): String = when (protection) {
        Protection.None -> "?garbage=yes&encrypt=none"
        is Protection.Passwords -> buildString {
            append("?garbage=yes&encrypt=aes-256&permissions=").append(permissionFlags(DocumentPermission.entries - protection.denied))
            append("&owner-password=").append(escaped(protection.owner))
            protection.open?.let { append("&user-password=").append(escaped(it)) }
        }
    }

    private fun escaped(password: DocumentPassword): String =
        password.composed.toByteArray().joinToString("") { "%%%02X".format(it) }

    private const val KEY_BITS = 256
}

/**
 * Whether [password] opens this document, or does as another keyboard or app may have written it: composed, as Papricot protects
 * documents, or prepared as the standard says (SASLprep, RFC 4013), where a full-width letter is a plain one.
 */
internal fun Document.opensWith(password: DocumentPassword): Boolean =
    setOf(password.value, password.composed, prepared(password.value)).any(::authenticatePassword)

private fun prepared(password: String): String =
    Normalizer.normalize(password.replace(OTHER_SPACES, " ").replace(MAPPED_TO_NOTHING, ""), Normalizer.Form.NFKC)

/** Spaces other than the plain one (RFC 3454, table C.1.2). */
private val OTHER_SPACES = Regex("[\\u00A0\\u1680\\u2000-\\u200B\\u202F\\u205F\\u3000]")

/** What is left out of a prepared password (RFC 3454, table B.1), but for the space of no width, which is a space above. */
private val MAPPED_TO_NOTHING = Regex("[\\u00AD\\u034F\\u1806\\u180B-\\u180D\\u200C\\u200D\\u2060\\uFE00-\\uFE0F\\uFEFF]")
