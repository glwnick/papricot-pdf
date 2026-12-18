// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document another app shares as a link into Android 9's media store (`content://media/external/file/ID`, as file
 * managers of that time do) shows its file name, though the media store knows no display name for a file that is not
 * music, a picture or a video (docs/adr/0019-more-ways-in.md).
 */
@RunWith(AndroidJUnit4::class)
class MediaStoreNameTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        // From Android 10 the media store names every file; there the shell's grant for such a link is refused at times.
        assumeTrue("Android 9's media store only", Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        app.clear()
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun cleanUp() {
        if (!::file.isInitialized) return
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aMediaStoreLinkShowsTheFileNameInTheViewerAndTheRecentDocuments() {
        val link = "content://media/external/file/${mediaStoreId()}"
        val started = app.shell(
            "am start -W -a android.intent.action.VIEW -d $link -t application/pdf --grant-read-uri-permission -n $ACTIVITY"
        )
        check("Error" !in started) { "The app did not start: $started" }

        app.find(By.text(file.name))
        // Back returns to the app that sent the link; the recent documents are at the app's home.
        app.device.pressBack()
        app.start()
        app.find(By.text(file.name))
    }

    /** The file's row in the media store, once the media scanner added it. */
    private fun mediaStoreId(): Long {
        val deadline = System.currentTimeMillis() + SCAN_TIMEOUT_MS
        while (true) {
            // The shell runs no shell here: the quotes reach the query as they are, which SQL wants.
            val rows = app.shell(
                "content query --uri content://media/external/file --projection _id --where _data='$SHARED_DOWNLOADS/${file.name}'",
            )
            Regex("_id=(\\d+)").find(rows)?.let { return it.groupValues[1].toLong() }
            check(System.currentTimeMillis() < deadline) { "The media scanner did not add ${file.name}: $rows" }
            Thread.sleep(POLL_MS)
        }
    }

    private companion object {
        const val ACTIVITY = "eu.gn33.papricot/.MainActivity"
        const val SHARED_DOWNLOADS = "/storage/emulated/0/Download"
        const val SCAN_TIMEOUT_MS = 10_000L
        const val POLL_MS = 200L
    }
}
