// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.Binder
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEditing
import eu.gn33.papricot.core.engine.api.DocumentForms
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.assertThrowsSuspending
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A document that took over the engine process can make it answer anything, and memory can run out. The app then says
 * that the document cannot be read, or that the engine stopped; only the errors the engine API documents may reach the
 * viewer, since any other stops the app.
 */
@RunWith(AndroidJUnit4::class)
class HostileEngineTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)
    private val info = DocumentInfo(pageCount = 3, metadata = DocumentMetadata())

    private fun session(pool: SharedMemoryPool = SharedMemoryPool(0), remote: IEngineSession) = RemoteSession(remote, info, pool)

    private fun open(reply: OpenReply) = engine.openBlocking(
        object : IEngineService.Default() {
            override fun asBinder() = Binder()

            override fun openMemory(document: SharedMemory, password: String?) = reply
        },
        ZerosSource(size = 10),
        password = null,
    )

    @Test
    fun anOpenReplyWithoutASessionOrPagesIsUnreadable() {
        var closed = 0
        val remote = object : IEngineSession.Default() {
            override fun close() {
                closed++
            }
        }
        val replies = listOf(
            OpenReply().apply { pageCount = 3 },
            OpenReply().apply { session = remote },
            OpenReply().apply {
                session = remote
                pageCount = -1
            },
        )
        for (reply in replies) assertThat(open(reply)).isEqualTo(OpenResult.Failed(OpenFailure.Unreadable))
        assertThat(closed).isEqualTo(2)
    }

    @Test
    fun aVersionOrSecurityTheEngineMakesUpIsUnknown() {
        val reply = OpenReply().apply {
            session = object : IEngineSession.Default() {}
            pageCount = 1
            versionMajor = -3
            versionMinor = 7
            encryptionMethod = 99
            encryptionKeyBits = -128
            deniedPermissions = -1
            deniedToOthers = -1
        }
        val session = (open(reply) as OpenResult.Opened).session
        assertThat(session.info.version).isNull()
        // Every bit set denies every permission there is, and nothing else.
        val everything = DocumentPermission.entries.toSet()
        assertThat(session.info.security).isEqualTo(DocumentSecurity(Encryption(EncryptionMethod.Unknown), everything))
        session.close()
    }

    @Test
    fun anExceptionFromTheEngineWhileOpeningIsUnreadable() {
        val service = object : IEngineService.Default() {
            override fun openMemory(document: SharedMemory, password: String?): OpenReply = error("hostile")
        }
        assertThat(engine.openBlocking(service, ZerosSource(size = 10), null)).isEqualTo(OpenResult.Failed(OpenFailure.Unreadable))
    }

    @Test
    fun aFileTooLargeForSharedMemoryIsAReadError() = runTest {
        assertThat(engine.open(ZerosSource(size = 3L * 1024 * 1024 * 1024))).isEqualTo(OpenResult.Failed(OpenFailure.ReadError))
        engine.close()
    }

    @Test
    fun searchLeavesOutHitsThatAreNotQuadsInAText() = runTest {
        fun hit(quads: FloatArray, text: String? = "cat", start: Int = 0, end: Int = 3) = SearchHitParcel().also {
            it.quads = quads
            it.excerpt = text
            it.start = start
            it.end = end
        }
        val good = FloatArray(16) { it.toFloat() }
        val hits = listOf(good, FloatArray(0), FloatArray(7), FloatArray(9), FloatArray(8) { Float.NaN })
        val outOfText = listOf(hit(good, end = 4), hit(good, start = -1), hit(good, start = 3), hit(good, text = null))
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun search(requestId: Long, page: Int, text: String, matchCase: Boolean, wholeWords: Boolean, first: Int) =
                    SearchReply().apply { this.hits = (hits.map { hit(it) } + outOfText).toTypedArray() }
            }
        )
        assertThat(session.search(PageIndex(0), SearchQuery("x")).map { it.quads.size }).containsExactly(2)
    }

    @Test
    fun aTextLayoutThatIsNoneOrHasNoEndIsDamage() = runTest {
        fun layout(text: String?, corners: FloatArray?, isEndless: Boolean = false) = session(
            remote = object : IEngineSession.Default() {
                override fun textLayout(requestId: Long, page: Int, first: Int) = TextLayoutReply().apply {
                    this.text = text
                    this.corners = corners
                    more = isEndless
                }
            }
        )
        assertThat(layout("ab", FloatArray(16)).textLayout(PageIndex(0)).text).isEqualTo("ab")
        assertThat(layout(null, null).textLayout(PageIndex(0)).text).isEmpty()
        val many = "x".repeat(50_000)
        val none = listOf(
            layout("ab", FloatArray(15)),
            layout("ab", null),
            layout(null, FloatArray(8)),
            layout("a", FloatArray(8) { Float.NaN }),
            layout(many, FloatArray(many.length * 8), isEndless = true),
        )
        for (session in none) assertThrowsSuspending<DocumentDamagedException> { session.textLayout(PageIndex(0)) }
    }

    @Test
    fun matchesWithoutEndAreCutOff() = runTest {
        val some = Array(1_500) {
            SearchHitParcel().apply {
                quads = FloatArray(8)
                excerpt = "cat"
                end = 3
            }
        }
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun search(requestId: Long, page: Int, text: String, matchCase: Boolean, wholeWords: Boolean, first: Int) =
                    SearchReply().apply {
                        hits = some
                        more = true
                    }
            }
        )
        assertThat(session.search(PageIndex(0), SearchQuery("x"))).hasSize(SearchHit.MAX_ON_PAGE)
    }

    @Test
    fun linksLeavesOutBoxesAndPagesThatDoNotExist() = runTest {
        fun link(right: Float, page: Int, x: Float = Float.NaN) = LinkParcel().apply {
            left = 10f
            top = 10f
            this.right = right
            bottom = 20f
            this.page = page
            this.x = x
            y = x
        }
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun links(page: Int) = LinksReply().apply {
                    links = arrayOf(link(20f, 1), link(5f, 1), link(Float.NaN, 1), link(20f, 3), link(20f, 2, Float.POSITIVE_INFINITY))
                }
            }
        )
        assertThat(session.links(PageIndex(0)).map { it.target })
            .containsExactly(LinkTarget.Page(PageIndex(1), null), LinkTarget.Page(PageIndex(2), null)).inOrder()
    }

    @Test
    fun anOutlineNestedWithoutEndIsCutOff() = runTest {
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun outline(requestId: Long, first: Int) = OutlineReply().apply {
                    entries = Array(DEEP) { index ->
                        OutlineEntryParcel().apply {
                            depth = index
                            title = "$index"
                            page = -1
                        }
                    }
                }
            }
        )
        val outline = session.outline()
        assertThat(outline.single().title).isEqualTo("0")
    }

    @Test
    fun anOutlineWithoutEndIsCutOff() = runTest {
        var replies = 0
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun outline(requestId: Long, first: Int) = OutlineReply().apply {
                    replies++
                    more = true
                    entries = Array(DEEP) {
                        OutlineEntryParcel().apply {
                            title = "again"
                            page = 0
                        }
                    }
                }
            }
        )
        assertThat(session.outline().size).isAtLeast(DEEP)
        assertThat(replies).isLessThan(10)
    }

    @Test
    fun annotationsOfTheWrongShapeAreDamage() = runTest {
        val square = AnnotationParcels.encode(AnnotationContent(AnnotationKind.Square, Rect(10f, 10f, 20f, 20f))).apply { id = 10 }
        val shapes = listOf(
            AnnotationParcel().apply { kind = AnnotationKind.entries.size },
            AnnotationParcels.encode(AnnotationContent(AnnotationKind.Ink, Rect(0f, 0f, 1f, 1f))).apply {
                id = 11
                inkSizes = intArrayOf(5)
                ink = floatArrayOf(1f, 2f)
            },
            square.apply { left = 30f },
            AnnotationParcels.encode(AnnotationContent(AnnotationKind.Text, Rect(0f, 0f, 1f, 1f))).apply { id = -4 },
        )
        for (shape in shapes) {
            val session = session(
                remote = object : IEngineSession.Default() {
                    override fun annotations(page: Int, first: Int) = AnnotationsReply().apply { annotations = arrayOf(shape) }
                }
            )
            assertThrowsSuspending<DocumentDamagedException> { session.annotations(PageIndex(0)) }
        }
    }

    @Test
    fun annotationsWithoutEndAreCutOff() = runTest {
        val note = AnnotationParcels.encode(AnnotationContent(AnnotationKind.Text, Rect(10f, 10f, 20f, 20f))).apply { id = 10 }
        var replies = 0
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun annotations(page: Int, first: Int) = AnnotationsReply().apply {
                    replies++
                    more = true
                    annotations = Array(DEEP) { note }
                }
            }
        )
        assertThat(session.annotations(PageIndex(0)).size).isEqualTo(DocumentEditing.MAX_ANNOTATIONS)
        assertThat(replies).isAtMost(DocumentEditing.MAX_ANNOTATIONS / DEEP + 1)
    }

    @Test
    fun formWidgetsOfTheWrongShapeAreDamage() = runTest {
        fun field() = FormParcels.encode(FormWidget(WidgetId(10), Rect(10f, 10f, 20f, 20f), FieldKind.Text, "name"))
        val shapes = listOf(
            field().apply { kind = FieldKind.entries.size },
            field().apply { format = -1 },
            field().apply { id = -4 },
            field().apply { left = 30f },
            field().apply { top = Float.NaN },
            field().apply { onState = "Yes" },
            field().apply { maxLength = -1 },
            field().apply { value = "x".repeat(FormWidget.MAX_TEXT + 1) },
            field().apply {
                kind = FieldKind.ListBox.ordinal
                optionValues = arrayOf("a", "b")
                optionsShown = arrayOf("A")
            },
        )
        for (shape in shapes) {
            val session = session(
                remote = object : IEngineSession.Default() {
                    override fun formWidgets(page: Int, first: Int) = FormWidgetsReply().apply { widgets = arrayOf(shape) }
                }
            )
            assertThrowsSuspending<DocumentDamagedException> { session.formWidgets(PageIndex(0)) }
        }
    }

    @Test
    fun formWidgetsWithoutEndAreCutOff() = runTest {
        val field = FormParcels.encode(FormWidget(WidgetId(10), Rect(10f, 10f, 20f, 20f), FieldKind.Text, "name"))
        var replies = 0
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun formWidgets(page: Int, first: Int) = FormWidgetsReply().apply {
                    replies++
                    more = true
                    widgets = Array(DEEP) { field }
                }
            }
        )
        assertThat(session.formWidgets(PageIndex(0)).size).isEqualTo(DocumentForms.MAX_WIDGETS)
        assertThat(replies).isAtMost(DocumentForms.MAX_WIDGETS / DEEP + 1)
    }

    @Test
    fun editOutcomesOfTheWrongShapeAreDamageAndNothingToUndoIsTheCallersError() = runTest {
        val outcomes = listOf(
            EditReply().apply { changedPages = intArrayOf(3) },
            EditReply().apply {
                changedPages = intArrayOf(0)
                areaCounts = intArrayOf(2)
                areas = floatArrayOf(0f, 0f, 1f, 1f)
            },
            EditReply().apply {
                changedPages = intArrayOf(0)
                areaCounts = intArrayOf(1)
                areas = floatArrayOf(5f, 0f, 1f, 1f)
            },
            EditReply().apply { error = EngineProtocol.ERROR_INTERNAL },
        )
        for (outcome in outcomes) {
            val session = session(remote = object : IEngineSession.Default() { override fun undo() = outcome })
            assertThrowsSuspending<DocumentDamagedException> { session.undo() }
        }
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun undo() = EditReply().apply { error = EngineProtocol.ERROR_NO_STEP }
            }
        )
        assertThrowsSuspending<IllegalStateException> { session.undo() }
    }

    @Test
    fun pagesTheEngineMovesInTheWrongShapeAreDamage() = runTest {
        fun moved(vararg origins: Int, before: Int = 3) = EditReply().apply {
            pageOrigins = origins
            previousPageCount = before
        }
        val outcomes = listOf(
            moved(0, 1, 3),
            moved(0, 1, 1),
            moved(0, 1, -2),
            moved(),
            moved(0, 1, 2, before = 4),
            moved(0, 1).apply { turnedPages = intArrayOf(2) },
            // The page changed is counted in the document as it is now.
            moved(0, 1).apply { changedPages = intArrayOf(2) },
            moved(0, 1).apply { copiedIds = IntArray(PagesChange.MAX_COPIED_IDS + 1) },
        )
        for (outcome in outcomes) {
            val session = session(remote = object : IEngineSession.Default() { override fun undo() = outcome })
            assertThrowsSuspending<DocumentDamagedException> { session.undo() }
            assertThat(session.pageCount).isEqualTo(3)
        }
        val session = session(remote = object : IEngineSession.Default() { override fun undo() = moved(2, -1, 0, 1) })
        assertThat(session.undo().pages?.order?.placeOf(PageIndex(0))).isEqualTo(PageIndex(2))
        assertThat(session.pageCount).isEqualTo(4)
    }

    /** A page can go while a call that was right when it was made waits for the engine: that is no error of the caller's. */
    @Test
    fun aPageThatWentWhileItWasReadIsNotTheCallersError(): Unit = runBlocking {
        val asked = CountDownLatch(1)
        val gone = CountDownLatch(1)
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun text(page: Int): TextReply {
                    asked.countDown()
                    check(gone.await(10, TimeUnit.SECONDS)) { "Nothing was undone" }
                    throw IllegalArgumentException("Page $page is outside the document")
                }

                override fun undo() = EditReply().apply {
                    pageOrigins = intArrayOf(0, 1)
                    previousPageCount = 3
                }.also { gone.countDown() }
            }
        )
        val reading = async(Dispatchers.IO) { runCatching { session.text(PageIndex(2)) } }
        assertThat(withContext(Dispatchers.IO) { asked.await(10, TimeUnit.SECONDS) }).isTrue()
        val _ = session.undo()
        assertThat(reading.await().exceptionOrNull()).isInstanceOf(DocumentDamagedException::class.java)
        // One made afterwards is.
        assertThrowsSuspending<IllegalArgumentException> { session.text(PageIndex(2)) }
    }

    @Test
    fun whatScriptsSayInTheWrongShapeIsDamage() = runTest {
        val outcomes = listOf(
            EditReply().apply { messages = Array(ScriptMessage.MAX_MESSAGES + 1) { "Again" } },
            EditReply().apply { messages = arrayOf("x".repeat(ScriptMessage.MAX_TEXT + 1)) },
            EditReply().apply { messages = arrayOfNulls(1) },
            EditReply().apply { question = "Sure?" },
            EditReply().apply {
                question = "Sure?"
                questionButtons = 99
            },
        )
        for (outcome in outcomes) {
            val session = session(remote = object : IEngineSession.Default() { override fun undo() = outcome })
            assertThrowsSuspending<DocumentDamagedException> { session.undo() }
        }
    }

    @Test
    fun aSaveTheEngineReportsWronglyOrFailsIsDamageAndKeepsNoFile() = runTest {
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val replies = listOf<() -> SaveReply>(
            { SaveReply().apply { size = 0 } },
            { SaveReply().apply { size = -5 } },
            { SaveReply().apply { error = EngineProtocol.ERROR_INTERNAL } },
            { SaveReply().apply { error = EngineProtocol.ERROR_DAMAGED } },
            { error("hostile") },
        )
        for (reply in replies) {
            val session = session(remote = object : IEngineSession.Default() { override fun save(target: ParcelFileDescriptor) = reply() })
            val file = File.createTempFile("hostile", ".pdf", directory)
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
            val target = FileDescriptorFile(file.name, descriptor.fileDescriptor, descriptor)
            assertThrowsSuspending<DocumentDamagedException> { session.save(target) }
            // The session took no ownership of a file the engine did not save; the caller closes it.
            target.close()
            session.close()
            file.delete()
        }
    }

    @Test
    fun anEngineThatDiedBeforeASaveSaysSo() = runTest {
        val session = session(
            remote = object : IEngineSession.Default() { override fun save(
                target: ParcelFileDescriptor
            ) = throw DeadObjectException() }
        )
        val file = File.createTempFile("dead", ".pdf", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
        FileDescriptorFile(file.name, descriptor.fileDescriptor, descriptor).use { target ->
            assertThrowsSuspending<EngineDiedException> { session.save(target) }
        }
        session.close()
        file.delete()
    }

    @Test
    fun anExceptionFromTheEngineIsDamageAndAfterClosingTheSessionIsClosed() = runTest {
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun text(page: Int): TextReply = error("hostile")

                override fun links(page: Int): LinksReply = throw UnsupportedOperationException("hostile")
            }
        )
        assertThrowsSuspending<DocumentDamagedException> { session.text(PageIndex(0)) }
        assertThrowsSuspending<DocumentDamagedException> { session.links(PageIndex(0)) }
        session.close()
        assertThrowsSuspending<IllegalStateException> { session.text(PageIndex(0)) }
    }

    @Test
    fun hiddenDataThatIsLessThanNoneIsLeftOut() = runTest {
        val session = session(
            remote = object : IEngineSession.Default() {
                override fun hiddenData(counts: IntArray): Int {
                    counts.fill(-1)
                    counts[HiddenData.Scripts.ordinal] = 2
                    return EngineProtocol.OK
                }
            },
        )
        assertThat(session.hiddenData()).containsExactly(HiddenData.Scripts, 2)
    }

    @Test
    fun aRenderWithoutMemoryTriesAgainWithoutThePoolAndThenGivesUp() = runTest {
        var failures = 1
        val pool = SharedMemoryPool(maxBytes = 1024) { size ->
            if (failures-- > 0) throw ErrnoException("ashmem", OsConstants.EMFILE)
            SharedMemory.create("test", size)
        }
        val session = session(pool, object : IEngineSession.Default() {})
        val request = RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 4, 4))
        session.render(request).close()

        failures = Int.MAX_VALUE
        pool.clear()
        assertThrowsSuspending<EngineDiedException> { session.render(request) }
    }

    private class ZerosSource(override val size: Long) : DocumentSource {
        override val name = "zeros.pdf"

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = length

        override fun close() = Unit
    }

    private companion object {
        const val DEEP = 20_000
    }
}
