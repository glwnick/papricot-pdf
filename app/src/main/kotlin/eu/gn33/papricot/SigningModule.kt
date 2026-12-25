// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.SignatureChecker
import eu.gn33.papricot.core.signing.TrustedCertificates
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

    /** The certificates documents are signed with (docs/adr/0060-certificates.md). */
    @Provides
    @Singleton
    fun certificateStore(@ApplicationContext context: Context): CertificateStore =
        CertificateStore(context, File(context.noBackupFilesDir, CertificateStore.FOLDER))

    /** The certificates trusted besides Android's (docs/adr/0062-signature-validation.md). */
    @Provides
    @Singleton
    fun trustedCertificates(@ApplicationContext context: Context): TrustedCertificates =
        TrustedCertificates(File(context.noBackupFilesDir, TrustedCertificates.FOLDER))

    @Provides
    @Singleton
    fun signatureChecker(trusted: TrustedCertificates, certificates: CertificateStore): SignatureChecker =
        SignatureChecker(trusted, certificates)
}
