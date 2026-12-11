// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** Boxes on a page, such as text blocks, as four floats each: left, top, right and bottom, in points from the page's top left. */
parcelable BoxesReply {
    int error;
    @nullable float[] boxes;
}
