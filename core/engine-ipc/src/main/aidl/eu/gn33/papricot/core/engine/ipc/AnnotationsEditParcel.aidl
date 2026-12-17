// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * An edit of annotations already on a page, as AnnotationsEdits encodes it, by EngineProtocol's EDIT_ action: ids for
 * deleting, moving and restyling; placement 8 floats (from left, top, right, bottom, then to) for moving; color as
 * 0xRRGGBB and opacity, -1 for unchanged, for restyling; path as x, y pairs and radius for erasing.
 */
parcelable AnnotationsEditParcel {
    int action;
    @nullable int[] ids;
    @nullable float[] placement;
    int color;
    float opacity;
    @nullable float[] path;
    float radius;
}
