// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import eu.gn33.papricot.core.engine.ipc.AnnotationParcel;

/** Annotations of a page from the one asked for on, as many as fit a reply; more if there are others after them. */
parcelable AnnotationsReply {
    int error;
    @nullable AnnotationParcel[] annotations;
    boolean more;
}
