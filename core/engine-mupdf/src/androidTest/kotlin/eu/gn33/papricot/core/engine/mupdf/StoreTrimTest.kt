// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.assertColorNear
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The engine process empties MuPDF's store when Android asks for memory and when the last document closes
 * (`MuPdfDocumentEngine.trimStore`), at any moment, renders running or not: what they use stays theirs, so every render
 * still draws its page.
 */
@RunWith(AndroidJUnit4::class)
class StoreTrimTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun emptyingTheStoreWhilePagesRenderLosesNothing() = runBlocking {
        MuPdfDocumentEngine.loadNativeLibrary()
        val session = MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET))
        try {
            val trimming = launch(Dispatchers.Default) {
                var everything = true
                while (isActive) {
                    MuPdfDocumentEngine.trimStore(everything)
                    everything = !everything
                    yield()
                }
            }
            repeat(ROUNDS) {
                List(PARALLEL) {
                    async(Dispatchers.Default) { session.render(RenderRequest(PageIndex(0), 2f, PixelRegion(500, 400, 16, 16))) }
                }.awaitAll().forEach { tile ->
                    tile.use { assertColorNear(it.argbAt(8, 8), SmokeDocument.GREEN, where = "tile rendered while the store was emptied") }
                }
            }
            trimming.cancel()
        } finally {
            session.close()
        }
    }

    private companion object {
        const val ROUNDS = 50
        const val PARALLEL = 4
    }
}
