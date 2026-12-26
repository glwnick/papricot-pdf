// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.storage.ContentDocumentFolders
import eu.gn33.papricot.core.storage.ContentPictureWriter
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentFolders
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.PictureWriter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

/**
 * What making new documents of files needs: [engine] opens those read through [sources], [pictures] makes pages of pictures,
 * [files] and [folders] take what was made; [work] is for all of that.
 */
class FileTools internal constructor(
    internal val engine: DocumentEngine,
    internal val sources: DocumentSources,
    internal val files: DocumentFiles,
    internal val folders: DocumentFolders,
    internal val pictures: PictureWriter,
    internal val work: CoroutineDispatcher,
) {
    @Inject
    constructor(engine: DocumentEngine, sources: DocumentSources, files: DocumentFiles, @ApplicationContext context: Context) :
        this(engine, sources, files, ContentDocumentFolders(context), ContentPictureWriter(context), Dispatchers.IO)
}
