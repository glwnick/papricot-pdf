// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.TextFormat
import java.io.File
import java.io.RandomAccessFile

/** What the tests that go through the forms of the corpus share: the files, values to fill in, and results for the host. */
internal object CorpusForms {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private const val CORPUS_DIR = "/data/local/tmp/papricot-corpus"
    private const val NUMBERS = 90
    private val DATES = mapOf(
        "m/d/yy" to "3/15/80",
        "m/d/yyyy" to "3/15/1980",
        "mm/dd/yyyy" to "03/15/1980",
        "dd/mm/yyyy" to "15/03/1980",
        "yyyy-mm-dd" to "1980-03-15",
    )

    /** Every PDF of the corpus, by its path in it. */
    fun files(): Map<String, File> {
        val root = File(CORPUS_DIR)
        val files = root.walkTopDown().filter { it.extension == "pdf" }.sorted().associateBy { it.relativeTo(root).path }
        assertWithMessage("The corpus is on the device: run tools/corpus/push.sh").that(files).isNotEmpty()
        return files
    }

    /** An empty folder [name] for a test's results, which [handToHost] passes on. */
    fun results(name: String): File {
        val folder = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), name)
        folder.deleteRecursively()
        check(folder.mkdirs()) { "No folder for the results" }
        return folder
    }

    /** Leaves the results in [folder] at [path], where `adb` finds them once the test app is gone. */
    fun handToHost(folder: File, path: String) {
        for (command in listOf("rm -rf $path", "cp -r ${folder.absolutePath} $path")) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
                // Reading the output to its end waits for the command to finish.
                val _ = it.readBytes()
            }
        }
        folder.deleteRecursively()
    }

    /** Runs [block] on [file] if it is a form that opens without a password; returns whether it is. */
    suspend fun withForm(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit): Boolean {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            val opened = engine.open(source) as? OpenResult.Opened ?: return@use false
            opened.session.use { session ->
                (session.info.fillableWidgetCount > 0).also { if (it) block(session) }
            }
        }
    }

    /** Saves [session] into [file], as the app saves. */
    suspend fun save(session: DocumentSession, file: File) {
        check(file.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $file" }
        val access = RandomAccessFile(file, "rw")
        val _ = session.save(FileDescriptorFile(file.name, access.fd, access))
    }

    /**
     * What fills [widget], the [count]th on [page] or before it, with something else than it has, that suits it; null for a
     * button that is on already, or a choice of nothing.
     */
    fun editOf(page: PageIndex, widget: FormWidget, count: Int): DocumentEdit.FieldEdit? = when (widget.kind) {
        FieldKind.Text -> textOf(count, widget).let { text ->
            DocumentEdit.FillField(page, widget.id, if (widget.maxLength > 0) text.take(widget.maxLength) else text)
        }
        FieldKind.ComboBox ->
            widget.options.lastOrNull { it.value.isNotBlank() && it.value != widget.value }
                ?.let { DocumentEdit.FillField(page, widget.id, it.value) }
        FieldKind.ListBox ->
            widget.options.map { it.value }.filter { it.isNotBlank() && it !in widget.chosen }.distinct()
                .take(if (widget.flags.multiSelect) 2 else 1).takeIf { it.isNotEmpty() }
                ?.let { DocumentEdit.ChooseOptions(page, widget.id, it) }
        else -> if (widget.isOn) null else DocumentEdit.ToggleField(page, widget.id)
    }

    private fun textOf(count: Int, widget: FormWidget): String = when (widget.format) {
        TextFormat.Number -> "${count % NUMBERS + 1}"
        TextFormat.Date -> DATES[widget.datePattern] ?: "3/15/1980"
        TextFormat.Special -> "202-555-0142"
        TextFormat.Time -> "10:30"
        TextFormat.None -> if (widget.maxLength > 0) "${NUMBERS + count % NUMBERS}" else "Ana ${count % NUMBERS}"
    }
}
