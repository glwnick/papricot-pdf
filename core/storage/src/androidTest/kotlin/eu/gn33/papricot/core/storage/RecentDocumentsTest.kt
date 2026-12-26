// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class RecentDocumentsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, PapricotDatabase::class.java).build()
    private val directory = File(context.cacheDir, "thumbnails-test").also { it.deleteRecursively() }
    private val files = HistoryFiles.inFolder(directory)
    private val thumbnails = files.thumbnails
    private val permissions = FakePermissions()
    private val mode = MutableStateFlow(HistoryMode.Recording)
    private var now = 1_000L
    private val uncaught = CopyOnWriteArrayList<Throwable>()

    /** Like the app's, but what would stop the app is noted instead. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> uncaught += e })
    private val recents = RecentDocuments(database, permissions, files, mode, scope, clock = { now })

    @After
    fun close() {
        scope.cancel()
        database.close()
        directory.deleteRecursively()
    }

    private suspend fun list() = recents.all.first()

    @Test
    fun recordingListsTheDocumentMostRecentFirstAndKeepsReadAccess() = runTest {
        assertThat(recents.record("content://a", "a.pdf")).isTrue()
        now++
        recents.record("content://b", "b.pdf")
        assertThat(list().map { it.uri }).containsExactly("content://b", "content://a").inOrder()
        assertThat(permissions.held()).containsExactly("content://a", "content://b")
    }

    @Test
    fun aDocumentIsLentOnlyWhileTheListHasItAndTheAppCannotKeepItsAccess() = runTest {
        permissions.lent += "content://lent"
        assertThat(recents.isLent("content://lent")).isFalse()

        recents.record("content://lent", "lent.pdf")
        recents.record("content://kept", "kept.pdf")
        assertThat(recents.isLent("content://lent")).isTrue()
        assertThat(recents.isLent("content://kept")).isFalse()

        // Nothing is said about a list that nothing is added to.
        mode.value = HistoryMode.Incognito
        assertThat(recents.isLent("content://lent")).isFalse()
    }

    /** The app's own documents need no grant, so nothing about them ends. */
    @Test
    fun aDocumentReadWithoutAGrantIsNotLent() {
        val own = OddDocumentsProvider.uri(OddDocumentsProvider.WHOLE).toString()
        val real = ContentUriPermissions(context)
        assertThat(real.take(own)).isFalse()
        assertThat(real.isLent(own)).isFalse()
    }

    @Test
    fun openingAgainMovesItToTheTopAndKeepsItsFavoriteAndPosition() = runTest {
        recents.record("content://a", "a.pdf")
        recents.setFavorite("content://a", true)
        recents.keepPlace("content://a", PLACE)
        now++
        recents.record("content://b", "b.pdf")
        now++
        recents.record("content://a", "a renamed.pdf")
        val a = list().first()
        assertThat(a).isEqualTo(RecentDocument("content://a", "a renamed.pdf", now, favorite = true))
        assertThat(recents.place("content://a")).isEqualTo(PLACE)
    }

    @Test
    fun aPlaceAskedForSeesTheLastOneKept() = runTest {
        recents.record("content://a", "a.pdf")
        recents.setFavorite("content://a", true)
        repeat(50) { recents.keepPlace("content://a", PLACE.copy(page = it)) }
        assertThat(recents.place("content://a")).isEqualTo(PLACE.copy(page = 49))
        // Nothing else about the document changes.
        assertThat(list()).containsExactly(RecentDocument("content://a", "a.pdf", now, favorite = true))
    }

    @Test
    fun aDocumentNotOnTheListHasNoPlace() = runTest {
        recents.keepPlace("content://never-recorded", PLACE)
        assertThat(recents.place("content://never-recorded")).isNull()

        recents.record("content://a", "a.pdf")
        recents.keepPlace("content://a", PLACE)
        recents.remove("content://a")
        // As when the viewer closes after the list was cleared.
        recents.keepPlace("content://a", PLACE)
        assertThat(recents.place("content://a")).isNull()
        assertThat(list()).isEmpty()

        // Recorded again, it starts over.
        recents.record("content://a", "a.pdf")
        assertThat(recents.place("content://a")).isEqualTo(DocumentPlace(0, 0.0, 0.5, 0.0, 1f, layout = null))
    }

    @Test
    fun theListKeepsTheNewestAndEveryFavorite() = runTest {
        recents.record("content://favorite", "favorite.pdf")
        recents.setFavorite("content://favorite", true)
        thumbnails.save("content://0", byteArrayOf(1))
        repeat(RecentDocuments.MAX_RECENTS) { index ->
            now++
            recents.record("content://$index", "$index.pdf")
        }
        val uris = list().map { it.uri }
        assertThat(uris).hasSize(RecentDocuments.MAX_RECENTS)
        // The oldest that is not a favorite went, with its permission and thumbnail.
        assertThat(uris).contains("content://favorite")
        assertThat(uris).doesNotContain("content://0")
        assertThat(permissions.held()).doesNotContain("content://0")
        assertThat(thumbnails.find("content://0")).isNull()
    }

    @Test
    fun unsavedEditsAreKeptOnlyWhileRecordingAndForDocumentsOnTheList() = runTest {
        val edits = recents.unsavedEdits
        recents.record("content://a", "a.pdf")
        edits.start("content://a", FINGERPRINT, listOf(STEP))
        edits.add("content://a", EditStep.Undo)
        edits.start("content://unlisted", FINGERPRINT, listOf(STEP))
        assertThat(edits.kept("content://a")!!.steps).containsExactly(STEP, EditStep.Undo).inOrder()
        assertThat(edits.kept("content://unlisted")).isNull()

        // Incognito adds nothing and changes nothing kept, even to a log started before.
        mode.value = HistoryMode.Incognito
        edits.add("content://a", EditStep.Redo)
        edits.start("content://a", FINGERPRINT, emptyList())
        assertThat(edits.kept("content://a")!!.steps).containsExactly(STEP, EditStep.Undo).inOrder()

        // Forgetting is the reader's choice (saved or discarded), so it is done whatever the mode.
        edits.forget("content://a")
        assertThat(edits.kept("content://a")).isNull()
        mode.value = HistoryMode.Off
        edits.start("content://a", FINGERPRINT, listOf(STEP))
        assertThat(edits.kept("content://a")).isNull()
    }

    @Test
    fun unsavedEditsGoWithTheirEntryAndKeepItOnTheList() = runTest {
        val edits = recents.unsavedEdits
        recents.record("content://edited", "edited.pdf")
        edits.start("content://edited", FINGERPRINT, listOf(STEP))
        assertThat(edits.kept("content://edited")).isNotNull()
        // Even beyond what the list keeps at most: unsaved edits are the reader's work.
        repeat(RecentDocuments.MAX_KEPT) { index ->
            now++
            recents.record("content://$index", "$index.pdf")
        }
        assertThat(list().map { it.uri }).contains("content://edited")
        assertThat(edits.kept("content://edited")).isNotNull()

        assertThat(recents.remove("content://edited")).isTrue()
        assertThat(edits.kept("content://edited")).isNull()

        recents.record("content://other", "other.pdf")
        edits.start("content://other", FINGERPRINT, listOf(STEP))
        assertThat(edits.kept("content://other")).isNotNull()
        assertThat(recents.clear()).isTrue()
        assertThat(edits.kept("content://other")).isNull()
        assertThat(File(directory, UnsavedEditStore.FOLDER).list().orEmpty()).isEmpty()
    }

    @Test
    fun removingAndClearingGiveBackPermissionsAndThumbnails() = runTest {
        recents.record("content://a", "a.pdf")
        recents.record("content://b", "b.pdf")
        thumbnails.save("content://a", byteArrayOf(1))
        thumbnails.save("content://b", byteArrayOf(2))
        permissions.take("content://left-over")

        recents.remove("content://a")
        assertThat(list().map { it.uri }).containsExactly("content://b")
        assertThat(permissions.held()).doesNotContain("content://a")
        assertThat(thumbnails.find("content://a")).isNull()

        recents.clear()
        assertThat(list()).isEmpty()
        assertThat(permissions.held()).isEmpty()
        assertThat(thumbnails.find("content://b")).isNull()
    }

    @Test
    fun aRemovalLeavesADocumentOpenedAgainSince() = runTest {
        recents.record("content://a", "a.pdf")
        val asked = now++
        recents.record("content://a", "a.pdf")
        thumbnails.save("content://a", byteArrayOf(1))

        recents.remove("content://a", openedAt = asked)
        assertThat(list().map { it.uri }).containsExactly("content://a")
        assertThat(permissions.held()).containsExactly("content://a")
        assertThat(thumbnails.find("content://a")).isNotNull()

        recents.remove("content://a", openedAt = now)
        assertThat(list()).isEmpty()
        assertThat(permissions.held()).isEmpty()
        assertThat(thumbnails.find("content://a")).isNull()
    }

    /** Opened again at the very moment its removal becomes final: on the list, the app must be able to read it. */
    @Test
    fun aDocumentRecordedWhileItIsRemovedKeepsItsReadAccess() = runTest {
        recents.record("content://a", "a.pdf")
        now++
        var again: Job? = null
        permissions.beforeRelease = {
            permissions.beforeRelease = {}
            again = scope.launch { recents.record("content://a", "a.pdf") }
            // Time to finish, unless it waits for the removal.
            Thread.sleep(RACE_MS)
        }

        recents.remove("content://a")
        checkNotNull(again).join()

        assertThat(list().map { it.uri }).containsExactly("content://a")
        assertThat(permissions.held()).containsExactly("content://a")
    }

    @Test
    fun withHistoryOffNothingIsRecorded() = runTest {
        mode.value = HistoryMode.Off
        assertThat(recents.record("content://a", "a.pdf")).isFalse()
        recents.keepPlace("content://a", PLACE)
        assertThat(list()).isEmpty()
        assertThat(permissions.held()).isEmpty()
        assertThat(recents.place("content://a")).isNull()
    }

    /** Incognito keeps the list as it is: what was opened before stays, untouched, and nothing is added (ADR 0031). */
    @Test
    fun incognitoAddsNothingAndChangesNothingKept() = runTest {
        recents.record("content://a", "a.pdf")
        recents.keepPlace("content://a", PLACE)
        recents.storeThumbnail("content://a", byteArrayOf(1))
        assertThat(recents.addBookmark("content://a", Bookmark(page = 2))).isEqualTo(BookmarkChange.Done)
        val kept = list()
        // Places are written one after the other, so this waits for the one before.
        assertThat(recents.place("content://a")).isEqualTo(PLACE)

        mode.value = HistoryMode.Incognito
        now++
        assertThat(recents.record("content://a", "a.pdf")).isFalse()
        assertThat(recents.record("content://b", "b.pdf")).isFalse()
        recents.keepPlace("content://a", PLACE.copy(page = 7))
        recents.storeThumbnail("content://a", byteArrayOf(2))
        recents.storeThumbnail("content://b", byteArrayOf(3))

        assertThat(list()).isEqualTo(kept)
        assertThat(permissions.held()).containsExactly("content://a")
        assertThat(recents.place("content://a")).isEqualTo(PLACE)
        assertThat(recents.thumbnail("content://a")!!.readBytes()).isEqualTo(byteArrayOf(1))
        assertThat(recents.thumbnail("content://b")).isNull()
        // Bookmarks are neither shown nor changed, so none are added, renamed or lost while incognito.
        assertThat(recents.bookmarks("content://a").first()).isEqualTo(StoredBookmarks.Incognito)
        assertThat(recents.addBookmark("content://a", Bookmark(page = 3))).isEqualTo(BookmarkChange.Incognito)
        assertThat(recents.removeBookmark("content://a", page = 2)).isEqualTo(BookmarkChange.Incognito)

        mode.value = HistoryMode.Recording
        assertThat(
            recents.bookmarks("content://a").first()
        ).isEqualTo(StoredBookmarks.Kept(listOf(Bookmark(page = 2, createdAt = now - 1))))
    }

    /** Settings that cannot be read, as on a failing disk, leave the history as it is and never stop the app. */
    @Test
    fun unreadableSettingsChangeNothingAndStopNothing() = runTest {
        recents.record("content://a", "a.pdf")
        recents.keepPlace("content://a", PLACE)
        assertThat(recents.place("content://a")).isEqualTo(PLACE)
        val unreadable = RecentDocuments(database, permissions, files, flow { throw IOException("Unreadable") }, scope)

        assertThat(unreadable.record("content://b", "b.pdf")).isFalse()
        unreadable.keepPlace("content://a", PLACE.copy(page = 7))
        unreadable.storeThumbnail("content://a", byteArrayOf(1))
        assertThat(unreadable.bookmarks("content://a").first()).isEqualTo(StoredBookmarks.Incognito)
        assertThat(unreadable.addBookmark("content://a", Bookmark(page = 3))).isEqualTo(BookmarkChange.Incognito)

        assertThat(unreadable.place("content://a")).isEqualTo(PLACE)
        assertThat(list().map { it.uri }).containsExactly("content://a")
        assertThat(recents.thumbnail("content://a")).isNull()
        assertThat(uncaught).isEmpty()
    }

    @Test
    fun thumbnailsStayWithinTheirSizeDroppingTheLeastRecentlyUsed() {
        val store = ThumbnailStore(directory, maxBytes = 2500)
        store.save("content://a", ByteArray(1000))
        File(directory, "x").setLastModified(0)
        store.find("content://a")?.setLastModified(1_000)
        store.save("content://b", ByteArray(1000))
        store.find("content://b")?.setLastModified(2_000)
        store.save("content://c", ByteArray(1000))
        // Three do not fit; the least recently used, a, goes.
        assertThat(store.find("content://a")).isNull()
        assertThat(store.find("content://b")).isNotNull()
        assertThat(store.find("content://c")).isNotNull()
        // Files are named after a hash of the URI, never the document's name.
        assertThat(directory.list()!!.toList().none { it.contains("content") }).isTrue()
    }

    /**
     * The storage is full: the database cannot grow. The viewer records opens and places while the user reads, and
     * neither may stop the app; a change the user asked for is reported instead.
     */
    @Test
    fun aFullStorageNeverStopsTheApp() = runTest {
        recents.record("content://a", "a.pdf")
        fillStorage()

        recents.record("content://b", "b".repeat(LARGE))
        recents.keepPlace("content://a", PLACE.copy(layout = "x".repeat(LARGE)))
        // Places are written one after the other, so this waits for the one before.
        recents.place("content://a")

        assertThat(uncaught).isEmpty()
        assertThat(list().map { it.uri }).containsExactly("content://a")
        // Nothing is held for a document that did not get on the list.
        assertThat(permissions.held()).containsExactly("content://a")
    }

    private fun fillStorage() {
        val writable = database.openHelper.writableDatabase
        val pages = writable.query("PRAGMA page_count").use { it.moveToFirst().let { _ -> it.getLong(0) } }
        writable.query("PRAGMA max_page_count = $pages").use { it.moveToFirst() }
    }

    private companion object {
        /** More than fits the free space of the database's last pages. */
        const val LARGE = 200_000
        const val RACE_MS = 500L
        val PLACE = DocumentPlace(page = 41, pageOffset = 0.25, centerX = 0.4, topY = 0.1, zoom = 2.5f, layout = "paged two-pages")
        val FINGERPRINT = FileFingerprint(10, 20, "edges")
        val STEP = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(0), listOf(AnnotationId(1))))
    }

    private class FakePermissions : UriPermissions {
        private val held = mutableSetOf<String>()

        /** Documents another app only lent. */
        val lent = mutableSetOf<String>()

        override fun isLent(uri: String): Boolean = uri in lent
        var beforeRelease: () -> Unit = {}

        override fun take(uri: String): Boolean = held.add(uri).let { true }

        override fun release(uri: String) {
            beforeRelease()
            held -= uri
        }

        override fun held(): Set<String> = held.toSet()
    }
}
