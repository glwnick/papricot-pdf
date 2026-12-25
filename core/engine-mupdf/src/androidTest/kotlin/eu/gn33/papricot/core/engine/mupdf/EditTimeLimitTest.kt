// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A form's scripts have their time from when their edit has the document, not while it waits (docs/adr/0053-form-scripts.md). */
@RunWith(AndroidJUnit4::class)
class EditTimeLimitTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    private val holding = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val limited = AtomicInteger()

    @Test
    fun anEditsTimeStartsOnceItHasTheDocument() = runBlocking {
        val engine = MuPdfDocumentEngine(
            scriptLimit = { edit ->
                if (limited.incrementAndGet() == 1) {
                    holding.countDown()
                    check(release.await(TIMEOUT_S, TimeUnit.SECONDS))
                }
                edit()
            },
        )
        engine.openOrFail(context.assetSource(FormsDocument.ASSET)).use { session ->
            val reset = suspend { val _ = session.edit(DocumentEdit.ResetForm, FormScripts.On()) }
            val first = launch(Dispatchers.IO) { reset() }
            assertThat(holding.await(TIMEOUT_S, TimeUnit.SECONDS)).isTrue()
            val second = launch(Dispatchers.IO) { reset() }
            // The second waits for the first, which has the document.
            Thread.sleep(WAITING_MS)
            assertThat(limited.get()).isEqualTo(1)
            release.countDown()
            first.join()
            second.join()
            assertThat(limited.get()).isEqualTo(2)
        }
    }

    private companion object {
        const val TIMEOUT_S = 20L
        const val WAITING_MS = 500L
    }
}
