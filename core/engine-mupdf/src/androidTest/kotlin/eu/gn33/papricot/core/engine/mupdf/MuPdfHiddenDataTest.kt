// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.PDFDocument
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.HiddenDataContract
import eu.gn33.papricot.core.testing.engine.HiddenDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** The contract for hidden data against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfHiddenDataTest : HiddenDataContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun hiddenSource(): DocumentSource = context.assetSource(HiddenDocument.ASSET)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    /** What only this file has: [remove] is taken out of it, and [check] sees it as it was saved. */
    private fun saved(remove: Set<HiddenData>, check: suspend (DocumentSession, PDFDocument) -> Unit) = runBlocking<Unit> {
        val file = File.createTempFile("hidden-", ".pdf", scratchDirectory())
        try {
            hiddenSource().use { source ->
                createEngine().openOrFail(source).use { session ->
                    session.edit(DocumentEdit.RemoveHiddenData(remove))
                    val access = RandomAccessFile(file, "rw")
                    val _ = session.save(FileDescriptorFile(file.name, access.fd, access))
                    val raw = PDFDocument.openDocument(file.path) as PDFDocument
                    try {
                        check(session, raw)
                    } finally {
                        raw.destroy()
                    }
                }
            }
        } finally {
            check(file.delete())
        }
    }

    private fun PDFDocument.printed(vararg path: String): String {
        var at = trailer
        for (name in path) at = name.toIntOrNull()?.let(at::get) ?: at.get(name)
        return at.resolve().toString(true)
    }

    @Test
    fun aHiddenLayerTakesItsAnnotationAndDescriptionAndLeavesWhatShowsWithoutIt() = saved(setOf(HiddenData.Layers)) { session, raw ->
        val text = session.text(PageIndex(0))
        assertThat(text).contains("Shown while the layer is off")
        assertThat(text).contains("On a layer that is shown")
        assertThat(text).contains("In a form")
        assertThat(text).doesNotContain(HiddenDocument.MARK + "layers")
        assertThat(session.annotations(PageIndex(0)).map { it.content.kind }).doesNotContain(AnnotationKind.Square)
        assertThat(raw.printed("Root", "StructTreeRoot", "K", "K", "1")).doesNotContain(HiddenDocument.MARK)
        assertThat(raw.printed("Root", "OCProperties")).doesNotContain(HiddenDocument.MARK)
    }

    @Test
    fun withoutScriptsTheDocumentStillOpensAtItsPageAndKeepsWhatWasFilledIn() = saved(setOf(HiddenData.Scripts)) { session, raw ->
        val opening = raw.printed("Root", "OpenAction")
        assertThat(opening).contains("/GoTo")
        assertThat(opening).doesNotContain("JavaScript")
        assertThat(session.formWidgets(PageIndex(0)).single().value).isEqualTo("Kept")
        assertThat(session.links(PageIndex(0)).last().target).isEqualTo(LinkTarget.Page(PageIndex(1)))
    }

    /** Not as the standard asks, but found: the information dictionary written into the trailer itself. */
    @Test
    fun detailsInTheTrailerItselfAreRemovedAndComeBack() = runBlocking<Unit> {
        val bytes = context.assets.open(HiddenDocument.ASSET).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
            .replace("/Info 13 0 R", "/Info << /Title (In the trailer) >>").toByteArray(Charsets.ISO_8859_1)
        ByteArraySource("trailer.pdf", bytes).use { source ->
            createEngine().openOrFail(source).use { session ->
                assertThat(session.metadata().title).isEqualTo("In the trailer")
                session.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.Details)))
                assertThat(session.metadata().title).isNull()
                session.undo()
                assertThat(session.metadata().title).isEqualTo("In the trailer")
                session.edit(DocumentEdit.SetDetails("New", "", "", ""))
                session.undo()
                assertThat(session.metadata().title).isEqualTo("In the trailer")
            }
        }
    }

    /** The parts of an XFA form are XML in any encoding. */
    @Test
    fun scriptsOfAnXfaFormInUtf16AreFound() = runBlocking<Unit> {
        val original = context.assets.open(HiddenDocument.ASSET).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
        val plain = "<template><script>Secret-scripts-xfa</script></template>"
        val wide = "<script>a</script>".toByteArray(Charsets.UTF_16LE).toString(Charsets.ISO_8859_1).padEnd(plain.length)
        val documents = listOf(original, original.replace(plain, wide), original.replace(plain, " ".repeat(plain.length)))
        val scripts = documents.map { document ->
            ByteArraySource("xfa.pdf", document.toByteArray(Charsets.ISO_8859_1)).use { source ->
                createEngine().openOrFail(source).use { it.hiddenData().getValue(HiddenData.Scripts) }
            }
        }
        assertThat(scripts).containsExactly(scripts[0], scripts[0], scripts[0] - 1).inOrder()
    }
}
