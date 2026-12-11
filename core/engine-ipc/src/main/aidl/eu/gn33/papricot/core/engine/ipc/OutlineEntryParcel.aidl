// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

/** One outline entry; page is -1 for an external uri or no target, uri is null unless external. */
parcelable OutlineEntryParcel {
    int depth;
    String title;
    int page;
    float x;
    float y;
    @nullable String uri;
}
