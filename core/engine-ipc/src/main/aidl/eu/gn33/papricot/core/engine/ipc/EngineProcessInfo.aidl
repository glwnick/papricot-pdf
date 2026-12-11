// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

parcelable EngineProcessInfo {
    int pid;
    int uid;
    boolean isolated;
    /** True if MuPDF, and with it its native library, is loaded in this process. */
    boolean engineLoaded;
}
