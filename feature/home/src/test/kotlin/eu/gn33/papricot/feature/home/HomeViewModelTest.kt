// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.storage.BookmarkDao
import eu.gn33.papricot.core.storage.DocumentAccess
import eu.gn33.papricot.core.storage.HistoryFiles
import eu.gn33.papricot.core.storage.HistoryMode
import eu.gn33.papricot.core.storage.HistoryTables
import eu.gn33.papricot.core.storage.RecentDocumentDao
import eu.gn33.papricot.core.storage.RecentDocumentEntity
import eu.gn33.papricot.core.storage.RecentDocuments
import eu.gn33.papricot.core.storage.RecentOpen
import eu.gn33.papricot.core.storage.RecentPlace
import eu.gn33.papricot.core.storage.UriPermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()
    private val dao = FakeRecentDocumentDao()
    private val permissions = FakeUriPermissions()
    private val access = mutableMapOf<String, DocumentAccess>()

    // DataStore writes on its own scope, with real IO; the tests wait for its results on Dispatchers.IO.
    private val settingsScope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var settings: SettingsRepository
    private lateinit var recents: RecentDocuments
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        settings = SettingsRepository.create(folder.newFile("settings.pb").also { it.delete() }, settingsScope)
        val files = HistoryFiles.inFolder(folder.newFolder("history"))
        // As the app's: history off wins over incognito.
        val mode = settings.settings.map {
            if (it.historyOff) HistoryMode.Off else if (it.incognito) HistoryMode.Incognito else HistoryMode.Recording
        }
        recents = RecentDocuments(Tables(dao), permissions, files, mode, settingsScope)
        viewModel = HomeViewModel(recents, settings, { access[it] ?: DocumentAccess.Gone }, dispatcher)
    }

    @After
    fun tearDown() {
        settingsScope.cancel()
        Dispatchers.resetMain()
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    private suspend fun ready(): HomeUiState.Ready =
        withContext(Dispatchers.IO) { viewModel.state.first { it is HomeUiState.Ready } as HomeUiState.Ready }

    private suspend fun readyWhere(condition: (HomeUiState.Ready) -> Boolean): HomeUiState.Ready =
        withContext(Dispatchers.IO) { viewModel.state.first { it is HomeUiState.Ready && condition(it) } as HomeUiState.Ready }

    private suspend fun open(uri: String, name: String, at: Long, favorite: Boolean = false) {
        dao.save(RecentDocumentEntity(uri, name, at, favorite))
        permissions.take(uri)
    }

    private val HomeUiState.Ready.names get() = Pair(favorites.map { it.displayName }, others.map { it.displayName })

    @Test
    fun withoutRecentsHomeIsReadyAndEmpty() = test {
        val state = ready()

        assertThat(state.hasRecents).isFalse()
        assertThat(state.historyOff).isFalse()
        assertThat(state.names).isEqualTo(Pair(emptyList<String>(), emptyList<String>()))
    }

    @Test
    fun favoritesComeFirstThenTheRestByLastOpened() = test {
        open("content://a", "Atlas.pdf", at = 1)
        open("content://b", "Budget.pdf", at = 3)
        open("content://c", "Contract.pdf", at = 2, favorite = true)

        val state = readyWhere { it.hasRecents && it.others.size == 2 }

        assertThat(state.names).isEqualTo(Pair(listOf("Contract.pdf"), listOf("Budget.pdf", "Atlas.pdf")))
    }

    @Test
    fun searchFiltersByNameIgnoringCaseAndSpaces() = test {
        open("content://a", "Atlas.pdf", at = 1)
        open("content://b", "Budget 2026.pdf", at = 2)
        readyWhere { it.others.size == 2 }

        viewModel.search(" budget ")
        val state = readyWhere { it.query == " budget " }

        assertThat(state.names).isEqualTo(Pair(emptyList<String>(), listOf("Budget 2026.pdf")))
        // A search that matches nothing is not an empty history.
        viewModel.search("zebra")
        val none = readyWhere { it.query == "zebra" }
        assertThat(none.hasRecents).isTrue()
        assertThat(none.names).isEqualTo(Pair(emptyList<String>(), emptyList<String>()))
    }

    @Test
    fun openingARecentOpensItOrSaysWhetherItIsGoneOrOnlyItsAccessEnded() = test {
        open("content://a", "Atlas.pdf", at = 1)
        open("content://b", "Budget.pdf", at = 2)
        open("content://c", "Contract.pdf", at = 3)
        access["content://a"] = DocumentAccess.Readable
        access["content://c"] = DocumentAccess.Ended
        val (atlas, budget, contract) = readyWhere { it.others.size == 3 }.others.sortedBy { it.displayName }

        viewModel.open(atlas)
        viewModel.open(budget)
        viewModel.open(contract)

        val events = withContext(Dispatchers.IO) { viewModel.homeEvents.take(3).toList() }
        assertThat(events)
            .containsExactly(HomeEvent.Open("content://a"), HomeEvent.Missing(budget), HomeEvent.AccessEnded(contract)).inOrder()
    }

    @Test
    fun favoritesCanBeAddedAndRemoved() = test {
        open("content://a", "Atlas.pdf", at = 1)
        val atlas = readyWhere { it.hasRecents }.others.single()

        viewModel.setFavorite(atlas, true)
        assertThat(readyWhere { it.favorites.isNotEmpty() }.names).isEqualTo(Pair(listOf("Atlas.pdf"), emptyList<String>()))

        viewModel.setFavorite(atlas.copy(favorite = true), false)
        assertThat(readyWhere { it.favorites.isEmpty() }.names).isEqualTo(Pair(emptyList<String>(), listOf("Atlas.pdf")))
    }

    @Test
    fun aRemovedRecentLeavesAtOnceAndComesBackWithUndo() = test {
        open("content://a", "Atlas.pdf", at = 1)
        val atlas = readyWhere { it.hasRecents }.others.single()

        viewModel.remove(atlas)

        assertThat(readyWhere { !it.hasRecents }.others).isEmpty()
        assertThat(withContext(Dispatchers.IO) { viewModel.homeEvents.first() }).isEqualTo(HomeEvent.Removed(atlas))
        // Until the removal is final, the app keeps its access, so "Undo" brings the file back as it was.
        assertThat(permissions.held()).containsExactly("content://a")
        viewModel.undoRemove(atlas)
        assertThat(readyWhere { it.hasRecents }.others).containsExactly(atlas)
    }

    @Test
    fun aConfirmedRemovalGivesBackTheFileAccess() = test {
        open("content://a", "Atlas.pdf", at = 1)
        open("content://b", "Budget.pdf", at = 2)
        val atlas = readyWhere { it.others.size == 2 }.others.first { it.displayName == "Atlas.pdf" }

        viewModel.remove(atlas)
        viewModel.confirmRemove(atlas)

        assertThat(readyWhere { it.others.size == 1 }.names).isEqualTo(Pair(emptyList<String>(), listOf("Budget.pdf")))
        assertThat(dao.uris()).containsExactly("content://b")
        assertThat(permissions.held()).containsExactly("content://b")
    }

    /** The user removes a recent, then opens the same file again while "Undo" still shows. */
    @Test
    fun aRemovedRecentOpenedAgainStaysOnTheList() = test {
        open("content://a", "Atlas.pdf", at = 1)
        val atlas = readyWhere { it.hasRecents }.others.single()
        viewModel.remove(atlas)
        readyWhere { !it.hasRecents }

        open("content://a", "Atlas.pdf", at = 2)

        assertThat(readyWhere { it.hasRecents }.others).containsExactly(atlas.copy(lastOpenedAt = 2))
        viewModel.confirmRemove(atlas)
        assertThat(dao.uris()).containsExactly("content://a")
        assertThat(permissions.held()).containsExactly("content://a")
        assertThat(readyWhere { it.hasRecents }.others).containsExactly(atlas.copy(lastOpenedAt = 2))
    }

    @Test
    fun clearingDeletesTheListAndEveryFileAccess() = test {
        open("content://a", "Atlas.pdf", at = 1, favorite = true)
        open("content://b", "Budget.pdf", at = 2)
        readyWhere { it.hasRecents }

        viewModel.clear()

        assertThat(readyWhere { !it.hasRecents }.historyOff).isFalse()
        assertThat(permissions.held()).isEmpty()
    }

    @Test
    fun aChangeThatCannotBeStoredIsReported() = test {
        // A file where the settings' folder should be: they can be read (there are none yet), but not written.
        val blocked = folder.newFile("not-a-folder").resolve("settings.pb")
        val viewModel = HomeViewModel(recents, SettingsRepository.create(blocked, settingsScope), { DocumentAccess.Readable }, dispatcher)

        viewModel.setHistoryOff(true)

        assertThat(withContext(Dispatchers.IO) { viewModel.homeEvents.first() }).isEqualTo(HomeEvent.NotSaved)
    }

    @Test
    fun turningHistoryOffDeletesTheListAndStopsRecording() = test {
        open("content://a", "Atlas.pdf", at = 1)
        readyWhere { it.hasRecents }

        viewModel.setHistoryOff(true)
        // The list and the settings reach the state each on its own, in either order; home shows no list while history is
        // off either way.
        readyWhere { it.historyOff && !it.hasRecents }
        recents.record("content://b", "Budget.pdf")

        assertThat(dao.uris()).isEmpty()
        assertThat(permissions.held()).isEmpty()

        viewModel.setHistoryOff(false)
        readyWhere { !it.historyOff }
        recents.record("content://b", "Budget.pdf")
        assertThat(readyWhere { it.hasRecents }.names).isEqualTo(Pair(emptyList<String>(), listOf("Budget.pdf")))
    }

    @Test
    fun incognitoKeepsTheListAndAddsNothingToIt() = test {
        open("content://a", "Atlas.pdf", at = 1)
        readyWhere { it.hasRecents }

        viewModel.setIncognito(true)
        val incognito = readyWhere { it.incognito }
        recents.record("content://b", "Budget.pdf")

        assertThat(incognito.historyOff).isFalse()
        assertThat(dao.uris()).containsExactly("content://a")
        assertThat(permissions.held()).containsExactly("content://a")

        viewModel.setIncognito(false)
        readyWhere { !it.incognito }
        recents.record("content://b", "Budget.pdf")
        assertThat(dao.uris()).containsExactly("content://a", "content://b")
    }
}

/** The recent documents table, in memory, ordered as the real query orders it. */
private class FakeRecentDocumentDao : RecentDocumentDao {
    private val rows = MutableStateFlow(emptyMap<String, RecentDocumentEntity>())

    override fun observeAll() = rows.map { all -> all.values.sortedByDescending { it.lastOpenedAt } }

    override suspend fun find(uri: String) = rows.value[uri]

    override suspend fun save(document: RecentDocumentEntity) {
        rows.value += document.uri to document
    }

    override suspend fun setOpened(open: RecentOpen): Int {
        val row = rows.value[open.uri] ?: return 0
        save(row.copy(displayName = open.displayName, lastOpenedAt = open.lastOpenedAt))
        return 1
    }

    override suspend fun setPlace(place: RecentPlace) = error("Home keeps no places")

    override suspend fun remove(uri: String, openedAt: Long?) {
        if (openedAt == null || rows.value[uri]?.lastOpenedAt == openedAt) rows.value -= uri
    }

    override suspend fun clear() {
        rows.value = emptyMap()
    }

    override suspend fun setFavorite(uri: String, favorite: Boolean) {
        rows.value[uri]?.let { save(it.copy(favorite = favorite)) }
    }

    /** Home keeps no bookmarks, so only favorites are spared. */
    override suspend fun beyond(keep: Int, opened: String, sparing: Boolean) = rows.value.values
        .filterNot { it.uri == opened || sparing && it.favorite }
        .sortedBy { it.lastOpenedAt }
        .take(maxOf(0, rows.value.size - keep))
        .map { it.uri }

    override suspend fun uris() = rows.value.keys.toList()
}

/** The fake recent documents, and no bookmarks: home never reads or changes them (`:core:storage` tests them on devices). */
private class Tables(private val documents: RecentDocumentDao) : HistoryTables {
    override fun recentDocuments() = documents

    override fun bookmarks(): BookmarkDao = error("Home keeps no bookmarks")
}

private class FakeUriPermissions : UriPermissions {
    private val granted = mutableSetOf<String>()

    override fun take(uri: String) = granted.add(uri).let { true }

    override fun release(uri: String) {
        granted -= uri
    }

    override fun held(): Set<String> = granted.toSet()
}
