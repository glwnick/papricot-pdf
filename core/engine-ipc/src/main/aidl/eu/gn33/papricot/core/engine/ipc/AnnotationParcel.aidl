// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * An annotation, or what one shows (with id 0), as AnnotationParcels encodes it: kind by the ordinal of AnnotationKind;
 * colors as 0xRRGGBB, -1 for none; points as x, y pairs; quads as 8 floats each (upper-left, upper-right, lower-left,
 * lower-right); inkSizes the points of each stroke, outlineSizes those of each shape of the outline; line 4 floats or none;
 * lineStart and lineEnd by the ordinal of LineEnding; callout 2 floats or none; icon by the ordinal of NoteIcon; state by
 * the ordinal of NoteState, -1 for none; font, the key of the PageFont text on the page is written in, null for other kinds,
 * with alignment by the ordinal of TextAlignment; dates in milliseconds, Long.MIN_VALUE for none.
 */
parcelable AnnotationParcel {
    int id;
    int kind;
    float left;
    float top;
    float right;
    float bottom;
    int color;
    int interiorColor;
    float opacity;
    float borderWidth;
    @nullable String text;
    @nullable String author;
    int inReplyTo;
    @nullable float[] quads;
    @nullable int[] inkSizes;
    @nullable float[] ink;
    @nullable float[] vertices;
    @nullable float[] line;
    int lineStart;
    int lineEnd;
    float cloudiness;
    @nullable int[] outlineSizes;
    @nullable float[] outline;
    float fontSize;
    @nullable float[] callout;
    int icon;
    int state;
    @nullable String font;
    boolean bold;
    boolean italic;
    int alignment;
    long created;
    long modified;
}
