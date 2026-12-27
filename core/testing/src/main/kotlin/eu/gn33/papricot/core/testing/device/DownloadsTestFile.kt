// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.device

import android.app.Instrumentation
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assertColorNear
import java.io.File
import java.io.InputStream

/**
 * A copy of a test document (`smoke.pdf` unless told otherwise) in the shared Downloads folder, where the system picker
 * and the Files app list it, the way a user's own downloaded files are. [delete] removes it again. Works from tests
 * inside the app and from tests that drive it from outside (`:e2e`).
 */
class DownloadsTestFile private constructor(private val instrumentation: Instrumentation, source: Source) {
    /** A copy of the test asset [asset]. */
    constructor(instrumentation: Instrumentation, asset: String = SmokeDocument.ASSET) : this(instrumentation, Source.Asset(asset))

    /**
     * A copy of [file], streamed, so it may be larger than memory; on Android 9 the shell copies it, so it must be where
     * the shell can read it, such as the app's external cache.
     */
    constructor(instrumentation: Instrumentation, file: File) : this(instrumentation, Source.Local(file))

    private sealed interface Source {
        val extension: String

        class Asset(val name: String) : Source {
            override val extension get() = name.substringAfterLast('.')
        }

        class Local(val file: File) : Source {
            override val extension get() = file.extension
        }
    }

    val name = "papricot-e2e-${System.currentTimeMillis()}.${source.extension}"
    private val delete: () -> Unit
    private var mediaStoreUri: Uri? = null

    init {
        delete = addToMediaStoreDownloads(source) ?: copyToDownloadsWithShell(source)
    }

    fun delete() = delete.invoke()

    /** How many bytes the file holds now. */
    fun size(): Long {
        val uri = mediaStoreUri ?: return shellOutput("stat -c %s $SHARED_DOWNLOADS/$name").decodeToString().trim().toLong()
        return checkNotNull(instrumentation.targetContext.contentResolver.openFileDescriptor(uri, "r")).use { it.statSize }
    }

    /** The first [count] bytes of the file, or all of it if it is shorter. */
    fun head(count: Int): ByteArray = read("head -c $count") { input -> input.readNBytesCompat(count) }

    /** The last [count] bytes of the file, or all of it if it is shorter. */
    fun tail(count: Int): ByteArray = read("tail -c $count") { input ->
        val skip = (size() - count).coerceAtLeast(0)
        var skipped = 0L
        while (skipped < skip) skipped += input.skip(skip - skipped).also { check(it > 0) { "The file ended early" } }
        input.readBytes()
    }

    /**
     * Reads part of the file through [fromStart] where the app's own resolver reaches it, else with the shell's [command]
     * (given the path), which gives exactly that part: the test must read all a shell command writes, as on Android 9 a
     * pipe closed early takes down the instrumentation (a broken pipe in `UiAutomationConnection`).
     */
    private fun read(command: String, fromStart: (InputStream) -> ByteArray): ByteArray {
        val uri = mediaStoreUri ?: return shellOutput("$command $SHARED_DOWNLOADS/$name")
        return checkNotNull(instrumentation.targetContext.contentResolver.openInputStream(uri)).use(fromStart)
    }

    private fun InputStream.readNBytesCompat(count: Int): ByteArray {
        val result = ByteArray(count)
        var read = 0
        while (read < count) {
            val got = read(result, read, count - read)
            if (got < 0) break
            read += got
        }
        return result.copyOf(read)
    }

    /** What the file holds now, as the app may have written it. */
    fun bytes(): ByteArray {
        val uri = mediaStoreUri
        if (uri != null) {
            return checkNotNull(instrumentation.targetContext.contentResolver.openInputStream(uri)).use { it.readBytes() }
        }
        return shellOutput("cat $SHARED_DOWNLOADS/$name")
    }

    /** Android 10 and later; null before. */
    private fun addToMediaStoreDownloads(source: Source): (() -> Unit)? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = instrumentation.targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, MIME_TYPES.getOrDefault(source.extension, "application/pdf"))
        }
        val uri: Uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        resolver.openOutputStream(uri).use { out ->
            when (source) {
                is Source.Asset -> instrumentation.context.assets.open(source.name).use { it.copyTo(checkNotNull(out)) }
                is Source.Local -> source.file.inputStream().use { it.copyTo(checkNotNull(out), COPY_BUFFER_BYTES) }
            }
        }
        mediaStoreUri = uri
        return { resolver.delete(uri, null, null) }
    }

    /** Android 9 has no MediaStore.Downloads; the shell user may write to the shared Download folder. */
    private fun copyToDownloadsWithShell(source: Source): () -> Unit {
        val staging = (source as? Source.Asset)?.let(::staged)
        val from = staging ?: (source as Source.Local).file
        // The shared storage of the device's primary user, as the shell sees it.
        val target = "$SHARED_DOWNLOADS/$name"
        shell("cp ${from.absolutePath} $target")
        // The media scanner makes the file known to the Downloads provider, which the Files app lists.
        shell("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$target")
        staging?.delete()
        return { shell("rm -f $target") }
    }

    /** A copy of [asset] where the shell can read it, the app's external cache. */
    private fun staged(asset: Source.Asset): File {
        val staging = File(checkNotNull(instrumentation.targetContext.externalCacheDir), name)
        instrumentation.context.assets.open(asset.name).use { input -> staging.outputStream().use { input.copyTo(it) } }
        return staging
    }

    private fun shell(command: String) {
        // Reading the output to its end waits for the command to finish.
        val _ = shellOutput(command)
    }

    private fun shellOutput(command: String): ByteArray =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    companion object {
        private val MIME_TYPES = mapOf("p12" to "application/x-pkcs12", "jpg" to "image/jpeg", "ttf" to "font/ttf")
        private const val WHITE = -0x1
        private const val SHARED_DOWNLOADS = "/storage/emulated/0/Download"
        private const val COPY_BUFFER_BYTES = 1 shl 20

        /**
         * Checks that an image of page 1 of `smoke.pdf` as shown on screen, [width] by [height] pixels read through
         * [argbAt], has the green box and white paper where the document has them.
         */
        fun assertLooksLikeSmokePage(width: Int, height: Int, argbAt: (x: Int, y: Int) -> Int) {
            fun at(x: Float, y: Float): Int =
                argbAt((x / SmokeDocument.PAGE_WIDTH * width).toInt(), (y / SmokeDocument.PAGE_HEIGHT * height).toInt())
            // Center of the green box, and white paper well below it.
            assertColorNear(at(297.5f, 242f), SmokeDocument.GREEN, tolerance = 6, where = "green box")
            assertColorNear(at(297.5f, 600f), WHITE, tolerance = 6, where = "paper")
        }

        /** [assertLooksLikeSmokePage] for the part of a screenshot at [bounds]. */
        fun assertLooksLikeSmokePage(screenshot: Bitmap, bounds: Rect) =
            assertLooksLikeSmokePage(bounds.width(), bounds.height()) { x, y -> screenshot.getPixel(bounds.left + x, bounds.top + y) }
    }
}
