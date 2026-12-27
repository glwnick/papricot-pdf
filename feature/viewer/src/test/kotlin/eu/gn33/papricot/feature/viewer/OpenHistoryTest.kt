// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentPlace
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

class OpenHistoryTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeDocumentEngine()
    private val history = RecordingHistory()

    /** Encodes a thumbnail as its width and height, so tests can check what was rendered. */
    private val openHistory =
        OpenHistory(history, { pixels -> byteArrayOf(pixels.width.toByte(), pixels.height.toByte()) }, dispatcher, dispatcher)

    private fun test(document: FakeDocument, block: suspend TestScope.(DocumentSession) -> Unit) = runTest(dispatcher) {
        val session = (engine.open(document.asSource(), null) as OpenResult.Opened).session
        session.use { block(it) }
        engine.assertNoLeaks()
    }

    @Test
    fun recordsTheOpenThenAThumbnailOfPage1FittedToTheThumbnailSize() = test(
        FakeDocument(listOf(FakePage(size = A4), FakePage()))
    ) { session ->
        openHistory.record("content://a", "Atlas.pdf", session, thumbnail = true)

        assertThat(history.recorded).containsExactly("content://a" to "Atlas.pdf")
        // A portrait page's height is the thumbnail size (100 in the fake history); its width follows its shape.
        assertThat(history.thumbnails["content://a"]?.toList()).isEqualTo(listOf<Byte>(71, 100))
        assertThat(engine.renderRequests.single().page).isEqualTo(PageIndex(0))
    }

    @Test
    fun aDocumentThatNeededAPasswordIsRecordedWithoutItsContent() = test(FakeDocument(listOf(FakePage()))) { session ->
        openHistory.record("content://a", "Atlas.pdf", session, thumbnail = false)

        assertThat(history.recorded).containsExactly("content://a" to "Atlas.pdf")
        assertThat(history.thumbnails).isEmpty()
        assertThat(engine.renderRequests).isEmpty()
    }

    @Test
    fun aDamagedFirstPageLeavesTheDocumentWithoutAThumbnail() = test(
        FakeDocument(listOf(FakePage(damaged = true), FakePage()))
    ) { session ->
        openHistory.record("content://a", "Atlas.pdf", session, thumbnail = true)

        assertThat(history.recorded).containsExactly("content://a" to "Atlas.pdf")
        assertThat(history.thumbnails).isEmpty()
    }

    @Test
    fun aDocumentTheHistoryDoesNotKeepGetsNoThumbnailRendered() = test(FakeDocument(listOf(FakePage()))) { session ->
        history.keeps = false

        openHistory.record("content://a", "Atlas.pdf", session, thumbnail = true)

        assertThat(history.thumbnails).isEmpty()
        assertThat(engine.renderRequests).isEmpty()
    }

    /** The words redacted from page 1 must not stay on the picture of it (docs/adr/0080-redaction.md). */
    @Test
    fun aSaveAfterSomethingWasTakenOutDrawsTheThumbnailAgain() = test(FakeDocument(listOf(FakePage(size = A4)))) { session ->
        var uri: String? = "content://a"
        val thumbnail = KeptThumbnail(openHistory, session) { uri }
        thumbnail.saved("content://a")
        thumbnail.tookOut()
        thumbnail.saved("content://copy")
        assertThat(engine.renderRequests).isEmpty()

        thumbnail.saved("content://a")
        assertThat(history.thumbnails.keys).containsExactly("content://a")
        thumbnail.saved("content://a")
        assertThat(engine.renderRequests).hasSize(1)

        // Opened with a password.
        uri = null
        thumbnail.tookOut()
        thumbnail.saved("content://a")
        assertThat(engine.renderRequests).hasSize(1)
    }

    @Test
    fun theOldThumbnailGoesEvenIfNoNewOneCanBeDrawn() = test(FakeDocument(listOf(FakePage(damaged = true)))) { session ->
        history.thumbnails["content://a"] = byteArrayOf(1)
        val thumbnail = KeptThumbnail(openHistory, session) { "content://a" }
        thumbnail.tookOut()
        thumbnail.saved("content://a")
        assertThat(history.thumbnails).isEmpty()
    }

    private companion object {
        val A4 = PageSize(595f, 842f)
    }
}

/** A history that keeps what it was told, with thumbnails 100 pixels on their longer side. */
internal class RecordingHistory : DocumentHistory {
    val recorded = mutableListOf<Pair<String, String>>()
    val thumbnails = mutableMapOf<String, ByteArray>()

    override val thumbnailSize: Int = 100

    /** Whether the history keeps what it is told, as it does unless history is off or incognito. */
    var keeps = true

    override suspend fun record(uri: String, displayName: String): Boolean {
        recorded += uri to displayName
        return keeps
    }

    override suspend fun storeThumbnail(uri: String, jpeg: ByteArray?) {
        if (jpeg == null) thumbnails.remove(uri) else thumbnails[uri] = jpeg
    }

    /** Every place kept, in order; [places] is what the history would answer. */
    val kept = mutableListOf<Pair<String, DocumentPlace>>()
    val places = mutableMapOf<String, DocumentPlace>()

    override suspend fun place(uri: String): DocumentPlace? = places[uri]

    override fun keepPlace(uri: String, place: DocumentPlace) {
        kept += uri to place
        places[uri] = place
    }
}
