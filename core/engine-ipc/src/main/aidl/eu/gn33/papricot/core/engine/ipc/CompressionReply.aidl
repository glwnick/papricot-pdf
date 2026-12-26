// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.IEngineCompression;

/** Reply to IEngineSession.startCompressing: compression unless error is one of EngineProtocol's ERROR_ codes. */
parcelable CompressionReply {
    int error;
    @nullable IEngineCompression compression;
}
