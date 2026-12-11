// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** A link: page is -1 for an external uri; x and y are NaN when the destination has no point. */
parcelable LinkParcel {
    float left;
    float top;
    float right;
    float bottom;
    int page;
    float x;
    float y;
    @nullable String uri;
}
