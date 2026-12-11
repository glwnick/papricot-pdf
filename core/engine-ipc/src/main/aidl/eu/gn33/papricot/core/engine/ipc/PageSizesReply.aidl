// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** Width and height of each page in turn; NaN for a page that cannot be loaded. */
parcelable PageSizesReply {
    int error;
    @nullable float[] sizes;
}
