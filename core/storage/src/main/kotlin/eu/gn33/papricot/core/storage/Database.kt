// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * The app's database, in app-private storage (PLAN.md section 5.5): what the user opened, never document content.
 * Every version's schema is exported to `core/storage/schemas`, and each version change comes with a migration and
 * a test that upgrades the old schema; a database is never thrown away to make an upgrade work.
 *
 * Version 2 added [RecentDocumentEntity.topY] and [RecentDocumentEntity.layout] (docs/adr/0018-remembered-place.md).
 * Version 3 added [BookmarkEntity] (docs/adr/0026-bookmarks.md).
 */
@Database(
    entities = [RecentDocumentEntity::class, BookmarkEntity::class],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
abstract class PapricotDatabase : RoomDatabase(), HistoryTables {
    abstract override fun recentDocuments(): RecentDocumentDao

    abstract override fun bookmarks(): BookmarkDao

    companion object {
        const val FILE_NAME = "papricot.db"

        fun create(context: Context): PapricotDatabase =
            Room.databaseBuilder(context.applicationContext, PapricotDatabase::class.java, FILE_NAME).build()
    }
}

/** The tables of the history: the recent documents and their bookmarks (an interface, so JVM tests can fake them). */
interface HistoryTables {
    fun recentDocuments(): RecentDocumentDao

    fun bookmarks(): BookmarkDao
}

/**
 * A document the user opened, and where they were in it (`CameraAnchor` in the viewer): [page], [pageOffset] into
 * that page, the horizontal center [centerX] as a share of the document's width, [topY] as a share of its height (for
 * pages turned sideways), and [zoom]; and the [layout] they chose, as the viewer writes it, or null for the default.
 * [uri] is the document's content URI, the key; [lastOpenedAt] is milliseconds since the epoch.
 */
@Entity(tableName = "recent_documents")
data class RecentDocumentEntity(
    @PrimaryKey val uri: String,
    val displayName: String,
    val lastOpenedAt: Long,
    val favorite: Boolean = false,
    val page: Int = 0,
    val pageOffset: Double = 0.0,
    val centerX: Double = HALF,
    val zoom: Float = 1f,
    @ColumnInfo(defaultValue = "0") val topY: Double = 0.0,
    val layout: String? = null,
) {
    private companion object {
        const val HALF = 0.5
    }
}

/** The columns of a [RecentDocumentEntity] that opening the document changes. */
data class RecentOpen(val uri: String, val displayName: String, val lastOpenedAt: Long)

/** The columns of a [RecentDocumentEntity] that reading the document changes. */
data class RecentPlace(
    val uri: String,
    val page: Int,
    val pageOffset: Double,
    val centerX: Double,
    val topY: Double,
    val zoom: Float,
    val layout: String?,
)

@Dao
interface RecentDocumentDao {
    /** Most recently opened first. */
    @Query("SELECT * FROM recent_documents ORDER BY lastOpenedAt DESC")
    fun observeAll(): Flow<List<RecentDocumentEntity>>

    @Query("SELECT * FROM recent_documents WHERE uri = :uri")
    suspend fun find(uri: String): RecentDocumentEntity?

    @Upsert
    suspend fun save(document: RecentDocumentEntity)

    /** Updates a document on the list, leaving everything else about it alone; returns 0 if it is not on the list. */
    @Update(entity = RecentDocumentEntity::class)
    suspend fun setOpened(open: RecentOpen): Int

    /** Updates the place in a document on the list; does nothing for one that is not. */
    @Update(entity = RecentDocumentEntity::class)
    suspend fun setPlace(place: RecentPlace)

    /** With [openedAt], only if the document was last opened then. */
    @Query("DELETE FROM recent_documents WHERE uri = :uri AND (:openedAt IS NULL OR lastOpenedAt = :openedAt)")
    suspend fun remove(uri: String, openedAt: Long? = null)

    @Query("DELETE FROM recent_documents")
    suspend fun clear()

    @Query("UPDATE recent_documents SET favorite = :favorite WHERE uri = :uri")
    suspend fun setFavorite(uri: String, favorite: Boolean)

    /**
     * The least recently opened documents other than [opened], as many as there are documents beyond [keep]; with
     * [sparing], only those that are neither favorites nor bookmarked.
     */
    @Query(
        "SELECT uri FROM recent_documents " +
            "WHERE uri != :opened AND (NOT :sparing OR (favorite = 0 AND uri NOT IN (SELECT uri FROM bookmarks))) " +
            "ORDER BY lastOpenedAt ASC " +
            "LIMIT max(0, (SELECT COUNT(*) FROM recent_documents) - :keep)",
    )
    suspend fun beyond(keep: Int, opened: String, sparing: Boolean = true): List<String>

    @Query("SELECT uri FROM recent_documents")
    suspend fun uris(): List<String>
}

@Dao
interface BookmarkDao {
    /** By page. */
    @Query("SELECT * FROM bookmarks WHERE uri = :uri ORDER BY page")
    fun observe(uri: String): Flow<List<BookmarkEntity>>

    /** Whether [uri] is on the recent documents, which bookmarks need. */
    @Query("SELECT EXISTS (SELECT 1 FROM recent_documents WHERE uri = :uri)")
    fun observeKept(uri: String): Flow<Boolean>

    /**
     * Adds [bookmark] unless its page has one, which returns -1; fails for a document that is not on the recent documents.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(bookmark: BookmarkEntity): Long

    /** Returns 0 if the page has no bookmark. */
    @Query("UPDATE bookmarks SET name = :name WHERE uri = :uri AND page = :page")
    suspend fun rename(uri: String, page: Int, name: String?): Int

    /** Returns 0 if the page has no bookmark. */
    @Query("DELETE FROM bookmarks WHERE uri = :uri AND page = :page")
    suspend fun remove(uri: String, page: Int): Int

    @Query("DELETE FROM bookmarks WHERE uri = :uri")
    suspend fun removeAll(uri: String)

    /** Has [uri] keep [bookmarks] and no others: all of them or, if that fails, those it had. */
    @Transaction
    suspend fun replace(uri: String, bookmarks: List<BookmarkEntity>) {
        removeAll(uri)
        for (bookmark in bookmarks) {
            val _ = add(bookmark)
        }
    }
}

/**
 * A page the reader bookmarked in the document at [uri], 0 for the first, with the [name] they gave it, if any;
 * [createdAt] is milliseconds since the epoch. A bookmark belongs to the document's entry on the recent documents and
 * goes with it (docs/adr/0026-bookmarks.md); a page has one bookmark at most.
 */
@Entity(
    tableName = "bookmarks",
    primaryKeys = ["uri", "page"],
    foreignKeys = [
        ForeignKey(entity = RecentDocumentEntity::class, parentColumns = ["uri"], childColumns = ["uri"], onDelete = ForeignKey.CASCADE),
    ],
)
data class BookmarkEntity(val uri: String, val page: Int, val name: String?, val createdAt: Long)
