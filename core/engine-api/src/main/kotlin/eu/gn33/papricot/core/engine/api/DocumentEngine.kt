// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/**
 * Opens documents. The only way the rest of the app reaches a PDF engine.
 *
 * The real implementation talks to MuPDF in an isolated process; tests use `FakeDocumentEngine` from `:core:testing`.
 * Both must pass `DocumentEngineContract` from `:core:testing`.
 */
interface DocumentEngine {
    /**
     * Opens [source], unlocking it with [password] if the document is encrypted.
     *
     * Opening is stateless: to retry with another password, call [open] again.
     * A password given for a document that needs none is ignored.
     * The caller keeps ownership of [source] and must keep it open until every session opened from it is closed.
     */
    suspend fun open(source: DocumentSource, password: DocumentPassword? = null): OpenResult

    /**
     * Begins a new PDF in [target], an empty private file, to be made of whole documents (docs/adr/0070-merging.md). The
     * caller keeps [target] and must keep it open until the [NewDocument] is closed. Throws [java.io.IOException] if
     * [target] cannot be written, and [EngineDiedException].
     */
    suspend fun create(target: WritableDocumentFile): NewDocument
}

/** Outcome of [DocumentEngine.open]. */
sealed interface OpenResult {
    /** The document is open; close [session] when done with it. */
    class Opened(val session: DocumentSession) : OpenResult {
        override fun toString(): String = "Opened(pageCount=${session.info.pageCount})"
    }

    /** The document is encrypted and no password was given. */
    data object PasswordRequired : OpenResult

    /** The document is encrypted and the given password does not unlock it. */
    data object IncorrectPassword : OpenResult

    /** The document could not be opened. */
    data class Failed(val reason: OpenFailure) : OpenResult
}

/** Why a document could not be opened. */
enum class OpenFailure {
    /** The content is not a supported document, or is damaged beyond repair. */
    Unreadable,

    /** Reading from the source failed, for example because the file went away. */
    ReadError,

    /** The engine process stopped while opening; opening again starts a new one. */
    EngineDied,
}

/**
 * A document password. It lives only in memory and is never logged: [toString] hides it.
 * Callers must not persist it anywhere.
 */
class DocumentPassword(val value: String) {
    override fun toString(): String = "DocumentPassword(hidden)"
}
