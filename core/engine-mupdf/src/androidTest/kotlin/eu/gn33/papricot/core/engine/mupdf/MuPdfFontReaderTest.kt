// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.fonts.BundledFonts
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.testing.engine.FontReaderContract
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** The contract for reading fonts, in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfFontReaderTest : FontReaderContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    override val reader: FontReader = MuPdfFontReader()

    override fun fileOf(font: BundledFont, bold: Boolean, italic: Boolean): ByteArray =
        BundledFonts(instrumentation.context.assets).read(font, bold, italic)

    override fun variableFont(): ByteArray = instrumentation.context.assets.open("papricot-fixtures/variable.otf").use { it.readBytes() }

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    /** Android's own fonts are of every kind: collections, variable ones, large ones, and pictures instead of letters. */
    @Test
    fun androidsFontsAreRead() = runBlocking<Unit> {
        val refused = mutableListOf<String>()
        for (font in File("/system/fonts").listFiles().orEmpty().sorted()) {
            val target = File.createTempFile("font", ".ttf", scratchDirectory())
            try {
                val source = RandomAccessFile(font, "r").let { FileDescriptorSource(font.name, it.fd, it) }
                val access = RandomAccessFile(target, "rw")
                val reading = source.use { from ->
                    FileDescriptorFile(target.name, access.fd, access).use { reader.readFont(from, it) }
                }
                if (reading is FontReading.Usable) {
                    assertWithMessage(font.name).that(reading.details.family).isNotEmpty()
                } else {
                    refused += font.name
                }
            } finally {
                target.delete()
            }
        }
        assertThat(refused.filterNot { "Emoji" in it }).isEmpty()
        assertThat(refused).isNotEmpty()
    }
}
