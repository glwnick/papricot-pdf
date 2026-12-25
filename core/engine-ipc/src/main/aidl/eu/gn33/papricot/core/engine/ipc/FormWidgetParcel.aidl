// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/**
 * A form widget as FormParcels encodes it: kind by the ordinal of FieldKind, format by that of TextFormat; flags as
 * FormParcels' FLAG_ bits; options as their values and the texts shown, two arrays of one size; the text's alignment by
 * the ordinal of FieldAlignment; chosen, the values a list box has chosen.
 */
parcelable FormWidgetParcel {
    int id;
    int kind;
    float left;
    float top;
    float right;
    float bottom;
    @nullable String name;
    @nullable String label;
    @nullable String value;
    @nullable String onState;
    @nullable String[] optionValues;
    @nullable String[] optionsShown;
    int flags;
    int maxLength;
    int format;
    float fontSize;
    int textColor;
    int alignment;
    float borderWidth;
    int rotation;
    @nullable String[] chosen;
    @nullable String datePattern;
    boolean signed;
}
