// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentFolders
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.SharedFiles
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import kotlinx.coroutines.Dispatchers
import java.io.IOException

/** What changing a document of [files] needs, but for other documents and pictures, of which there are none. */
internal fun toolsOf(
    files: DocumentFiles,
    folders: DocumentFolders = DocumentFolders.None,
    shared: SharedFiles = SharedFiles.None,
) = DocumentTools(
    FakeDocumentEngine(),
    DocumentSources { throw IOException("No $it") },
    files,
    ViewerSettings(imageBudgetBytes = 0, folders = folders, shared = shared),
    Dispatchers.IO,
)
