// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** Reply to IEngineService.readFont: error is one of EngineProtocol's codes, reading one of its FONT_ ones if error is OK. */
parcelable FontReply {
    int error;
    int reading;
    String family = "";
    String style = "";
    boolean bold;
    boolean italic;
}
