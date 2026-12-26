// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.WholeFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException

/** A file on the list, with an [id] of its own as the same one may be there twice. [name] and [content] are null until read. */
internal data class MergeFile(val id: Int, val uri: String, val name: String? = null, val content: MergeContent? = null)

/** The PDF [name] asks for its password, after [attempt] wrong ones; [answer] takes it, or null to leave the file out. */
internal data class PasswordQuestion(val name: String, val attempt: Int, val checking: Boolean = false, val answer: (String?) -> Unit)

/** The file [name] was taken off the list, as it cannot be read or, if it [isLocked], opened without its password. */
internal data class LeftOut(val name: String, val isLocked: Boolean)

/** How far merging is: [done] files of [total]. */
internal data class MergeProgress(val done: Int, val total: Int)

/** Why no document came of the files. */
internal sealed interface MergeProblem {
    /** The file [name] cannot be read any more. */
    data class Unreadable(val name: String) : MergeProblem

    /** The new document cannot be written where it was to go, or there is no room for it. */
    data object NotWritten : MergeProblem

    /** The list is not the one the reader had merged, as files on it could not be read again. */
    data object FilesLost : MergeProblem

    /** The engine stopped, or could not put the files together. */
    data object Failed : MergeProblem

    /** The device has no app to pick files with. */
    data object NoPicker : MergeProblem
}

/** The list changed since the reader chose where to merge it to. */
private class FilesLostException : IOException("The files to merge are not the ones chosen")

/**
 * The files the reader puts into one new document, in order (docs/adr/0070-merging.md). They are looked at one after another as
 * they come, asking for passwords, which are kept in memory only; those that cannot be read are [leftOut]. Works in [scope]
 * with [tools], makes what [kind] says, and keeps the addresses of the files in [saved], for when Android stops the app behind its pickers.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class FilesToMerge(
    private val tools: FileTools,
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    val kind: OutputKind,
) {
    var files: List<MergeFile> by mutableStateOf(emptyList())
        private set

    /** What the reader is asked now. */
    var question: PasswordQuestion? by mutableStateOf(null)
        private set

    /** The files taken off the list since the reader was last [told]. */
    var leftOut: List<LeftOut> by mutableStateOf(emptyList())
        private set

    /** The file the reader took off last, and where it was, while that can be undone. */
    var removed: IndexedValue<MergeFile>? by mutableStateOf(null)
        private set

    /** Null while nothing is merged. */
    var progress: MergeProgress? by mutableStateOf(null)
        private set

    /** Why the last merge failed, until the reader is [told]. */
    var problem: MergeProblem? by mutableStateOf(null)
        private set

    /** Where the files were merged into. */
    var merged: String? by mutableStateOf(null)
        private set

    /** Whether there is something to merge, all of it known. */
    val isReady: Boolean get() = files.size >= kind.least && files.all { it.content != null } && progress == null

    /** What the pages of pictures are like, where those are all there is. */
    var layout: PictureLayout
        get() = chosenLayout
        set(value) {
            chosenLayout = value
            saved[LAYOUT] = value.toString()
        }
    private var chosenLayout by mutableStateOf(saved.get<String>(LAYOUT)?.let(PictureLayout::of) ?: PictureLayout.local())

    val thumbnails = Thumbnails(tools.pictures, tools.work)

    private val writer = MergeWriter(tools)
    private val whole = WholeFiles(tools.files, tools.folders)
    private val passwords = HashMap<Int, DocumentPassword>()
    private var nextId = 0
    private var looking: Job? = null
    private var merging: Job? = null

    init {
        saved.get<ArrayList<String>>(FILES)?.let(::add)
    }

    /** Puts the files at [uris] at the end. */
    fun add(uris: List<String>) {
        show(files + uris.map { MergeFile(nextId++, it) })
        if (looking?.isActive != true) looking = scope.launch { lookAtAll() }
    }

    /** Moves the file [id] so that it is the one at [to]. */
    fun move(id: Int, to: Int) {
        val file = files.firstOrNull { it.id == id } ?: return
        show(files.minus(file).toMutableList().apply { add(to.coerceIn(0, size), file) })
    }

    /** Takes the file [id] off the list, until the reader is told of that ([toldRemoved]). */
    fun remove(id: Int) {
        val index = files.indexOfFirst { it.id == id }
        if (index < 0) return
        removed = IndexedValue(index, files[index])
        show(files.filterNot { it.id == id })
    }

    /** The reader knows of the file [removed], and wants it back if [undo] says so. */
    fun toldRemoved(undo: Boolean) {
        val (index, file) = removed ?: return
        removed = null
        if (!undo) return
        show(files.toMutableList().apply { add(index.coerceAtMost(size), file) })
        // It may have been taken off before it was looked at.
        if (looking?.isActive != true) looking = scope.launch { lookAtAll() }
    }

    /** The reader is about to say where the files on the list are merged into. */
    fun choosing() {
        // The list can only lose files until then, and what is saved must stay small.
        saved[CHOSEN] = files.size
    }

    /** Merges the files into [target], which the reader just made, or chose to have written over. */
    fun merge(target: String) {
        if (progress != null) return
        problem = null
        progress = MergeProgress(0, files.size)
        merging = scope.launch {
            try {
                whole.fill(target) { made ->
                    // They are looked at again if Android stopped the app behind its picker.
                    looking?.join()
                    if (files.size != saved.get<Int>(CHOSEN)) throw FilesLostException()
                    val parts = files.map { it.toPart(passwords[it.id]) }
                    val onPart = { done: Int -> progress = MergeProgress(done, parts.size) }
                    if (kind == OutputKind.Pictures) {
                        writer.writePictures(parts, layout::pageFor, made, onPart)
                    } else {
                        writer.write(parts, made, onPart)
                    }
                }
                merged = target
            } catch (e: UnreadableFileException) {
                problem = MergeProblem.Unreadable(e.name)
            } catch (expected: FilesLostException) {
                problem = MergeProblem.FilesLost
            } catch (expected: IOException) {
                problem = MergeProblem.NotWritten
            } catch (expected: SecurityException) {
                problem = MergeProblem.NotWritten
            } catch (expected: EngineException) {
                problem = MergeProblem.Failed
            } finally {
                // Also once the reader stopped it.
                progress = null
            }
        }
    }

    /** Stops merging; nothing of it stays. */
    fun stop() {
        merging?.cancel()
    }

    /** There was nothing to pick files with. */
    fun noPicker() {
        problem = MergeProblem.NoPicker
    }

    /** The reader knows of the [problem] and of what was [leftOut]. */
    fun told() {
        problem = null
        leftOut = emptyList()
    }

    private fun show(changed: List<MergeFile>) {
        files = changed
        saved[FILES] = ArrayList(changed.map { it.uri })
    }

    private fun change(id: Int, change: (MergeFile) -> MergeFile) {
        files = files.map { if (it.id == id) change(it) else it }
        removed?.let { if (it.value.id == id) removed = it.copy(value = change(it.value)) }
    }

    /** Names the files first, which is quick, then looks into them. */
    private suspend fun lookAtAll() {
        while (true) {
            val nameless = files.firstOrNull { it.name == null }
            if (nameless != null) {
                val name = tools.files.shownName(nameless.uri)
                change(nameless.id) { it.copy(name = name) }
                continue
            }
            val file = files.firstOrNull { it.content == null } ?: return
            lookAt(file)
        }
    }

    private suspend fun lookAt(file: MergeFile) {
        val name = file.name.orEmpty()
        var isLocked = false
        val found = try {
            writer.look(file.uri.toUri(), onlyPictures = kind == OutputKind.Pictures) { attempt -> ask(name, attempt) }
                .also { isLocked = it == null }
        } catch (expected: IOException) {
            null
        } catch (expected: SecurityException) {
            null
        } catch (expected: EngineException) {
            // Also when the engine stopped: the file may be why.
            null
        } finally {
            question = null
        }
        if (found == null) {
            // One the reader took off meanwhile is no news.
            if (files.any { it.id == file.id }) leftOut = leftOut + LeftOut(name, isLocked)
            if (removed?.value?.id == file.id) removed = null
            show(files.filterNot { it.id == file.id })
        } else {
            found.second?.let { passwords[file.id] = it }
            change(file.id) { it.copy(content = found.first) }
        }
    }

    private suspend fun ask(name: String, attempt: Int): DocumentPassword? {
        val answer = CompletableDeferred<String?>()
        question = PasswordQuestion(name, attempt) { password ->
            question = question?.copy(checking = true)
            val _ = answer.complete(password)
        }
        return answer.await()?.let(::DocumentPassword)
    }

    private companion object {
        const val FILES = "files"
        const val CHOSEN = "chosen"
        const val LAYOUT = "layout"
    }
}

/** This one, all of which is known, to be merged, with its [password] if it has one. */
private fun MergeFile.toPart(password: DocumentPassword?) = MergePart(uri, name.orEmpty(), checkNotNull(content), password)

/** What to call the file at [uri], whatever its provider says of it. */
private suspend fun DocumentFiles.shownName(uri: String): String {
    val name = try {
        nameOf(uri)
    } catch (expected: IOException) {
        null
    } catch (expected: SecurityException) {
        null
    }
    return name ?: uri.toUri().lastPathSegment ?: uri
}
