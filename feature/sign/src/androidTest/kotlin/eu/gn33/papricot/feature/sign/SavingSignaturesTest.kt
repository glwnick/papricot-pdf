// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.SignatureVault
import eu.gn33.papricot.core.storage.VaultKey
import eu.gn33.papricot.core.storage.VaultKeys
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Saving the signature being made, however long the keystore takes. */
@RunWith(AndroidJUnit4::class)
class SavingSignaturesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.cacheDir, "saving-signatures-test")

    /** Seals nothing until told to. */
    private class SlowKeys : VaultKeys {
        val sealing = CountDownLatch(1)
        val goOn = CountDownLatch(1)

        override fun seal(key: VaultKey, plain: ByteArray, context: ByteArray): ByteArray {
            sealing.countDown()
            check(goOn.await(TIMEOUT_S, TimeUnit.SECONDS))
            return plain
        }

        override fun open(key: VaultKey, sealed: ByteArray, context: ByteArray) = sealed

        override fun delete(key: VaultKey) = Unit
    }

    @After
    fun clear() {
        folder.deleteRecursively()
    }

    @Test
    fun aSecondTapWhileTheSignatureIsStoredSavesNoOther() = runBlocking {
        val keys = SlowKeys()
        val vault = SignatureVault(folder, keys)
        val viewModel = SignaturesViewModel(vault)
        instrumentation.runOnMainSync {
            viewModel.startDraft()
            viewModel.draft.way = SignatureWay.Type
            viewModel.draft.type("Ana Pop")
            viewModel.save(context)
        }
        assertThat(keys.sealing.await(TIMEOUT_S, TimeUnit.SECONDS)).isTrue()
        instrumentation.runOnMainSync { viewModel.save(context) }
        // Whatever the second tap started has taken its turn behind the first by then.
        Thread.sleep(SECOND_SAVE_MS)
        keys.goOn.countDown()
        Thread.sleep(SECOND_SAVE_MS)
        assertThat(vault.contents().signatures).hasSize(1)
    }

    private companion object {
        const val TIMEOUT_S = 20L
        const val SECOND_SAVE_MS = 1_500L
    }
}
