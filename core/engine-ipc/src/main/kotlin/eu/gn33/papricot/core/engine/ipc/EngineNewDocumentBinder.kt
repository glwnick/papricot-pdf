// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.NewDocument

/**
 * Engine side of one [document] being made of others (docs/adr/0070-merging.md), written into [target]. Closes both when the
 * app closes it. Failures reach the app as [EngineCalls] tells them.
 */
internal class EngineNewDocumentBinder(private val document: NewDocument, private val target: AutoCloseable) :
    IEngineNewDocument.Stub() {
    private val calls = EngineCalls()

    override fun add(requestId: Long, source: IEngineSession, title: String?): Int {
        // Binder gives back the very object this process sent.
        require(source is EngineSessionBinder) { "Not a session of this process" }
        return calls.run(requestId) { document.add(source.session, title) }
    }

    override fun cancel(requestId: Long) = calls.cancel(requestId)

    override fun finish(): Int = calls.run { document.finish() }

    override fun close() {
        document.close()
        target.close()
    }
}
