// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, PapricotDatabase::class.java).build()
    private val recents = database.recentDocuments()

    /** Builds databases from the exported schemas, so every future version can be tested against the ones before. */
    @get:Rule
    val migrations = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), PapricotDatabase::class.java)

    @After
    fun close() = database.close()

    private fun document(uri: String, openedAt: Long) = RecentDocumentEntity(uri, "$uri.pdf", openedAt)

    @Test
    fun listsRecentDocumentsMostRecentFirst() = runTest {
        recents.save(document("content://a", openedAt = 1))
        recents.save(document("content://b", openedAt = 3))
        recents.save(document("content://c", openedAt = 2))
        assertThat(recents.observeAll().first().map { it.uri }).containsExactly("content://b", "content://c", "content://a").inOrder()
    }

    @Test
    fun savingAgainUpdatesTheSameDocument() = runTest {
        recents.save(document("content://a", openedAt = 1))
        recents.save(document("content://a", openedAt = 5).copy(page = 41, zoom = 2.5f, favorite = true))
        val saved = recents.find("content://a")
        assertThat(saved?.page).isEqualTo(41)
        assertThat(saved?.zoom).isEqualTo(2.5f)
        assertThat(saved?.favorite).isTrue()
        assertThat(recents.observeAll().first()).hasSize(1)
    }

    @Test
    fun removesOneOrAll() = runTest {
        recents.save(document("content://a", openedAt = 1))
        recents.save(document("content://b", openedAt = 2))
        recents.remove("content://a")
        assertThat(recents.observeAll().first().map { it.uri }).containsExactly("content://b")
        recents.clear()
        assertThat(recents.observeAll().first()).isEmpty()
    }

    @Test
    fun version1UpgradesKeepingEveryDocument() = runTest {
        migrations.createDatabase(TEST_DATABASE, 1).use { old ->
            old.execSQL(
                "INSERT INTO recent_documents (uri, displayName, lastOpenedAt, favorite, page, pageOffset, centerX, zoom) " +
                    "VALUES ('content://a', 'a.pdf', 5, 1, 41, 0.25, 0.5, 2.5)",
            )
        }
        // Checks the upgraded tables against what Room expects of the current code.
        migrations.runMigrationsAndValidate(TEST_DATABASE, 2, true).close()

        val upgraded = Room.databaseBuilder(context, PapricotDatabase::class.java, TEST_DATABASE).build()
        try {
            assertThat(upgraded.recentDocuments().find("content://a")).isEqualTo(
                RecentDocumentEntity(
                    uri = "content://a",
                    displayName = "a.pdf",
                    lastOpenedAt = 5,
                    favorite = true,
                    page = 41,
                    pageOffset = 0.25,
                    centerX = 0.5,
                    zoom = 2.5f,
                    topY = 0.0,
                    layout = null,
                ),
            )
        } finally {
            upgraded.close()
        }
    }

    @Test
    fun version2UpgradesToBookmarksThatGoWithTheirDocument() = runTest {
        migrations.createDatabase(TEST_DATABASE, 2).use { old ->
            old.execSQL(
                "INSERT INTO recent_documents (uri, displayName, lastOpenedAt, favorite, page, pageOffset, centerX, zoom, topY, layout) " +
                    "VALUES ('content://a', 'a.pdf', 5, 0, 3, 0.0, 0.5, 1.0, 0.0, NULL)",
            )
        }
        migrations.runMigrationsAndValidate(TEST_DATABASE, 3, true).close()

        val upgraded = Room.databaseBuilder(context, PapricotDatabase::class.java, TEST_DATABASE).build()
        try {
            assertThat(upgraded.recentDocuments().find("content://a")?.page).isEqualTo(3)
            val bookmarks = upgraded.bookmarks()
            bookmarks.add(BookmarkEntity("content://a", page = 7, name = "Notes", createdAt = 9))
            assertThat(bookmarks.observe("content://a").first()).containsExactly(BookmarkEntity("content://a", 7, "Notes", 9))
            // Room turns foreign keys on: a bookmark needs its document, and goes with it.
            assertThrows(SQLiteConstraintException::class.java) {
                runBlocking { bookmarks.add(BookmarkEntity("content://missing", page = 1, name = null, createdAt = 9)) }
            }
            upgraded.recentDocuments().remove("content://a")
            assertThat(bookmarks.observe("content://a").first()).isEmpty()
        } finally {
            upgraded.close()
        }
    }

    private companion object {
        const val TEST_DATABASE = "migration-test.db"
    }
}
