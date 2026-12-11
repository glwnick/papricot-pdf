// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * One search match: 8 floats per quad (upper-left, upper-right, lower-left, lower-right corners as x, y), and the text it is
 * in, where it goes from start until end.
 */
parcelable SearchHitParcel {
    float[] quads;
    @nullable String excerpt;
    int start;
    int end;
}
