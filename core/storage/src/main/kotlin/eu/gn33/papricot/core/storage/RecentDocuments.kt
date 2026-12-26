// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import android.os.Process
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

/**
 * What the viewer tells the history about documents it opened: the open itself, a thumbnail of page 1 whose longer
 * side is [thumbnailSize] pixels, encoded as JPEG (ADR 0017), the place the reader is at, which it asks for when
 * the document opens again (ADR 0018), and the pages they bookmarked (ADR 0026). An interface, so the viewer's tests
 * use a fake.
 *
 * Bookmarks belong to the document's entry, like its place: a history that does not keep the document keeps none, which
 * is what the defaults here do.
 */
interface DocumentHistory {
    val thumbnailSize: Int

    /**
     * Notes that the reader opened [uri]; true if it is on the list now, so a thumbnail of it would be kept. False with
     * history off or incognito, and when the open could not be written. Callers that only record may ignore it.
     */
    @IgnorableReturnValue
    suspend fun record(uri: String, displayName: String): Boolean

    /** Keeps [jpeg] as the thumbnail of [uri], in place of the one it has; with null it has none any more. */
    suspend fun storeThumbnail(uri: String, jpeg: ByteArray?)

    /**
     * Whether [uri] is on the list but was only lent to the app, so it will not open from there once Android ends the
     * loan, usually when the reader leaves the document (docs/adr/0063-lent-documents.md).
     */
    suspend fun isLent(uri: String): Boolean = false

    /** Where the reader was in [uri]; null for a document the history does not know. */
    suspend fun place(uri: String): DocumentPlace?

    /**
     * Keeps the [place] the reader is at in [uri], if the history knows the document. Returns at once and finishes even
     * if the viewer is gone by then; a [place] asked for later sees it.
     */
    fun keepPlace(uri: String, place: DocumentPlace)

    /** The bookmarks of [uri], as they change. */
    fun bookmarks(uri: String): Flow<StoredBookmarks> = flowOf(StoredBookmarks.NotKept)

    /** Bookmarks [Bookmark.page] of [uri]; a page that has a bookmark keeps the one it has. */
    suspend fun addBookmark(uri: String, bookmark: Bookmark): BookmarkChange = BookmarkChange.NotKept

    /** Gives the bookmark on [page] of [uri] the [name] (none if null or blank, [Bookmark.MAX_NAME_LENGTH] at most). */
    suspend fun renameBookmark(uri: String, page: Int, name: String?): BookmarkChange = BookmarkChange.NotKept

    suspend fun removeBookmark(uri: String, page: Int): BookmarkChange = BookmarkChange.NotKept

    /**
     * Has [uri] keep these [bookmarks] and no others, as when a save moved its pages (docs/adr/0065-following-pages.md).
     */
    suspend fun setBookmarks(uri: String, bookmarks: List<Bookmark>): BookmarkChange = BookmarkChange.NotKept

    /** Where the unsaved edits of documents on the list are kept (docs/adr/0037-unsaved-edits.md). */
    val unsavedEdits: UnsavedEdits get() = UnsavedEdits.None

    /** Remembers nothing: for screens shown without the app, as in tests. */
    object None : DocumentHistory {
        override val thumbnailSize: Int = ThumbnailStore.DEFAULT_IMAGE_SIZE

        override suspend fun record(uri: String, displayName: String): Boolean = false

        override suspend fun storeThumbnail(uri: String, jpeg: ByteArray?) = Unit

        override suspend fun place(uri: String): DocumentPlace? = null

        override fun keepPlace(uri: String, place: DocumentPlace) = Unit
    }
}

/**
 * A place in a document, whatever the screen: the viewer's `CameraAnchor`, and the page [layout] the reader chose, in
 * the viewer's own words (null if they chose none). See [RecentDocumentEntity] for the fields.
 */
data class DocumentPlace(
    val page: Int,
    val pageOffset: Double,
    val centerX: Double,
    val topY: Double,
    val zoom: Float,
    val layout: String?,
)

/**
 * A bookmarked [page] (0 for the first) with the [name] the reader gave it, if any; [createdAt] is milliseconds since the
 * epoch.
 */
data class Bookmark(val page: Int, val name: String? = null, val createdAt: Long = 0) {
    companion object {
        /** Longer names are cut: a bookmark's name is a reminder, not a note. */
        const val MAX_NAME_LENGTH: Int = 200

        /** [text] as a bookmark's name: trimmed, cut to [MAX_NAME_LENGTH] without splitting a character, none if blank. */
        fun nameOf(text: String?): String? = text?.trim()?.let(::cut)?.trim()?.ifEmpty { null }

        /**
         * [text] cut to [MAX_NAME_LENGTH], and a character that the cut (or an earlier one) split in two left out: a lone
         * half of a surrogate pair would be stored as a replacement character.
         */
        fun cut(text: String): String {
            val cut = text.take(MAX_NAME_LENGTH)
            return if (cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut
        }
    }
}

/** What the history has of a document's bookmarks. */
sealed interface StoredBookmarks {
    /** The history does not keep the document (history off, or not on the list), so it can have none. */
    data object NotKept : StoredBookmarks

    /** The app is incognito, which adds nothing to the history, bookmarks included (ADR 0031). */
    data object Incognito : StoredBookmarks

    /** The database cannot be read now. */
    data object Unreadable : StoredBookmarks

    /** By page. */
    data class Kept(val bookmarks: List<Bookmark>) : StoredBookmarks
}

/** What came of a change to bookmarks. */
enum class BookmarkChange {
    Done,

    /** The history does not keep the document (history off, or not on the list), so it can have no bookmarks. */
    NotKept,

    /** The app is incognito, which changes nothing in the history (ADR 0031). */
    Incognito,

    /** The database could not be written, as when the storage is full; everything is as it was. */
    NotSaved,

    /** There was nothing to change: the page already has a bookmark (adding), or has none (renaming, removing). */
    Unchanged,
}

/** What the history does now: records, or not (history off), or adds nothing while keeping what it has (incognito). */
enum class HistoryMode {
    Recording,

    /** Nothing is kept: the list was deleted when history was turned off. */
    Off,

    /** Nothing is added or changed, and bookmarks are not shown; what the list holds stays (ADR 0031). */
    Incognito,
}

/** A document on the home screen's list: [uri] is its content URI, [lastOpenedAt] milliseconds since the epoch. */
data class RecentDocument(val uri: String, val displayName: String, val lastOpenedAt: Long, val favorite: Boolean)

/**
 * The recent documents (ADR 0017): the one place they change. Recording keeps read access to the file (Android's
 * persistable permission, where its provider grants one) and the list to [MAX_RECENTS], dropping the least recently
 * opened that are not favorites; removing an entry gives back its permission and deletes its thumbnail and its log of
 * unsaved edits (docs/adr/0037-unsaved-edits.md), so the app holds nothing for files that are not on its list; an entry
 * with unsaved edits is never dropped to make room. With history off or incognito ([mode]) nothing is recorded: no
 * entry, place, thumbnail, bookmark or unsaved edit; while incognito, what the list holds stays, but its bookmarks are not shown or
 * changed (ADR 0031).
 *
 * The place in a document lives in its entry (ADR 0018), so it goes when the entry does, and a document that is not on
 * the list (history off, or removed) never has one; the same goes for its bookmarks (ADR 0026), and a document with
 * bookmarks stays on the list like a favorite, up to [MAX_KEPT] entries in all. [scope] writes places, and lives as long
 * as the app.
 *
 * The history is a convenience: what it cannot write on its own account (the storage is full) it leaves out, so reading
 * goes on. Changes the user asks for ([setFavorite], [remove], [clear]) return whether they were made.
 */
class RecentDocuments(
    private val tables: HistoryTables,
    private val permissions: UriPermissions,
    files: HistoryFiles,
    private val mode: Flow<HistoryMode>,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : DocumentHistory {
    private val thumbnails = files.thumbnails
    private val edits = files.unsavedEdits

    override val thumbnailSize: Int get() = thumbnails.imageSize

    private val dao = tables.recentDocuments()

    /** Asked for when bookmarks are used (Room keeps one of each). */
    private val bookmarkDao: BookmarkDao get() = tables.bookmarks()

    /** Places are written and read one after the other, in the order asked. */
    private val places = Mutex()

    /**
     * Documents get on the list and off it one at a time, with their permission and thumbnail, so the app can read every
     * file on it and holds nothing for the others.
     */
    private val list = Mutex()

    /**
     * The [mode], read from storage that may fail: settings that cannot be read leave the history as it is, as
     * incognito does, so nothing is written against the reader's wishes and reading goes on.
     */
    private val safeMode: Flow<HistoryMode> =
        mode.catch { error -> if (error is IOException) emit(HistoryMode.Incognito) else throw error }

    private val incognito: Flow<Boolean> = safeMode.map { it == HistoryMode.Incognito }.distinctUntilChanged()

    private suspend fun recordsNothing(): Boolean = safeMode.first() != HistoryMode.Recording

    /** Most recently opened first. */
    val all: Flow<List<RecentDocument>> = dao.observeAll().map { list ->
        list.map {
            RecentDocument(it.uri, it.displayName, it.lastOpenedAt, it.favorite)
        }
    }.catch { error -> if (error is SQLiteException) emit(emptyList()) else throw error }.distinctUntilChanged()

    /** Notes that the user opened [uri], named [displayName]; keeps its favorite flag and remembered position. */
    override suspend fun record(uri: String, displayName: String): Boolean {
        if (recordsNothing()) return false
        return list.withLock {
            permissions.take(uri)
            val now = clock()
            val recorded = written {
                if (dao.setOpened(RecentOpen(uri, displayName, now)) == 0) dao.save(RecentDocumentEntity(uri, displayName, now))
            }
            if (recorded) {
                // The document just opened stays, even on a list full of favorites and bookmarked documents.
                written {
                    // Unsaved edits are the reader's work, so their documents stay whatever the list holds.
                    dao.beyond(MAX_RECENTS, opened = uri).filterNot(edits::holds).forEach { removeLocked(it) }
                    dao.beyond(MAX_KEPT, opened = uri, sparing = false).filterNot(edits::holds).forEach { removeLocked(it) }
                }
            } else {
                written { if (dao.find(uri) == null) permissions.release(uri) }
            }
            recorded
        }
    }

    /**
     * Keeps the thumbnail of a document on the list; with history off, or for one not on it, nothing. A thumbnail
     * that cannot be written (the storage is full) is left out: it is a convenience, and comes back on the next open.
     * One is taken away whatever the history may write.
     */
    override suspend fun storeThumbnail(uri: String, jpeg: ByteArray?) {
        if (jpeg != null && recordsNothing()) return
        list.withLock {
            if (jpeg == null) thumbnails.delete(uri) else if (find(uri) != null) thumbnails.save(uri, jpeg)
        }
    }

    override suspend fun isLent(uri: String): Boolean = !recordsNothing() && find(uri) != null && permissions.isLent(uri)

    /** Kept only while recording, for documents on the list; a log goes with its entry. */
    override val unsavedEdits: UnsavedEdits = HistoryUnsavedEdits(edits, scope) { uri ->
        !recordsNothing() && list.withLock { find(uri) != null }
    }

    override suspend fun place(uri: String): DocumentPlace? = places.withLock { find(uri) }?.run {
        DocumentPlace(page, pageOffset, centerX, topY, zoom, layout)
    }

    override fun keepPlace(uri: String, place: DocumentPlace) {
        // Undispatched, so places queue for the lock in the order they come.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            places.withLock {
                // Incognito keeps the list, so a document on it would otherwise keep the place it was read to.
                if (!recordsNothing()) {
                    written { dao.setPlace(place.run { RecentPlace(uri, page, pageOffset, centerX, topY, zoom, layout) }) }
                }
            }
        }
    }

    override fun bookmarks(uri: String): Flow<StoredBookmarks> =
        combine(bookmarkDao.observeKept(uri), bookmarkDao.observe(uri), incognito) { kept, stored, incognito ->
            when {
                incognito -> StoredBookmarks.Incognito
                kept -> StoredBookmarks.Kept(stored.map { Bookmark(it.page, it.name, it.createdAt) })
                else -> StoredBookmarks.NotKept
            }
        }.catch { error -> if (error is SQLiteException) emit(StoredBookmarks.Unreadable) else throw error }.distinctUntilChanged()

    /** One at a time with documents getting on and off the list, so a bookmark never outlives its document's entry. */
    override suspend fun addBookmark(uri: String, bookmark: Bookmark): BookmarkChange = list.withLock {
        bookmarkChange(uri) { bookmarkDao.add(entityOf(uri, bookmark)) != NOT_ADDED }
    }

    override suspend fun renameBookmark(uri: String, page: Int, name: String?): BookmarkChange = list.withLock {
        bookmarkChange(uri) { bookmarkDao.rename(uri, page, Bookmark.nameOf(name)) > 0 }
    }

    override suspend fun removeBookmark(uri: String, page: Int): BookmarkChange = list.withLock {
        bookmarkChange(uri) { bookmarkDao.remove(uri, page) > 0 }
    }

    override suspend fun setBookmarks(uri: String, bookmarks: List<Bookmark>): BookmarkChange = list.withLock {
        bookmarkChange(uri) {
            bookmarkDao.replace(uri, bookmarks.map { entityOf(uri, it) })
            true
        }
    }

    private fun entityOf(uri: String, bookmark: Bookmark): BookmarkEntity {
        val created = if (bookmark.createdAt > 0) bookmark.createdAt else clock()
        return BookmarkEntity(uri, bookmark.page, Bookmark.nameOf(bookmark.name), created)
    }

    /** Makes [change], which says whether it changed anything, to a bookmark of [uri]. */
    private suspend fun bookmarkChange(uri: String, change: suspend () -> Boolean): BookmarkChange = try {
        when {
            incognito.first() -> BookmarkChange.Incognito
            dao.find(uri) == null -> BookmarkChange.NotKept
            change() -> BookmarkChange.Done
            else -> BookmarkChange.Unchanged
        }
    } catch (expected: SQLiteException) {
        BookmarkChange.NotSaved
    }

    /** The thumbnail file of [uri], if there is one. */
    fun thumbnail(uri: String): File? = thumbnails.find(uri)

    suspend fun setFavorite(uri: String, favorite: Boolean): Boolean = written { dao.setFavorite(uri, favorite) }

    /**
     * Takes [uri] off the list, with its permission and thumbnail. With [openedAt], only if it was last opened then: a
     * document the user opened again since they asked stays.
     */
    suspend fun remove(uri: String, openedAt: Long? = null): Boolean = list.withLock { written { removeLocked(uri, openedAt) } }

    private suspend fun removeLocked(uri: String, openedAt: Long? = null) {
        dao.remove(uri, openedAt)
        if (dao.find(uri) != null) return
        permissions.release(uri)
        thumbnails.delete(uri)
        edits.delete(uri)
    }

    /** Empties the list, and gives back every permission and thumbnail, also any left over from before. */
    suspend fun clear(): Boolean = list.withLock {
        written {
            val uris = dao.uris()
            dao.clear()
            (uris + permissions.held()).toSet().forEach(permissions::release)
            thumbnails.clear()
            edits.clear()
        }
    }

    private suspend fun find(uri: String): RecentDocumentEntity? = try {
        dao.find(uri)
    } catch (expected: SQLiteException) {
        null
    }

    /** Runs [change]; false if the database cannot be written, as when the storage is full. */
    private suspend fun written(change: suspend () -> Unit): Boolean = try {
        change()
        true
    } catch (expected: SQLiteException) {
        false
    }

    companion object {
        /** Enough for months of reading; Android keeps file permissions for at most 128 (Android 9, 10) or 512 apps' files. */
        const val MAX_RECENTS: Int = 200

        /**
         * Favorites and bookmarked documents stay beyond [MAX_RECENTS], but the list never holds more than this, under the
         * 512 permissions Android 11 and later keep (ADR 0026); beyond it the least recently opened go, whatever they are.
         */
        const val MAX_KEPT: Int = 500

        /** What adding a row that is there already returns. */
        private const val NOT_ADDED = -1L
    }
}

/** Android's persistable read permissions on documents, through the content resolver (or a fake in tests). */
interface UriPermissions {
    /** Keeps read access to [uri] across restarts if its provider allows it; false if it does not. */
    fun take(uri: String): Boolean

    fun release(uri: String)

    /** Whether the app can read [uri] only through a grant that Android will end, which it could not [take]. */
    fun isLent(uri: String): Boolean = false

    /** The URIs the app holds a persistable read permission for. */
    fun held(): Set<String>
}

/** [UriPermissions] of the app, whose [context] it is. */
class ContentUriPermissions(private val context: Context) : UriPermissions {
    private val resolver: ContentResolver get() = context.contentResolver

    // Write access too where it was granted, so a document opened again from the recent documents can be saved
    // (docs/adr/0036-saving.md); a provider that granted only reading keeps only that.
    override fun take(uri: String): Boolean {
        val document = uri.toUri()
        return try {
            resolver.takePersistableUriPermission(document, READ_AND_WRITE)
            true
        } catch (expected: SecurityException) {
            try {
                resolver.takePersistableUriPermission(document, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            } catch (@Suppress("SwallowedException") alsoExpected: SecurityException) {
                // A file another app sent without a persistable grant: it opens now, but not after the app stops.
                false
            }
        }
    }

    override fun release(uri: String) {
        val document = uri.toUri()
        for (modes in listOf(READ_AND_WRITE, Intent.FLAG_GRANT_READ_URI_PERMISSION)) {
            try {
                resolver.releasePersistableUriPermission(document, modes)
                return
            } catch (expected: SecurityException) {
                // Not held so (never granted, or Android dropped it already).
            }
        }
    }

    /** A file read without any grant, as the app's own or one open to every app, is not lent: it stays readable. */
    override fun isLent(uri: String): Boolean = uri !in held() && context.checkUriPermission(
        uri.toUri(),
        Process.myPid(),
        Process.myUid(),
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED

    override fun held(): Set<String> = resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(
        HashSet()
    ) { it.uri.toString() }
}

private const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
