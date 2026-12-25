// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * A stamp to add, as StampParcels encodes it: its box (left, top, right, bottom) and author, and for words their name,
 * title, second line and color as 0xRRGGBB; a picture's bytes go in shared memory beside it. A picture with a title is a
 * signature's, with its date as the second line.
 */
parcelable StampParcel {
    @nullable float[] bounds;
    @nullable String author;
    @nullable String name;
    @nullable String title;
    @nullable String detail;
    int color;
}
