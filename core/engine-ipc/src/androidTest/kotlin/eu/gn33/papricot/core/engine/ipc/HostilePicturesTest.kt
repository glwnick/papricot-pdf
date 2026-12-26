// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Pictures, fonts and forms that say wrong things of themselves, compressed in the isolated engine (docs/adr/0076-compressing.md):
 * it must live, take no longer than a reader waits, and write a document that opens, with what it cannot read left as it was.
 */
@RunWith(AndroidJUnit4::class)
class HostilePicturesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = RemoteDocumentEngine(context)
    private val files = List(3) { File(context.cacheDir, "hostile-$it.pdf") }

    @After
    fun release() {
        engine.close()
        files.forEach { val _ = it.delete() }
    }

    private suspend fun <T> opened(file: File, block: suspend (DocumentSession) -> T): T {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            engine.openOrFail(source).use { block(it) }
        }
    }

    private fun writable(file: File): FileDescriptorFile {
        val access = RandomAccessFile(file, "rw")
        access.setLength(0)
        return FileDescriptorFile(file.name, access.fd, access)
    }

    /** Compresses a document whose page shows [shown], objects from number 5 on, as the names X5, X6 and so on. */
    private fun compress(what: String, vararg shown: String) = runBlocking<Unit> {
        val (original, work, result) = files
        val numbers = shown.indices.map { it + FIRST }
        val names = numbers.joinToString(" ") { "/X$it $it 0 R" }
        val content = numbers.joinToString("\n") { "q 100 0 0 100 50 50 cm /X$it Do Q" }
        original.writeBytes(
            TestPdf.of(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /XObject << $names >> >> >>",
                    stream("", content),
                ) + shown,
            ),
        )
        withTimeout(LONGEST_MS) {
            for (level in CompressionLevel.entries) {
                opened(original) { session ->
                    writable(work).use { file ->
                        session.startCompressing(file).use { compression ->
                            assertWithMessage("$what, estimated at $level").that(compression.estimate(level)).isGreaterThan(0)
                        }
                    }
                    val size = writable(work).use { file ->
                        session.startCompressing(file).use { compression -> writable(result).use { compression.write(level, it) } }
                    }
                    assertWithMessage("$what at $level").that(size).isEqualTo(result.length())
                }
                val pages = opened(result) { it.info.pageCount }
                assertWithMessage("$what at $level").that(pages).isEqualTo(1)
            }
        }
    }

    private fun stream(entries: String, data: String) = "<< $entries /Length ${data.length} >>\nstream\n$data\nendstream"

    private fun picture(entries: String, data: String = "x".repeat(2000)) = stream("/Type /XObject /Subtype /Image $entries", data)

    private fun gray(width: Any, height: Any, more: String = "") =
        "/Width $width /Height $height /ColorSpace /DeviceGray /BitsPerComponent 8 $more"

    @Test
    fun sizesThatAreWrongLeaveThePictureAsItIs() = compress(
        "sizes",
        picture(gray(Int.MAX_VALUE, Int.MAX_VALUE)),
        picture(gray(Int.MAX_VALUE, 1)),
        picture(gray(1, Int.MAX_VALUE)),
        picture(gray(-5, 10)),
        picture(gray(0, 0)),
        picture(gray(65_535, 65_535)),
        picture(gray(100, 100)),
        picture(gray("(a)", "/b")),
        picture("/ColorSpace /DeviceGray /BitsPerComponent 8"),
    )

    @Test
    fun colorsAndBitsThatMakeNoSenseLeaveThePictureAsItIs() = compress(
        "colors",
        picture("/Width 40 /Height 40 /ColorSpace /DeviceGray /BitsPerComponent 99"),
        picture("/Width 40 /Height 40 /ColorSpace /DeviceGray /BitsPerComponent -8"),
        picture("/Width 40 /Height 40 /ColorSpace /Nothing /BitsPerComponent 8"),
        picture("/Width 40 /Height 40 /ColorSpace [/Indexed 7 0 R 255 (abc)] /BitsPerComponent 8"),
        picture("/Width 40 /Height 40 /ColorSpace [/Indexed [/Indexed /DeviceRGB 1 (abcdef)] 1 (ab)] /BitsPerComponent 8"),
        picture("/Width 40 /Height 40 /ColorSpace [/ICCBased 10 0 R] /BitsPerComponent 8"),
        picture("/Width 40 /Height 40 /ImageMask true /BitsPerComponent 8 /ColorSpace /DeviceRGB"),
        picture("/Width 40 /Height 40 /BitsPerComponent 8"),
    )

    @Test
    fun filtersThatFailLeaveThePictureAsItIs() = compress(
        "filters",
        picture(gray(40, 40, "/Filter /DCTDecode")),
        picture(gray(40, 40, "/Filter /JPXDecode")),
        picture(gray(40, 40, "/Filter /JBIG2Decode")),
        picture(gray(40, 40, "/Filter /FlateDecode")),
        picture(gray(40, 40, "/Filter [/ASCIIHexDecode /DCTDecode]")),
        picture(gray(40, 40, "/Filter [/DCTDecode /FlateDecode]")),
        picture(gray(40, 40, "/Filter [${"/ASCII85Decode ".repeat(200)}]")),
        picture(gray(40, 40, "/Filter /FlateDecode /DecodeParms << /Predictor 15 /Columns ${Int.MAX_VALUE} /Colors 32 >>")),
        picture(gray(40, 40, "/Filter /CCITTFaxDecode /DecodeParms << /K 0 /Columns ${Int.MAX_VALUE} /Rows ${Int.MAX_VALUE} >>")),
        picture(gray(40, 40, "/Filter 5")),
    )

    /** The picture with number 5 masks itself, 6 and 7 each other. */
    @Test
    fun masksInCirclesEnd() = compress(
        "masks",
        picture(gray(40, 50, "/SMask 5 0 R")),
        picture(gray(40, 50, "/SMask 7 0 R")),
        picture(gray(40, 50, "/SMask 6 0 R /Mask 6 0 R")),
        picture(gray(40, 50, "/Mask [0 0 0 0 0 0 0]")),
        picture(gray(40, 50, "/SMask << /Width 3 >>")),
    )

    /** Each form shows the next one ten times, and the last the first: a billion pages if all were gone through. */
    @Test
    fun formsWithinFormsEnd() {
        val count = 10
        val forms = List(count) { index ->
            val next = FIRST + (index + 1) % count
            val content = "q 1.1 0 0 1.1 0 0 cm /N Do Q\n".repeat(count)
            stream("/Type /XObject /Subtype /Form /BBox [0 0 200 200] /Resources << /XObject << /N $next 0 R /P 15 0 R >> >>", content)
        }
        compress("forms", *forms.toTypedArray(), picture(gray(40, 50)))
    }

    private companion object {
        /** The number of the first object shown. */
        const val FIRST = 5
        const val LONGEST_MS = 30_000L
    }
}
