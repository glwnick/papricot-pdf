// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.storage.FakePictures
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.testing.storage.MemoryFolders
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import eu.gn33.papricot.core.ui.R as UiR

/** Merging files (docs/adr/0070-merging.md): the list, passwords, what cannot be read, and the new document. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MergeFilesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val sources = HashMap<String, () -> DocumentSource>()
    private val saved = SavedStateHandle()
    private val scopes = mutableListOf<CoroutineScope>()
    private var kind = OutputKind.Merged
    private lateinit var saves: File
    private lateinit var storage: MemoryFiles
    private lateinit var files: FilesToMerge

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @Before
    fun prepare() {
        saves = folder.newFolder()
        storage = MemoryFiles(saves)
        files = newList()
    }

    @After
    fun release() {
        composeRule.runOnIdle { scopes.forEach { it.cancel() } }
        composeRule.waitUntil(TIMEOUT_MS) { saves.list().orEmpty().isEmpty() && engine.openSessionCount == 0 }
        engine.assertNoLeaks()
    }

    private val pictures = FakePictures(engine, 300, 200)

    /** The list as the app has it when its screen is first shown, or shown again after Android stopped the app. */
    private fun newList(): FilesToMerge {
        val tools = FileTools(
            engine,
            DocumentSources { uri -> sources[uri.toString()]?.invoke() ?: throw IOException("No $uri") },
            storage,
            MemoryFolders(storage),
            pictures,
            Dispatchers.IO,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also(scopes::add)
        lateinit var list: FilesToMerge
        InstrumentationRegistry.getInstrumentation().runOnMainSync { list = FilesToMerge(tools, scope, saved, kind) }
        return list
    }

    private fun pdf(name: String, pages: Int, width: Float, password: String? = null): String {
        val document = FakeDocument(List(pages) { FakePage(size = PageSize(width, 100f)) }, password = password)
        return address(name).also { sources[it] = { document.asSource(name) } }
    }

    private fun address(name: String) = "content://test/$name"

    private fun show() {
        composeRule.setContent {
            PapricotTheme {
                MergeScreen(files, onAdd = {}, onMerge = { merge() }, onBack = {})
            }
        }
    }

    private fun merge() {
        files.choosing()
        storage.documents[TARGET] = ByteArray(0)
        files.merge(TARGET)
    }

    private fun add(vararg uris: String) = composeRule.runOnIdle { files.add(uris.toList()) }

    private fun string(id: Int, vararg arguments: Any) = context.getString(id, *arguments)

    private fun waitFor(text: String) = composeRule.waitUntilExactlyOneExists(hasText(text), TIMEOUT_MS)

    private fun waitForNames(vararg names: String) {
        composeRule.waitUntil("The files are ${names.toList()}", TIMEOUT_MS) {
            files.files.map { it.name } == names.toList() && files.files.all { it.content != null }
        }
        composeRule.waitForIdle()
    }

    private fun click(id: Int, vararg arguments: Any) = composeRule.onNodeWithText(string(id, *arguments)).performClick()

    private suspend fun widths(session: DocumentSession) = List(session.pageCount) { session.pageSize(PageIndex(it)).width }

    /** The widths of the merged document's pages, and its outline's titles with the page each leads to. */
    private fun merged(): Pair<List<Float>, List<Pair<String, Int>>> = runBlocking {
        val bytes = storage.documents.getValue(TARGET)
        engine.openOrFail(ByteArraySource("merged.pdf", bytes)).use { session ->
            widths(session) to session.outline().map { it.title to (it.target as LinkTarget.Page).page.value }
        }
    }

    @Test
    fun filesAreMergedInTheOrderTheReaderGivesThem() {
        show()
        composeRule.onNodeWithText(string(R.string.merge_choose)).assertIsEnabled()
        add(pdf("one.pdf", 2, 101f), address("photo.jpg"), pdf("two.pdf", 3, 102f))
        waitForNames("one.pdf", "photo.jpg", "two.pdf")
        waitFor(context.getString(R.string.merge_about, "3 files", "6 pages"))
        composeRule.onNodeWithText(string(R.string.merge_picture)).assertExists()

        composeRule.onNodeWithContentDescription(string(R.string.merge_move, "two.pdf")).performClick()
        composeRule.onNodeWithText(string(R.string.merge_move_down)).assertIsNotEnabled()
        composeRule.onNodeWithText(string(R.string.merge_move_top)).performClick()
        waitForNames("two.pdf", "one.pdf", "photo.jpg")
        composeRule.onNodeWithContentDescription(string(R.string.merge_move, "one.pdf")).performClick()
        composeRule.onNodeWithText(string(R.string.merge_move_down)).performClick()
        waitForNames("two.pdf", "photo.jpg", "one.pdf")

        click(R.string.merge_action)
        composeRule.waitUntil(TIMEOUT_MS) { files.merged == TARGET }
        val (widths, outline) = merged()
        // The picture is on a page like the one before it.
        assertThat(widths).containsExactly(102f, 102f, 102f, 102f, 101f, 101f).inOrder()
        assertThat(outline).containsExactly("two" to 0, "photo" to 3, "one" to 4).inOrder()
    }

    @Test
    fun aFileIsDraggedByItsHandle() {
        show()
        add(pdf("one.pdf", 1, 101f), pdf("two.pdf", 1, 102f), pdf("three.pdf", 1, 103f))
        waitForNames("one.pdf", "two.pdf", "three.pdf")
        composeRule.onNodeWithContentDescription(string(R.string.merge_move, "one.pdf")).performTouchInput {
            down(center)
            // A finger may rest on the handle before it drags.
            advanceEventTime(1_000)
            repeat(STEPS) { moveBy(Offset(0f, 170.dp.toPx() / STEPS)) }
        }
        waitForNames("two.pdf", "three.pdf", "one.pdf")
        composeRule.onNodeWithContentDescription(string(R.string.merge_move, "one.pdf")).performTouchInput {
            repeat(STEPS) { moveBy(Offset(0f, -100.dp.toPx() / STEPS)) }
            up()
        }
        waitForNames("two.pdf", "one.pdf", "three.pdf")
        // The drag was no tap.
        composeRule.onNodeWithText(string(R.string.merge_move_top)).assertDoesNotExist()
    }

    @Test
    fun aFileIsTakenOffAndComesBack() {
        show()
        add(pdf("one.pdf", 1, 101f), pdf("two.pdf", 1, 102f))
        waitForNames("one.pdf", "two.pdf")
        composeRule.onNodeWithText(string(R.string.merge_action)).assertIsEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.merge_remove, "one.pdf")).performClick()
        waitForNames("two.pdf")
        // One file alone is no merge.
        composeRule.onNodeWithText(string(R.string.merge_action)).assertIsNotEnabled()
        waitFor(string(R.string.merge_removed, "one.pdf"))
        click(UiR.string.ui_undo)
        waitForNames("one.pdf", "two.pdf")

        composeRule.onNodeWithContentDescription(string(R.string.merge_remove, "two.pdf")).performClick()
        val message = hasText(string(R.string.merge_removed, "two.pdf"))
        composeRule.waitUntilExactlyOneExists(message, TIMEOUT_MS)
        composeRule.mainClock.advanceTimeBy(MESSAGE_MS)
        composeRule.waitUntilDoesNotExist(message, TIMEOUT_MS)
        // Nor does it come back when the screen turns.
        assertThat(composeRule.runOnIdle { files.removed }).isNull()
    }

    @Test
    fun passwordsAreAskedForOneByOne() {
        show()
        add(pdf("a.pdf", 1, 101f, "first"), pdf("b.pdf", 1, 102f, "second"), pdf("c.pdf", 1, 103f, "third"), pdf("d.pdf", 1, 104f))
        answer("a.pdf", "wrong")
        waitFor(string(UiR.string.ui_password_wrong))
        answer("a.pdf", "first")
        waitFor(string(UiR.string.ui_password_body, "b.pdf"))
        click(UiR.string.ui_cancel)
        answer("c.pdf", "third")
        waitForNames("a.pdf", "c.pdf", "d.pdf")
        waitFor(string(R.string.merge_left_out_locked, "b.pdf"))

        click(R.string.merge_action)
        composeRule.waitUntil(TIMEOUT_MS) { files.merged == TARGET }
        assertThat(merged().first).containsExactly(101f, 103f, 104f).inOrder()
    }

    private fun answer(name: String, password: String) {
        waitFor(string(UiR.string.ui_password_body, name))
        composeRule.onNode(hasSetTextAction()).performTextInput(password)
        click(UiR.string.ui_password_open)
    }

    @Test
    fun whatCannotBeReadIsLeftOutAndSaid() {
        show()
        sources[address("notes.txt")] = { ByteArraySource("notes.txt", "Only words".encodeToByteArray()) }
        add(pdf("one.pdf", 1, 101f), address("notes.txt"), pdf("two.pdf", 1, 102f))
        waitForNames("one.pdf", "two.pdf")
        val message = string(R.string.merge_left_out_unreadable, "notes.txt")
        waitFor(message)
        composeRule.onNode(hasContentDescription("Dismiss", substring = true, ignoreCase = true)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(message), TIMEOUT_MS)
        add(address("notes.txt"), address("gone.pdf"))
        waitFor(context.resources.getQuantityString(R.plurals.merge_left_out, 2, 2))
        waitForNames("one.pdf", "two.pdf")
    }

    @Test
    fun aMergeThatIsCancelledLeavesNothing() {
        val reached = CompletableDeferred<Unit>()
        engine.beforeAdding = { title ->
            if (title == "two") {
                reached.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        show()
        add(pdf("one.pdf", 1, 101f), pdf("two.pdf", 1, 102f))
        waitForNames("one.pdf", "two.pdf")
        click(R.string.merge_action)
        waitFor(string(R.string.merge_progress, 2, 2))
        assertThat(reached.isCompleted).isTrue()
        click(UiR.string.ui_cancel)
        composeRule.waitUntil(TIMEOUT_MS) { files.progress == null }
        assertThat(storage.documents).isEmpty()
        assertThat(files.merged).isNull()

        engine.beforeAdding = {}
        click(R.string.merge_action)
        composeRule.waitUntil(TIMEOUT_MS) { files.merged == TARGET }
        assertThat(merged().first).containsExactly(101f, 102f).inOrder()
    }

    @Test
    fun aMergeThatFailsLeavesNothingAndSaysWhy() {
        show()
        add(pdf("one.pdf", 1, 101f), pdf("two.pdf", 1, 102f))
        waitForNames("one.pdf", "two.pdf")
        storage.failWrites = true
        click(R.string.merge_action)
        waitFor(string(R.string.merge_not_written))
        assertThat(storage.documents).isEmpty()
        storage.failWrites = false
        composeRule.runOnIdle { files.told() }

        engine.beforeAdding = { engine.simulateEngineDeath() }
        click(R.string.merge_action)
        waitFor(string(R.string.merge_failed))
        engine.beforeAdding = {}
        composeRule.runOnIdle { files.told() }

        // The second can be read no more; what the file chosen held stays.
        val _ = sources.remove(address("two.pdf"))
        composeRule.runOnIdle {
            files.choosing()
            storage.documents[TARGET] = byteArrayOf(1, 2)
            files.merge(TARGET)
        }
        waitFor(string(R.string.merge_unreadable, "two.pdf"))
        assertThat(storage.documents.getValue(TARGET)).isEqualTo(byteArrayOf(1, 2))
        assertThat(files.files).hasSize(2)
    }

    @Test
    fun theListAndWhatWasChosenSurviveAndroidStoppingTheApp() {
        add(pdf("one.pdf", 1, 101f, "secret"), pdf("two.pdf", 1, 102f))
        composeRule.waitUntil(TIMEOUT_MS) { files.question != null }
        composeRule.runOnIdle { files.choosing() }
        // Passwords are nowhere in what Android keeps.
        assertThat(saved.keys().associateWith { saved.get<Any>(it) })
            .containsExactly("files", listOf(address("one.pdf"), address("two.pdf")), "chosen", 2)
        composeRule.runOnIdle { scopes.last().cancel() }
        files = newList()
        show()
        // The picker's answer comes before the files were looked at again.
        storage.documents[TARGET] = ByteArray(0)
        composeRule.runOnIdle { files.merge(TARGET) }
        answer("one.pdf", "secret")
        composeRule.waitUntil(TIMEOUT_MS) { files.merged == TARGET }
        assertThat(merged().first).containsExactly(101f, 102f).inOrder()
    }

    @Test
    fun aListThatLostAFileIsNotMerged() {
        add(pdf("one.pdf", 1, 101f), pdf("two.pdf", 1, 102f), pdf("three.pdf", 1, 103f))
        waitForNames("one.pdf", "two.pdf", "three.pdf")
        composeRule.runOnIdle {
            files.choosing()
            scopes.last().cancel()
        }
        val _ = sources.remove(address("two.pdf"))
        files = newList()
        show()
        storage.documents[TARGET] = ByteArray(0)
        composeRule.runOnIdle { files.merge(TARGET) }
        val said = string(R.string.merge_left_out_unreadable, "two.pdf") + " " + string(R.string.merge_files_lost)
        waitFor(said)
        assertThat(storage.documents).isEmpty()
        waitForNames("one.pdf", "three.pdf")
    }

    @Test
    fun picturesBecomeAPageEachLaidOutAsAsked() {
        kind = OutputKind.Pictures
        files = newList()
        show()
        composeRule.onNodeWithText(string(R.string.pictures_choose)).assertIsEnabled()
        add(address("a.jpg"), pdf("one.pdf", 1, 101f), address("b.jpg"))
        // A PDF is no picture.
        waitForNames("a.jpg", "b.jpg")
        waitFor(string(R.string.merge_left_out_unreadable, "one.pdf"))
        waitFor(context.resources.getQuantityString(R.plurals.pictures_count, 2, 2))

        click(R.string.pictures_pages)
        click(R.string.pictures_size_letter)
        click(R.string.pictures_portrait)
        composeRule.onNodeWithText(string(R.string.pictures_margin_large)).performScrollTo().performClick()
        click(R.string.pictures_done)
        val (size, portrait) = string(R.string.pictures_size_letter) to string(R.string.pictures_portrait)
        waitFor(string(R.string.pictures_layout_turned, size, portrait, string(R.string.pictures_with_large_margin)))
        click(R.string.pictures_action)
        composeRule.waitUntil(TIMEOUT_MS) { files.merged == TARGET }
        val (widths, outline) = merged()
        assertThat(widths).containsExactly(612f, 612f).inOrder()
        assertThat(outline).isEmpty()
        // The pages are laid out the same once Android stopped the app.
        composeRule.runOnIdle { scopes.last().cancel() }
        assertThat(newList().layout).isEqualTo(files.layout)
    }

    @Test
    fun onePictureIsEnoughAndOneThatIsGoneIsNamed() {
        kind = OutputKind.Pictures
        files = newList()
        show()
        add(address("a.jpg"), address("b.jpg"))
        waitForNames("a.jpg", "b.jpg")
        pictures.broken += address("b.jpg")
        click(R.string.pictures_action)
        waitFor(string(R.string.merge_unreadable, "b.jpg"))
        assertThat(storage.documents).isEmpty()
        composeRule.onNodeWithContentDescription(string(R.string.merge_remove, "b.jpg")).performClick()
        waitForNames("a.jpg")
        click(R.string.pictures_action)
        composeRule.waitUntil(TIMEOUT_MS) { files.merged == TARGET }
        assertThat(merged().first).hasSize(1)
    }

    @Test
    fun makingPagesOfPicturesStopsWhenAsked() {
        kind = OutputKind.Pictures
        files = newList()
        val hold = CountDownLatch(1)
        pictures.beforeWriting = { done -> if (done == 1) hold.await() }
        show()
        add(address("a.jpg"), address("b.jpg"), address("c.jpg"))
        waitForNames("a.jpg", "b.jpg", "c.jpg")
        click(R.string.pictures_action)
        waitFor(string(R.string.merge_progress, 1, 3))
        click(UiR.string.ui_cancel)
        hold.countDown()
        composeRule.waitUntil(TIMEOUT_MS) { files.progress == null }
        assertThat(storage.documents).isEmpty()
        assertThat(files.merged).isNull()
    }

    private companion object {
        const val TARGET = "content://test/new/Merged.pdf"
        const val TIMEOUT_MS = 10_000L
        const val STEPS = 12

        /** Longer than a message stays. */
        const val MESSAGE_MS = 30_000L
    }
}
