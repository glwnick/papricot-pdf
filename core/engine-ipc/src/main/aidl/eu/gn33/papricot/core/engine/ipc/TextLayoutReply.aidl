// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * Some of a page's text, with eight floats for each char: x and y of the upper-left, upper-right, lower-left and lower-right
 * corners, in points from the page's top left. more is true if text follows that did not fit this reply.
 */
parcelable TextLayoutReply {
    int error;
    @nullable String text;
    @nullable float[] corners;
    boolean more;
}
