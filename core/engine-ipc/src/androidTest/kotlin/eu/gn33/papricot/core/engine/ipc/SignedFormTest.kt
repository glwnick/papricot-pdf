// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A signed form, filled in and saved twice, keeps every byte its signature covers (docs/adr/0055-saving-filled-forms.md).
 * The files go to the host, where tools/corpus/check-filled.py has `pdfsig` call their signatures valid.
 */
@RunWith(AndroidJUnit4::class)
class SignedFormTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun aSignedFormIsFilledInAfterWhatWasSigned() = runBlocking {
        val folder = CorpusForms.results("signed")
        val original = File(
            folder,
            "original.pdf"
        ).apply { writeBytes(instrumentation.context.assets.open(FIXTURE).use { it.readBytes() }) }
        val once = File(folder, "filled-once.pdf")
        val twice = File(folder, "filled-twice.pdf")
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        try {
            val opened = CorpusForms.withForm(engine, original) { session ->
                assertThat(session.info.savedInFull).isFalse()
                var filled = 0
                for (page in 0 until session.info.pageCount) {
                    for (widget in session.formWidgets(PageIndex(page)).filter { it.isFillable }) {
                        val edit = CorpusForms.editOf(PageIndex(page), widget, filled) ?: continue
                        val result = session.edit(edit, FormScripts.On())
                        assertThat(result.state.savesInFull).isFalse()
                        if (result.changedAnything) filled++
                    }
                    CorpusForms.save(session, if (page == 0) once else twice)
                }
                assertThat(filled).isAtLeast(MIN_FILLED)
            }
            assertThat(opened).isTrue()
        } finally {
            engine.close()
        }
        val (signed, first, second) = listOf(original, once, twice).map { it.readBytes() }
        assertThat(first.size).isGreaterThan(signed.size)
        assertThat(first.copyOf(signed.size)).isEqualTo(signed)
        assertThat(second.size).isGreaterThan(first.size)
        assertThat(second.copyOf(first.size)).isEqualTo(first)
        CorpusForms.handToHost(folder, FOR_HOST)
    }

    private companion object {
        const val FIXTURE = "papricot-fixtures/signed-form.pdf"
        const val FOR_HOST = "/data/local/tmp/papricot-signed-form"

        /** Fields filled in, of every kind. */
        const val MIN_FILLED = 15
    }
}
