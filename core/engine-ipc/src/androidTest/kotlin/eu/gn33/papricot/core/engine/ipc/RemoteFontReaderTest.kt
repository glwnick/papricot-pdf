// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.fonts.BundledFonts
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.testing.engine.FontReaderContract
import org.junit.After
import org.junit.runner.RunWith
import java.io.File

/** The contract for reading fonts, in the isolated engine. */
@RunWith(AndroidJUnit4::class)
class RemoteFontReaderTest : FontReaderContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val remote = RemoteDocumentEngine(instrumentation.targetContext)

    override val reader: FontReader = remote

    override fun fileOf(font: BundledFont, bold: Boolean, italic: Boolean): ByteArray =
        BundledFonts(instrumentation.context.assets).read(font, bold, italic)

    override val readsInThisProcess = false

    override fun variableFont(): ByteArray = instrumentation.context.assets.open("papricot-fixtures/variable.otf").use { it.readBytes() }

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    @After
    fun unbind() = remote.close()
}
