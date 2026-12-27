// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] saves documents (docs/adr/0036-saving.md), checked against `smoke.pdf` and its protected
 * and damaged copies ([SmokeDocument]) and `annotations.pdf` ([AnnotationsDocument]).
 *
 * Subclass it once per engine, like [DocumentEditingContract]: the fake on the JVM, MuPDF in process and across
 * processes in instrumented tests.
 */
@Suppress("TooManyFunctions")
abstract class DocumentSavingContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    protected abstract fun smokeSource(): DocumentSource

    protected abstract fun protectedSmokeSource(): DocumentSource

    protected abstract fun damagedSmokeSource(): DocumentSource

    protected abstract fun annotationsSource(): DocumentSource

    /** `smoke.pdf` with bytes before its PDF header, which readers skip ([leadingBytesOf]). */
    protected abstract fun leadingBytesSmokeSource(): DocumentSource

    /** A private directory for the files saves write; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed; the fake checks for leaked sessions and pixels here. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        files.forEach { it.delete() }
        verifyAfterTest()
    }

    /** An empty file a save writes into; the test closes it unless a session took it. */
    private fun newFile(): Pair<WritableDocumentFile, File> {
        val path = File.createTempFile("saved-", ".pdf", scratchDirectory()).also(files::add)
        val access = RandomAccessFile(path, "rw")
        return FileDescriptorFile(path.name, access.fd, access) to path
    }

    /** What [path] holds, as a new source of its own. */
    private fun sourceOf(path: File): DocumentSource {
        val access = RandomAccessFile(path, "r")
        return kept(FileDescriptorSource(path.name, access.fd, access))
    }

    private suspend fun saveInto(session: DocumentSession): File {
        val (file, path) = newFile()
        try {
            val report = session.save(file)
            assertThat(report.size).isEqualTo(path.length())
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            // Whatever failed, the file is closed before the test reports it.
            file.close()
            throw e
        }
        return path
    }

    @Test
    fun aSavedEditIsInTheWrittenFileAndTheSessionGoesOn() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE)).added)
            val (file, path) = newFile()
            val report = session.save(file)
            assertThat(report.incremental).isTrue()
            assertThat(report.size).isEqualTo(path.length())

            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
            assertThat(session.annotations(PAGE).map { it.id }).containsExactly(id)
            assertRedAt(session, SQUARE_CENTER)

            kept(engine.openOrFail(sourceOf(path))).let { written ->
                assertThat(written.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
                val read = written.annotations(PAGE).single()
                assertThat(read.id).isEqualTo(id)
                assertThat(read.content.kind).isEqualTo(AnnotationKind.Square)
                assertThat(read.content.text).isEqualTo(RED_SQUARE.text)
                assertThat(read.content.author).isEqualTo(RED_SQUARE.author)
                assertRedAt(written, SQUARE_CENTER)
            }
        }
    }

    /** A repaired document is written in full, where objects nothing refers to any more would be kept for nobody to see. */
    @Test
    fun whatWasDeletedIsNotInAFileWrittenInFull() = runTest {
        kept(engine.openOrFail(kept(damagedSmokeSource()))).let { session ->
            val note = RED_SQUARE.copy(text = "Quicksilver", author = "Quicksilver")
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, note)).added)
            assertThat(session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(id))).state.savesInFull).isTrue()
            // Only whether it is there, as a failure would show the whole file.
            assertThat("Quicksilver" in saveInto(session).readBytes().toString(Charsets.ISO_8859_1)).isFalse()
        }
    }

    @Test
    fun editsAfterASaveAreUndoneAndSavedAgain() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val _ = saveInto(session)
            val second = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).added)
            assertThat(session.editState()).isEqualTo(EditState(canUndo = true, canRedo = false, hasUnsavedChanges = true))
            session.undo()
            assertThat(session.annotations(PAGE)).hasSize(1)
            session.redo()
            val path = saveInto(session)

            kept(engine.openOrFail(sourceOf(path))).let { written ->
                assertThat(written.annotations(PAGE).map { it.content.kind })
                    .containsExactly(AnnotationKind.Square, AnnotationKind.Text).inOrder()
                assertThat(written.annotations(PAGE).last().id).isEqualTo(second)
            }
        }
    }

    @Test
    fun annotationsOtherAppsMadeAreKept() = runTest {
        kept(engine.openOrFail(kept(annotationsSource()))).let { session ->
            session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationsDocument.SQUARE.id)))
            val path = saveInto(session)
            kept(engine.openOrFail(sourceOf(path))).let { written ->
                val expected = AnnotationsDocument.PAGE_ONE.filter { it.id != AnnotationsDocument.SQUARE.id }
                assertThat(written.annotations(PAGE).map { it.id }).containsExactlyElementsIn(expected.map { it.id }).inOrder()
                assertThat(written.annotations(PageIndex(1)).map { it.id })
                    .containsExactlyElementsIn(AnnotationsDocument.PAGE_TWO.map { it.id }).inOrder()
                assertThat(written.info.signatureCount).isEqualTo(AnnotationsDocument.SIGNATURE_FIELDS)
            }
        }
    }

    @Test
    fun detailsAreSavedInEveryKindOfFile() = runTest {
        for (source in listOf(smokeSource(), damagedSmokeSource(), annotationsSource())) {
            kept(engine.openOrFail(kept(source))).let { session ->
                val details = DocumentEdit.SetDetails("כותרת 📚 (draft)", "José", "", "one; two")
                session.edit(details)
                val changed = session.metadata()
                val path = saveInto(session)
                assertWithMessage(source.name).that(session.metadata()).isEqualTo(changed)
                kept(engine.openOrFail(sourceOf(path))).let { written ->
                    assertWithMessage(source.name).that(written.info.metadata).isEqualTo(changed)
                    assertThat(changed.title).isEqualTo(details.title)
                    assertThat(changed.subject).isNull()
                }
            }
        }
    }

    @Test
    fun flattenedAnnotationsAndOutlineEntriesAreSaved() = runTest {
        kept(engine.openOrFail(kept(annotationsSource()))).let { session ->
            val square = AnnotationsDocument.SQUARE.content.bounds
            val inside = Point((square.left + square.right) / 2, (square.top + square.bottom) / 2)
            val fill = colorAt(session, inside)
            session.edit(DocumentEdit.FlattenAllAnnotations)
            val entry = DocumentEdit.OutlineEntry("Page two", PageIndex(1))
            session.edit(DocumentEdit.AddOutlineEntries("Bookmarks", listOf(entry)))
            val path = saveInto(session)
            kept(engine.openOrFail(sourceOf(path))).let { written ->
                assertThat(written.annotations(PAGE)).isEmpty()
                assertThat(written.annotations(PageIndex(1))).isEmpty()
                assertColorNear(colorAt(written, inside), fill, tolerance = COLOR_TOLERANCE, where = "flattened square")
                val heading = written.outline().last()
                assertThat(heading.title).isEqualTo("Bookmarks")
                assertThat(heading.children.map { it.title }).containsExactly(entry.title)
                assertThat(written.info.signatureCount).isEqualTo(AnnotationsDocument.SIGNATURE_FIELDS)
            }
        }
    }

    /** What an undo took away is made again, not taken for still there. */
    @Test
    fun stampsMadeAgainAfterAnUndoAreInTheFile() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            val stamps = listOf(
                DocumentEdit.AddStamp(PAGE, Rect(100f, 550f, 200f, 600f), Stamp.Picture(TestPictures.png(40, 20, STAMP_BLUE))),
                DocumentEdit.AddStamp(PAGE, Rect(100f, 400f, 300f, 500f), Stamp.Words("SBDraft", "\u4e0b\u66f8\u304d", "", STAMP_BLUE)),
            )
            for (stamp in stamps) session.edit(stamp)
            val looks = stamps.map { pixelsIn(session, it.bounds) }
            repeat(stamps.size) { session.undo() }
            for (stamp in stamps.asReversed()) session.edit(stamp)
            assertThat(stamps.map { pixelsIn(session, it.bounds) } == looks).isTrue()
            kept(engine.openOrFail(sourceOf(saveInto(session)))).let { written ->
                assertThat(stamps.map { pixelsIn(written, it.bounds) } == looks).isTrue()
            }
        }
    }

    /** The pixels [session] draws in [area] of the page. */
    private suspend fun pixelsIn(session: DocumentSession, area: Rect): List<Byte> {
        val region = PixelRegion(area.left.toInt(), area.top.toInt(), area.width.toInt(), area.height.toInt())
        val request = RenderRequest(PAGE, 1f, region)
        return session.render(request).use { image -> List(image.pixels.remaining()) { image.pixels.get(it) } }
    }

    @Test
    fun stampsAreSavedAsTheyWereMade() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            val words = Stamp.Words("SBDraft", "BROUILLON", "17 déc. 2026", STAMP_BLUE)
            session.edit(DocumentEdit.AddStamp(PAGE, Rect(100f, 400f, 300f, 500f), words, "Dana Levi"))
            session.edit(DocumentEdit.AddStamp(PAGE, Rect(100f, 550f, 200f, 600f), Stamp.Picture(TestPictures.png(40, 20, STAMP_BLUE))))
            val made = session.annotations(PAGE)
            val path = saveInto(session)
            kept(engine.openOrFail(sourceOf(path))).let { written ->
                val read = written.annotations(PAGE)
                assertThat(read.map { it.content.kind }).containsExactly(AnnotationKind.Stamp, AnnotationKind.Stamp)
                assertThat(read.map { it.content.copy(bounds = Rect(0f, 0f, 0f, 0f)) })
                    .containsExactlyElementsIn(made.map { it.content.copy(bounds = Rect(0f, 0f, 0f, 0f)) }).inOrder()
                for ((after, before) in read.zip(made)) {
                    assertThat(after.content.bounds.coversNear(before.content.bounds, POINT_TOLERANCE)).isTrue()
                    assertThat(before.content.bounds.coversNear(after.content.bounds, POINT_TOLERANCE)).isTrue()
                }
            }
        }
    }

    @Test
    fun aDocumentWithoutEditsIsWrittenAsItIs() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            val path = saveInto(session)
            kept(engine.openOrFail(sourceOf(path))).let { written ->
                assertThat(written.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
                assertThat(written.annotations(PAGE)).isEmpty()
            }
        }
    }

    @Test
    fun aRepairedDocumentIsWrittenInFullAndNeedsNoRepairAfter() = runTest {
        kept(engine.openOrFail(kept(damagedSmokeSource()))).let { session ->
            assertThat(session.info.repaired).isTrue()
            assertThat(session.info.savedInFull).isTrue()
            assertThat(session.editState().savesInFull).isTrue()
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val (file, path) = newFile()
            val report = session.save(file)
            assertThat(report.incremental).isFalse()
            // The session reads what it wrote now, which the next save appends to.
            assertThat(session.editState().savesInFull).isFalse()
            kept(engine.openOrFail(sourceOf(path))).let { written ->
                assertThat(written.info.repaired).isFalse()
                assertThat(written.annotations(PAGE)).hasSize(1)
            }
        }
    }

    @Test
    fun aFileWithBytesBeforeItsHeaderIsWrittenInFullThenAppendedTo() = runTest {
        kept(engine.openOrFail(kept(leadingBytesSmokeSource()))).let { session ->
            assertThat(session.info.repaired).isFalse()
            assertThat(session.info.savedInFull).isTrue()
            assertThat(session.editState().savesInFull).isTrue()
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val (file, path) = newFile()
            assertThat(session.save(file).incremental).isFalse()
            assertThat(session.editState().savesInFull).isFalse()
            kept(engine.openOrFail(sourceOf(path))).let { written ->
                assertThat(written.info.repaired).isFalse()
                assertThat(written.info.savedInFull).isFalse()
                assertThat(written.annotations(PAGE)).hasSize(1)
            }

            // What the save wrote starts with its header, so the next save appends to it.
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val (next, nextPath) = newFile()
            assertThat(session.save(next).incremental).isTrue()
            kept(engine.openOrFail(sourceOf(nextPath))).let { written -> assertThat(written.annotations(PAGE)).hasSize(2) }
        }
    }

    @Test
    fun anEncryptedDocumentStaysEncrypted() = runTest {
        val password = DocumentPassword(SmokeDocument.PASSWORD)
        kept(engine.openOrFail(kept(protectedSmokeSource()), password)).let { session ->
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val path = saveInto(session)
            assertRedAt(session, SQUARE_CENTER)
            assertThat(engine.open(sourceOf(path))).isEqualTo(OpenResult.PasswordRequired)
            kept(engine.openOrFail(sourceOf(path), password)).let { written ->
                assertThat(written.info.security).isEqualTo(SmokeDocument.PROTECTED_SECURITY)
                assertThat(written.annotations(PAGE)).hasSize(1)
            }
        }
    }

    /** As on a full disk, every write fails: Android lets no app open `/dev/full`, so the file is open only for reading. */
    @Test
    fun aFileThatTakesNoWritesFailsTheSaveAndTheSessionGoesOn() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val path = File.createTempFile("refusing-", ".pdf", scratchDirectory()).also(files::add)
            val access = RandomAccessFile(path, "r")
            val file = kept(FileDescriptorFile(path.name, access.fd, access))
            assertThrowsSuspending<DocumentDamagedException> { session.save(file) }

            assertThat(session.editState()).isEqualTo(EditState(canUndo = true, canRedo = false, hasUnsavedChanges = true))
            assertRedAt(session, SQUARE_CENTER)
            val saved = saveInto(session)
            kept(engine.openOrFail(sourceOf(saved))).let { written -> assertThat(written.annotations(PAGE)).hasSize(1) }
        }
    }

    /** `/dev/null` takes the whole document and holds none of it, so the save fails only once everything was written. */
    @Test
    fun aSaveThatFailsOnceWrittenCanBeMadeAgain() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            session.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
            session.undo()
            val before = session.editState()
            val access = RandomAccessFile("/dev/null", "rw")
            val nowhere = kept(FileDescriptorFile("nowhere", access.fd, access))
            assertThrowsSuspending<DocumentDamagedException> { session.save(nowhere) }

            assertThat(session.editState()).isEqualTo(before)
            session.redo()
            val saved = saveInto(session)
            kept(engine.openOrFail(sourceOf(saved))).let { written -> assertThat(written.annotations(PAGE)).hasSize(2) }
        }
    }

    @Test
    fun aSavedFileIsLetGoOnceALaterSaveTookItsPlace() = runTest {
        kept(engine.openOrFail(kept(smokeSource()))).let { session ->
            session.edit(DocumentEdit.AddAnnotation(PAGE, RED_SQUARE))
            val (first, firstClosed) = trackedFile()
            session.save(first)
            session.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
            val (second, _) = trackedFile()
            session.save(second)

            // The document is read from the second file now: the first is closed, so its storage is given back once its
            // name goes, rather than when the document closes.
            assertThat(firstClosed()).isTrue()
            assertRedAt(session, SQUARE_CENTER)
            assertThat(session.annotations(PAGE)).hasSize(2)
        }
    }

    /** An empty file a save writes into, and whether it was closed; the test closes it unless a session took it. */
    private fun trackedFile(): Pair<WritableDocumentFile, () -> Boolean> {
        val path = File.createTempFile("saved-", ".pdf", scratchDirectory()).also(files::add)
        val access = RandomAccessFile(path, "rw")
        var closed = false
        val owner = AutoCloseable {
            closed = true
            access.close()
        }
        return FileDescriptorFile(path.name, access.fd, owner) to { closed }
    }

    @Test
    fun aClosedSessionCannotSave() = runTest {
        val session = engine.openOrFail(kept(smokeSource()))
        session.close()
        val (file, _) = newFile()
        kept(file)
        assertThrowsSuspending<IllegalStateException> { session.save(file) }
    }

    private suspend fun colorAt(session: DocumentSession, point: Point): Int =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { it.argbAt(point.x.toInt(), point.y.toInt()) }

    private suspend fun assertRedAt(session: DocumentSession, point: Point) {
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { pixels ->
            assertColorNear(pixels.argbAt(point.x.toInt(), point.y.toInt()), RED, tolerance = COLOR_TOLERANCE, where = "$point")
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val RED: Int = 0xFFFF0000.toInt()
        const val COLOR_TOLERANCE = 8
        const val STAMP_BLUE = 0x1565C0
        const val POINT_TOLERANCE = 0.05f

        /** A filled square below the smoke document's green box, where the page is white. */
        val RED_SQUARE = AnnotationContent(
            kind = AnnotationKind.Square,
            bounds = Rect(100f, 400f, 200f, 500f),
            color = 0xFF0000,
            interiorColor = 0xFF0000,
            borderWidth = 2f,
            text = "A square",
            author = "Dana Levi",
        )
        val SQUARE_CENTER = Point(150f, 450f)
        val NOTE = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(500f, 100f, 520f, 120f), color = 0xFFCC00, text = "A note")
    }
}

/** [bytes] with what some writers put before a PDF's header, which readers skip. */
fun leadingBytesOf(bytes: ByteArray): ByteArray = "Leading bytes\n".toByteArray(Charsets.US_ASCII) + bytes
