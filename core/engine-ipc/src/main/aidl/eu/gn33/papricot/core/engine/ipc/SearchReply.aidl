// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.SearchHitParcel;

/** Some of a page's matches. more is true if matches follow that did not fit this reply. */
parcelable SearchReply {
    int error;
    @nullable SearchHitParcel[] hits;
    boolean more;
}
