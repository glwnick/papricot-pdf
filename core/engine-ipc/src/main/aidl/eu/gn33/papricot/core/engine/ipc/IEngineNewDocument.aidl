// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.IEngineSession;

/**
 * One PDF being made of whole documents in the engine process (docs/adr/0070-merging.md). Exceptions and error codes are as
 * in IEngineSession.
 */
interface IEngineNewDocument {
    /** Adds all pages of source, a session of this process, and returns an error code; cancel(requestId) aborts it. */
    int add(long requestId, IEngineSession source, @nullable String title);

    oneway void cancel(long requestId);

    /** Ends the file, checks it, and returns an error code. */
    int finish();

    oneway void close();
}
