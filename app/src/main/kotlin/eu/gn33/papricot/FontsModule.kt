// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.storage.ImportedFonts
import java.io.File
import javax.inject.Singleton

/** The fonts for text written on pages (docs/adr/0078-fonts-for-added-text.md). */
@Module
@InstallIn(SingletonComponent::class)
object FontsModule {
    /** Those the user added, which only the isolated engine reads. */
    @Provides
    @Singleton
    fun importedFonts(@ApplicationContext context: Context, engine: RemoteDocumentEngine): ImportedFonts =
        ImportedFonts(File(context.noBackupFilesDir, ImportedFonts.FOLDER), engine)
}
