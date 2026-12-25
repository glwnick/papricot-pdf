// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.TrustedCertificates
import eu.gn33.papricot.core.storage.PapricotDatabase
import eu.gn33.papricot.core.storage.SignatureVault
import eu.gn33.papricot.core.storage.UnsavedEditStore
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource
import java.io.File

/**
 * Starts each test as on a fresh install: with no recent documents (docs/adr/0017-recents.md), as the list, its
 * thumbnails, the unsaved edits kept for them (docs/adr/0037-unsaved-edits.md), the saved signatures (ADR 0057) and the
 * file permissions the app kept are deleted, and with the settings the app ships with, so a reading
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
            try {
                resolver.releasePersistableUriPermission(it.uri, modes)
            } catch (expected: SecurityException) {
                // The file's deletion by the test before took the grant away since it was listed.
            }
        }
        File(context.cacheDir, "thumbnails").deleteRecursively()
        File(context.noBackupFilesDir, UnsavedEditStore.FOLDER).deleteRecursively()
        File(context.noBackupFilesDir, SignatureVault.FOLDER).deleteRecursively()
        runBlocking { CertificateStore(context, File(context.noBackupFilesDir, CertificateStore.FOLDER)).clear() }
        runBlocking { TrustedCertificates(File(context.noBackupFilesDir, TrustedCertificates.FOLDER)).clear() }
        runBlocking { EntryPointAccessors.fromApplication(context, DebugAccess::class.java).settings().reset() }
    }
}
