// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.CreateReply;
import eu.gn33.papricot.core.engine.ipc.EngineProcessInfo;
import eu.gn33.papricot.core.engine.ipc.FontReply;
import eu.gn33.papricot.core.engine.ipc.OpenReply;

/** Entry point of the isolated engine process. Implemented by EngineService, used by RemoteDocumentEngine. */
interface IEngineService {
    /** Opens the document read from a seekable file descriptor. The engine keeps its own copy of the descriptor. */
    OpenReply openFile(in ParcelFileDescriptor document, @nullable String password);

    /** Opens the document held in shared memory, for sources that are not files. */
    OpenReply openMemory(in SharedMemory document, @nullable String password);

    /** Begins a PDF made of whole documents in target, an empty private file. */
    CreateReply create(in ParcelFileDescriptor target);

    /** Reads the font in file, or in memory if that is null, and writes it anew into target, an empty private file. */
    FontReply readFont(in @nullable ParcelFileDescriptor file, in @nullable SharedMemory memory, in ParcelFileDescriptor target);

    /** Facts about the engine process, used by tests and diagnostics. */
    EngineProcessInfo describeProcess();

    /**
     * Debuggable builds only: ends the engine process with signal: SIGSEGV, like a native crash, or SIGKILL, as Android
     * ends it when memory runs out.
     */
    void crashForTesting(int signal);
}
