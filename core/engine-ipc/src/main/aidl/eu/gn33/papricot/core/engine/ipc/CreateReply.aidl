// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.IEngineNewDocument;

/** Reply to IEngineService.create: document unless error is one of EngineProtocol's ERROR_ codes. */
parcelable CreateReply {
    int error;
    @nullable IEngineNewDocument document;
}
