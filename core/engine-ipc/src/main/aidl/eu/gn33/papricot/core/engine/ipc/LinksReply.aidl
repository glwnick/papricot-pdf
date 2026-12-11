// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.LinkParcel;

parcelable LinksReply {
    int error;
    @nullable LinkParcel[] links;
}
