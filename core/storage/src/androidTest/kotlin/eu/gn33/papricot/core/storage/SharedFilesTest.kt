// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Files for other apps (docs/adr/0072-pdf-to-pictures.md): what they are read by, and how long they stay. */
@RunWith(AndroidJUnit4::class)
class SharedFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun clear() {
        File(context.cacheDir, "shared").deleteRecursively()
    }

    @Test
    fun aFileIsReadByItsAddressAndNothingElseIs() = runBlocking<Unit> {
        val shared = ProvidedSharedFiles(context)
        val file = File(shared.newFolder(), "Bericht für 1–3.png").apply { writeText("picture") }
        val address = shared.addressOf(file)
        assertThat(context.contentResolver.openInputStream(address)?.use { it.readBytes().decodeToString() }).isEqualTo("picture")
        assertThat(context.contentResolver.documentName(address)).isEqualTo(file.name)
        assertThat(context.contentResolver.getType(address)).isEqualTo("image/png")
        assertThrows(IllegalArgumentException::class.java) { shared.addressOf(File(context.filesDir, "private")) }
        val outside = Uri.parse("content://${context.packageName}.shared/shared/../../files/private")
        assertThrows(SecurityException::class.java) { context.contentResolver.openInputStream(outside) }
    }

    @Test
    fun whatWasSharedStaysForADay() = runBlocking<Unit> {
        var now = System.currentTimeMillis()
        val shared = ProvidedSharedFiles(context, now = { now })
        val first = shared.newFolder()
        now += 23 * HOUR_MS
        val second = shared.newFolder()
        assertThat(first.exists()).isTrue()
        now += 2 * HOUR_MS
        shared.removeOld()
        assertThat(first.exists()).isFalse()
        // Its own time is the device's, a day from which has gone by as well.
        assertThat(second.exists()).isFalse()
    }

    private companion object {
        const val HOUR_MS = 60 * 60 * 1000L
    }
}
