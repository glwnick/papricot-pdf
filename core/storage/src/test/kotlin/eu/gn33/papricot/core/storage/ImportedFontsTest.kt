// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.FontDetails
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ImportedFontsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder: File get() = File(temporary.root, ImportedFonts.FOLDER)

    /** Takes a file's text for the font's names, "family/style", and refuses the rest. */
    private val reader = object : FontReader {
        var failure: Exception? = null

        override suspend fun readFont(source: DocumentSource, target: WritableDocumentFile): FontReading {
            val file = ByteArray(source.size.toInt())
            val _ = source.read(0, file, 0, file.size)
            target.write(0, file, 0, file.size)
            failure?.let { throw it }
            val names = file.decodeToString().split('/')
            if (names.size != 2) return FontReading.NoFont
            return FontReading.Usable(FontDetails(names[0], names[1], "Bold" in names[1], "Italic" in names[1]))
        }
    }

    private fun fonts() = ImportedFonts(folder, reader).also { runBlocking { it.load() } }

    private fun ImportedFonts.add(file: String): FontAdded = runBlocking { add(ByteArraySource("a.ttf", file.encodeToByteArray())) }

    private fun ImportedFonts.names() = all.value!!.map { "${it.details.family}/${it.details.style}" }

    @Test
    fun fontsAreKeptAndListedByName() {
        val fonts = fonts()
        assertThat(fonts.all.value).isEmpty()
        listOf("beta/Bold", "Alpha/Bold Italic", "beta/Regular", "Alpha/Bold", "Alpha/Italic", "Alpha/Regular").forEach { fonts.add(it) }

        val expected = listOf("Alpha/Regular", "Alpha/Bold", "Alpha/Italic", "Alpha/Bold Italic", "beta/Regular", "beta/Bold")
        assertThat(fonts.names()).containsExactlyElementsIn(expected).inOrder()
        val again = fonts()
        assertThat(again.all.value).isEqualTo(fonts.all.value)
        assertThat(again.fileOf(again.all.value!!.first().id).readText()).isEqualTo("Alpha/Regular")
    }

    @Test
    fun theSameFontIsKeptOnce() {
        val fonts = fonts()
        val first = fonts.add("Alpha/Regular") as FontAdded.Kept
        assertThat(first.isNew).isTrue()
        assertThat(fonts.add("Alpha/Regular")).isEqualTo(first.copy(isNew = false))
        assertThat(fonts.names()).containsExactly("Alpha/Regular")
    }

    @Test
    fun aRefusedFontLeavesNothing() {
        val fonts = fonts()
        assertThat(fonts.add("nothing")).isEqualTo(FontAdded.Refused(FontReading.NoFont))
        reader.failure = EngineDiedException(null)
        assertThrows(EngineDiedException::class.java) { fonts.add("Alpha/Regular") }
        assertThat(fonts.all.value).isEmpty()
        assertThat(folder.listFiles()).isEmpty()
    }

    @Test
    fun aRemovedFontComesBackUntilTheAppStartsAnew() {
        val fonts = fonts()
        fonts.add("Alpha/Regular")
        val id = (fonts.add("Beta/Regular") as FontAdded.Kept).font.id

        assertThat(runBlocking { fonts.remove(id) }).isTrue()
        assertThat(runBlocking { fonts.remove(id) }).isFalse()
        assertThat(fonts.names()).containsExactly("Alpha/Regular")
        runBlocking { fonts.restore(id) }
        assertThat(fonts.names()).containsExactly("Alpha/Regular", "Beta/Regular")

        runBlocking { fonts.remove(id) }
        // Read again while the app runs, it can still come back; not once the app started anew.
        runBlocking { fonts.load() }
        assertThat(fonts.fileOf(id).exists()).isTrue()
        assertThat(fonts().names()).containsExactly("Alpha/Regular")
        assertThat(fonts.fileOf(id).exists()).isFalse()
        assertThat(folder.listFiles()).hasLength(2)
    }

    @Test
    fun addingARemovedFontBringsItBackForGood() {
        val fonts = fonts()
        val id = (fonts.add("Alpha/Regular") as FontAdded.Kept).font.id
        runBlocking { fonts.remove(id) }
        assertThat((fonts.add("Alpha/Regular") as FontAdded.Kept).isNew).isTrue()
        assertThat(fonts().names()).containsExactly("Alpha/Regular")
    }

    /** As when the app is stopped while it adds a font, or a file is damaged. */
    @Test
    fun whatIsNotWholeIsLeftOutAndRemoved() {
        val whole = fonts().add("Alpha/Regular") as FontAdded.Kept
        val files = mapOf("adding1.tmp" to "x", "00.font" to "x", "11.details" to "", "11.font" to "x")
        files.forEach { (name, text) -> File(folder, name).writeText(text) }

        assertThat(fonts().all.value).containsExactly(whole.font)
        assertThat(folder.list()).asList().containsExactly("${whole.font.id}.font", "${whole.font.id}.details")
    }

    @Test
    fun withoutAFolderNothingCanBeAdded() {
        folder.writeText("in its place")
        assertThrows(IOException::class.java) { fonts().add("Alpha/Regular") }
    }
}
