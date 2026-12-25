// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.ReadSignatureParcel;

/** The document's signatures from the one asked for on, as many as fit a reply; more if there are others after them. */
parcelable SignaturesReply {
    int error;
    @nullable ReadSignatureParcel[] signatures;
    boolean more;
}
