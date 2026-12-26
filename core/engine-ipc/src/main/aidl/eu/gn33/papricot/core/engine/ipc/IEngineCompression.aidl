// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc;

import android.os.ParcelFileDescriptor;

/**
 * A copy of a document being made smaller in the engine process (docs/adr/0076-compressing.md). Exceptions and error codes
 * are as in IEngineSession; cancel(requestId) aborts a call.
 */
interface IEngineCompression {
    /** Puts about how large the document will be at the level with this ordinal of CompressionLevel into size[0]. */
    int estimate(long requestId, int level, out long[] size);

    /** Writes the document at this level into target, an empty private file, and its size into size[0]. */
    int write(long requestId, int level, in ParcelFileDescriptor target, out long[] size);

    oneway void cancel(long requestId);

    oneway void close();
}
