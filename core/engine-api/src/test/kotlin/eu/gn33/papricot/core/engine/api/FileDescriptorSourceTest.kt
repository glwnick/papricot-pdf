// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FileDescriptorSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun source(content: ByteArray): FileDescriptorSource {
        val file = folder.newFile("doc.pdf").apply { writeBytes(content) }
        val handle = RandomAccessFile(file, "r")
        return FileDescriptorSource(file.name, handle.fd, handle)
    }

    @Test
    fun readsPositionallyAndSignalsTheEnd() {
        source("0123456789".encodeToByteArray()).use { source ->
            val buffer = ByteArray(8)
            assertThat(source.size).isEqualTo(10)
            assertThat(source.read(position = 6, buffer = buffer, offset = 2, length = 3)).isEqualTo(3)
            assertThat(buffer.copyOfRange(2, 5).decodeToString()).isEqualTo("678")
            assertThat(source.read(position = 8, buffer = buffer, offset = 0, length = 8)).isEqualTo(2)
            assertThat(source.read(position = 10, buffer = buffer, offset = 0, length = 8)).isEqualTo(-1)
        }
    }

    @Test
    fun concurrentReadsDoNotDisturbEachOther() {
        val content = ByteArray(64 * 1024) { (it % 251).toByte() }
        source(content).use { source ->
            val pool = Executors.newFixedThreadPool(8)
            val results = (0 until 64).map { task ->
                pool.submit<Boolean> {
                    val position = (task * 997L) % (content.size - 512)
                    val buffer = ByteArray(512)
                    var read = 0
                    while (read < buffer.size) read += source.read(position + read, buffer, read, buffer.size - read)
                    buffer.contentEquals(content.copyOfRange(position.toInt(), position.toInt() + 512))
                }
            }
            assertThat(results.map { it.get(10, TimeUnit.SECONDS) }).doesNotContain(false)
            pool.shutdown()
        }
    }

    @Test
    fun closeClosesTheOwner() {
        val file = folder.newFile("owned.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val handle = RandomAccessFile(file, "r")
        FileDescriptorSource(file.name, handle.fd, handle).close()
        assertThat(handle.fd.valid()).isFalse()
    }
}
