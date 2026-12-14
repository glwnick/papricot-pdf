// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import eu.gn33.papricot.core.storage.PapricotDatabase
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource
import java.io.File

/**
 * Starts each test as on a fresh install: with no recent documents (docs/adr/0017-recents.md), as the list, its
 * thumbnails and the file permissions the app kept are deleted, and with the settings the app ships with, so a reading
 * mode left on by an earlier test or by hand does not color the pages (ADR 0025). Put it before the rule that starts the
 * activity (`@get:Rule(order = 0)`). The app's own objects see the change: home reads the list again when it is created,
 * and the settings are reset through the app's own store.
 */
class FreshInstallRule : ExternalResource() {
    override fun before() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = PapricotDatabase.create(context)
        try {
            runBlocking { database.recentDocuments().clear() }
        } finally {
            database.close()
        }
        val resolver = context.contentResolver
        resolver.persistedUriPermissions.forEach {
            val modes = (if (it.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            resolver.releasePersistableUriPermission(it.uri, modes)
        }
        File(context.cacheDir, "thumbnails").deleteRecursively()
        runBlocking { EntryPointAccessors.fromApplication(context, DebugAccess::class.java).settings().reset() }
    }
}
