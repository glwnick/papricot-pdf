// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import eu.gn33.papricot.core.storage.KeystoreVaultKeys
import eu.gn33.papricot.core.storage.SignatureVault
import java.io.File
import javax.inject.Singleton

/** What documents are signed with, as [AppModule] makes the app's other objects. */
@Module
@InstallIn(SingletonComponent::class)
object SigningModule {
    /** The saved handwritten signatures (docs/adr/0057-signature-vault.md). */
    @Provides
    @Singleton
    fun signatureVault(@ApplicationContext context: Context): SignatureVault =
        SignatureVault(File(context.noBackupFilesDir, SignatureVault.FOLDER), KeystoreVaultKeys())
}
