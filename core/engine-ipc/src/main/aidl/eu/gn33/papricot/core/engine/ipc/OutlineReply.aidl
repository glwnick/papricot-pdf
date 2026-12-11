// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.OutlineEntryParcel;

/**
 * Part of the outline, flattened in pre-order; each entry's depth gives the nesting. more is true if entries follow that
 * did not fit this reply.
 */
parcelable OutlineReply {
    int error;
    @nullable OutlineEntryParcel[] entries;
    boolean more;
}
