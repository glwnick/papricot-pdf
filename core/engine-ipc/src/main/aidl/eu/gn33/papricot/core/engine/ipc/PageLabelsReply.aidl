// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * Page label ranges in the order the file lists them, as parallel arrays of equal length: the first page of each range,
 * its style (one of the EngineProtocol LABEL_ constants), prefix and start.
 */
parcelable PageLabelsReply {
    int error;
    @nullable int[] firsts;
    @nullable int[] styles;
    @nullable String[] prefixes;
    @nullable int[] starts;
}
