// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.ActivityManager
import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.signing.SignatureChecker
import eu.gn33.papricot.core.storage.ContentDocumentAvailability
import eu.gn33.papricot.core.storage.ContentDocumentFiles
import eu.gn33.papricot.core.storage.ContentDocumentFolders
import eu.gn33.papricot.core.storage.ContentDocumentSources
import eu.gn33.papricot.core.storage.ContentPictureWriter
import eu.gn33.papricot.core.storage.ContentUriPermissions
import eu.gn33.papricot.core.storage.CrashLog
import eu.gn33.papricot.core.storage.DocumentAvailability
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.HistoryFiles
import eu.gn33.papricot.core.storage.HistoryMode
import eu.gn33.papricot.core.storage.ImportedFonts
import eu.gn33.papricot.core.storage.PapricotDatabase
import eu.gn33.papricot.core.storage.ProvidedSharedFiles
import eu.gn33.papricot.core.storage.RecentDocuments
import eu.gn33.papricot.core.storage.ThumbnailStore
import eu.gn33.papricot.core.storage.UnsavedEditStore
import eu.gn33.papricot.feature.viewer.AddedFonts
import eu.gn33.papricot.feature.viewer.BitmapPageImageFactory
import eu.gn33.papricot.feature.viewer.NewFiles
import eu.gn33.papricot.feature.viewer.ViewerSettings
import eu.gn33.papricot.feature.viewer.canvas.ImageFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import java.io.File
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * The app's objects. One of each for the whole process, created when first needed: an interface bound to the one
 * object that implements it, the rest made by [Companion].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppModule {
    @Binds
    abstract fun engine(remote: RemoteDocumentEngine): DocumentEngine

    @Binds
    abstract fun documentHistory(recents: RecentDocuments): DocumentHistory

    @Binds
    abstract fun documentFiles(files: ContentDocumentFiles): DocumentFiles

    companion object {
        /** The isolated engine process, which every document is opened in (docs/adr/0004-isolated-engine-process.md). */
        @Provides
        @Singleton
        fun remoteEngine(@ApplicationContext context: Context): RemoteDocumentEngine = RemoteDocumentEngine(context)

        @Provides
        @Singleton
        fun documentSources(@ApplicationContext context: Context): DocumentSources = ContentDocumentSources(context)

        @Provides
        @Singleton
        fun contentDocumentFiles(@ApplicationContext context: Context): ContentDocumentFiles = ContentDocumentFiles(context)

        @Provides
        fun pageImages(): ImageFactory<ImageBitmap> = BitmapPageImageFactory

        /** Rendered pages may take 40% of the memory Android gives the app (`PLAN.md` section 7). */
        @Provides
        fun viewerSettings(
            @ApplicationContext context: Context,
            settings: SettingsRepository,
            checker: SignatureChecker,
            fonts: ImportedFonts,
        ): ViewerSettings {
            val memoryClassMb = context.getSystemService(ActivityManager::class.java).memoryClass
            val budget = memoryClassMb * BYTES_PER_MB * IMAGE_BUDGET_PERCENT / PERCENT
            return ViewerSettings(
                budget,
                settings.formScripts,
                checker,
                ContentPictureWriter(context),
                NewFiles(ContentDocumentFolders(context), ProvidedSharedFiles(context)),
                AddedFonts.of(fonts),
            )
        }

        @Provides
        @Singleton
        fun settings(@ApplicationContext context: Context): SettingsRepository =
            SettingsRepository.create(SettingsRepository.file(context), CoroutineScope(SupervisorJob() + Dispatchers.IO))

        @Provides
        @Singleton
        fun database(@ApplicationContext context: Context): PapricotDatabase = PapricotDatabase.create(context)

        /** The recent documents (docs/adr/0017-recents.md); thumbnails fit home's 56 dp square at the screen's density. */
        @Provides
        @Singleton
        fun recentDocuments(
            @ApplicationContext context: Context,
            database: PapricotDatabase,
            settings: SettingsRepository,
        ): RecentDocuments =
            RecentDocuments(
                tables = database,
                permissions = ContentUriPermissions(context),
                files = HistoryFiles(
                    thumbnails = ThumbnailStore(
                        directory = File(context.cacheDir, THUMBNAILS_FOLDER),
                        imageSize = (THUMBNAIL_DP * context.resources.displayMetrics.density).roundToInt(),
                    ),
                    // Each install or update has its own time, so a log is replayed only by the build that wrote it.
                    unsavedEdits = UnsavedEditStore(
                        directory = File(context.noBackupFilesDir, UnsavedEditStore.FOLDER),
                    ) { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime },
                ),
                mode = settings.settings.map {
                    when {
                        it.historyOff -> HistoryMode.Off
                        it.incognito -> HistoryMode.Incognito
                        else -> HistoryMode.Recording
                    }
                },
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            )

        /** The crash reports (docs/adr/0030-settings-about-licenses.md), each starting with the app's and device's details. */
        @Provides
        @Singleton
        fun crashLog(@ApplicationContext context: Context): CrashLog = CrashLog(
            CrashLog.folder(context)
        ) { time, recordedLater -> CrashDetails.of(context, time, recordedLater) }

        @Provides
        fun documentAvailability(@ApplicationContext context: Context): DocumentAvailability =
            ContentDocumentAvailability(context.contentResolver)

        private const val BYTES_PER_MB = 1024L * 1024
        private const val THUMBNAILS_FOLDER = "thumbnails"
        private const val THUMBNAIL_DP = 56
        private const val IMAGE_BUDGET_PERCENT = 40
        private const val PERCENT = 100
    }
}
