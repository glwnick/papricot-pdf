// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.FontDetails
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random

/**
 * How every [FontReader] reads font files (docs/adr/0078-fonts-for-added-text.md), good and hostile ones. Subclass it once
 * per reader.
 */
abstract class FontReaderContract {
    /** The one reader of the test. */
    protected abstract val reader: FontReader

    /** A bundled font's file. */
    protected abstract fun fileOf(font: BundledFont, bold: Boolean = false, italic: Boolean = false): ByteArray

    /** Whether [reader] reads a source itself, not a copy. */
    protected open val readsInThisProcess: Boolean = true

    /** The fixture `variable.otf`. */
    protected abstract fun variableFont(): ByteArray

    /** Where the test may write files. */
    protected abstract fun scratchDirectory(): File

    @Test
    fun aFontIsWrittenAnewAndSaysWhatItIs() = runTest {
        val expected = mapOf(
            Triple(BundledFont.Sans, false, false) to FontDetails("Noto Sans", "Regular"),
            Triple(BundledFont.Serif, true, true) to FontDetails("Noto Serif", "Bold Italic", bold = true, italic = true),
            Triple(BundledFont.Mono, true, false) to FontDetails("Noto Sans Mono", "Bold", bold = true),
        )
        for ((font, details) in expected) {
            val (reading, written) = read(fileOf(font.first, font.second, font.third))
            assertThat(reading).isEqualTo(FontReading.Usable(details))
            // What was written is a font of its own, which reads the same.
            assertThat(read(written).reading).isEqualTo(reading)
        }
    }

    @Test
    fun codeAndUnknownTablesAreLeftOut() = runTest {
        val font = FontFile.of(fileOf(BundledFont.Sans)).with("fpgm", ByteArray(8)).with("Evil", ByteArray(100)).with("SVG ", ByteArray(20))
        val written = FontFile.of(read(font.bytes()).written)
        assertThat(written.names).containsAtLeast("glyf", "cmap", "hmtx", "name", "GSUB")
        assertThat(written.names).containsNoneOf("fpgm", "prep", "Evil", "SVG ")
    }

    @Test
    fun theFirstFontOfACollectionIsTaken() = runTest {
        val fonts = listOf(fileOf(BundledFont.Serif), fileOf(BundledFont.Mono)).map(FontFile::of)
        val (reading, written) = read(FontFile.collectionOf(fonts))
        assertThat(reading).isEqualTo(FontReading.Usable(FontDetails("Noto Serif", "Regular")))
        assertThat(read(written).reading).isEqualTo(reading)
    }

    /** PDF knows no fonts whose weight can be chosen, nor the format such ones have their letters in. */
    @Test
    fun aVariableFontIsSettledInAFormatForDocuments() = runTest {
        val (reading, written) = read(variableFont())
        assertThat(reading).isEqualTo(FontReading.Usable(FontDetails("Papricot Variable", "Regular")))
        val names = FontFile.of(written).names
        assertThat(names).contains("CFF ")
        assertThat(names).containsNoneOf("CFF2", "fvar")
    }

    /** Any file can be picked, such as a film: it must not be read whole to find that it is no font. */
    @Test
    fun ofAFileThatIsNoFontOnlyTheStartIsRead() = runTest {
        var asked = 0L
        val film = object : DocumentSource {
            override val name = "film.mp4"
            override val size = FILM_BYTES
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                asked += length
                return if (position >= size) -1 else length
            }

            override fun close() = Unit
        }
        assertThat(read(film).reading).isEqualTo(FontReading.NoFont)
        // The isolated engine is given a copy of a source without a file of its own.
        if (readsInThisProcess) assertThat(asked).isLessThan(FILM_BYTES / 2)
    }

    @Test
    fun aFontIsRefusedOnlyWhereItsMakerForbidsEmbedding() = runTest {
        val font = FontFile.of(fileOf(BundledFont.Sans))
        for (rights in listOf(RESTRICTED, ONLY_BITMAPS)) {
            val (reading, written) = read(font.withNumber("OS/2", RIGHTS, rights).bytes())
            assertWithMessage("$rights").that(reading).isEqualTo(FontReading.NotAllowed)
            assertThat(written).isEmpty()
        }
        // For viewing and printing, for editing, whole only, and with the strictest of several bits set.
        for (rights in listOf(0, 0x0004, 0x0008, 0x0100, RESTRICTED or 0x0008)) {
            assertWithMessage("$rights").that(read(font.withNumber("OS/2", RIGHTS, rights).bytes()).reading)
                .isInstanceOf(FontReading.Usable::class.java)
        }
    }

    @Test
    fun whatIsNoFontIsSaidSo() = runTest {
        val font = fileOf(BundledFont.Sans)
        val files = listOf(
            ByteArray(0),
            ByteArray(4),
            "%PDF-1.7 and no font".encodeToByteArray(),
            font.copyOf(64),
            FontFile.of(font).with("glyf", ByteArray(0)).with("loca", ByteArray(0)).bytes(),
            FontFile.of(font).with("maxp", ByteArray(0)).bytes(),
            "ttcf".encodeToByteArray() + ByteArray(100) { -1 },
        )
        for ((index, file) in files.withIndex()) {
            assertWithMessage("file $index").that(read(file).reading).isEqualTo(FontReading.NoFont)
        }
    }

    /** Whatever is wrong in a file, the reader answers, and still reads the next one. */
    @Test
    fun damagedFontsAreReadOrRefusedAndNothingWorse() = runTest {
        val font = fileOf(BundledFont.Mono)
        val random = Random(SEED)
        for (step in 1..CUTS) {
            val _ = read(font.copyOf(font.size / CUTS * step - 1))
        }
        repeat(DAMAGED) {
            val damaged = font.copyOf()
            // In the list of tables and the first of them half the time, where damage does the most.
            val end = if (it % 2 == 0) damaged.size else HEAD
            repeat(random.nextInt(1, MOST_DAMAGE)) { damaged[random.nextInt(end)] = random.nextInt().toByte() }
            val _ = read(damaged)
        }
        assertThat(read(font).reading).isInstanceOf(FontReading.Usable::class.java)
    }

    @Test
    fun aFileThatCannotBeReadIsSaidSo() = runTest {
        val gone = object : DocumentSource {
            override val name = "gone.ttf"
            override val size = 1_000L
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("Gone")
            override fun close() = Unit
        }
        assertThat(read(gone).reading).isEqualTo(FontReading.ReadError)
    }

    private data class Read(val reading: FontReading, val written: ByteArray)

    private suspend fun read(file: ByteArray): Read = ByteArraySource("font.ttf", file).use { read(it) }

    private suspend fun read(source: DocumentSource): Read {
        val target = File.createTempFile("font", ".ttf", scratchDirectory())
        try {
            val access = RandomAccessFile(target, "rw")
            val reading = FileDescriptorFile(target.name, access.fd, access).use { reader.readFont(source, it) }
            return Read(reading, target.readBytes())
        } finally {
            target.delete()
        }
    }

    private companion object {
        /** Where a font's file says what its maker allows. */
        const val RIGHTS = 8
        const val RESTRICTED = 0x0002
        const val ONLY_BITMAPS = 0x0200

        const val FILM_BYTES = 4L * 1024 * 1024

        const val SEED = 20_261_227
        const val CUTS = 20
        const val DAMAGED = 200
        const val MOST_DAMAGE = 12
        const val HEAD = 2_000
    }
}
