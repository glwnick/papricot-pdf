// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.FileFingerprint
import java.io.File

/** Files the viewer may not write, for tests that never save: a document there saves only into a copy, which fails. */
internal object ReadOnlyFiles : DocumentFiles {
    override suspend fun canWrite(uri: String): Boolean = false

    override suspend fun nameOf(uri: String): String? = null

    /** The same for every document: read when a document shows, to keep its edits (docs/adr/0037-unsaved-edits.md). */
    override suspend fun fingerprint(uri: String): FileFingerprint = FileFingerprint(size = 1, lastModified = null, edges = "")

    override fun newSaveFile(): File = error("Nothing is saved in this test")

    override fun remove(saved: File) = Unit

    override suspend fun replace(uri: String, saved: File, expected: FileFingerprint): FileFingerprint = error(
        "Nothing is saved in this test"
    )

    override suspend fun copy(saved: File, uri: String): FileFingerprint = error("Nothing is saved in this test")
}
