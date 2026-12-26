// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * Copies objects of [source] into [sink], each once, from a queue rather than by following them, as files may chain thousands
 * (docs/adr/0067-copying-pages-between-documents.md). What belongs to a page is copied only where [place] says it goes: a
 * reference to any other page, annotation, field, tag or thread becomes none. With [onlyUsed], content that is drawn takes
 * along no more of its resources than it names. Used under the lock of both documents; [stop] ends it early.
 */
internal class ForeignObjects(
    private val source: PDFDocument,
    private val sink: ObjectSink,
    private val onlyUsed: Boolean,
    private val stop: () -> Boolean,
) {
    /** Where the objects of [source] are in [sink], by number; 0 for one that stays behind. */
    private val places = HashMap<Int, Int>()
    private val waiting = ArrayDeque<Int>()
    private val count = source.countObjects()
    private val usedResources = UsedResources()

    /** The layers copied so far: where the object with each number is now. */
    val layers: Map<Int, Int> field = LinkedHashMap()

    /** Has references to the object [number] lead to [place] from now on. */
    fun place(number: Int, place: Int) {
        places[number] = place
    }

    /** Where the object [reference] refers to is, or will be once [finish] is called; 0 if it stays behind. */
    fun placeOf(reference: PDFObject): Int = places.getOrPut(reference.asIndirect()) {
        val number = reference.asIndirect()
        if (number !in 1 until count || reference.leadsNowhere() || isOutside(reference)) return@getOrPut 0
        waiting += number
        sink.reserve().also { place ->
            if (reference.isDictionary && reference.get(TYPE).using { it.isNamed("OCG") }) layers[number] = place
        }
    }

    /** Whether [value] is a page or belongs to one, which only the copying of that page takes along. */
    private fun isOutside(value: PDFObject): Boolean {
        if (!value.isDictionary || value.isStream) return false
        if (value.get(TYPE).using { FormValues.nameOf(it) } in OUTSIDE) return true
        if (value.has("Subtype") && value.has("Rect")) return true
        return value.has("FT") || value.has("T") && value.has("Kids")
    }

    private fun PDFObject.has(key: String) = get(key).using { !it.isNull }

    /** Copies everything the values copied so far refer to. */
    fun finish() {
        while (true) {
            val number = waiting.removeFirstOrNull() ?: return
            check(!stop()) { "Stopped" }
            source.newIndirect(number, 0).using { write(it, places.getValue(number)) }
        }
    }

    /** A copy of the stream [reference] refers to that nothing else does; returns its number. */
    fun ownCopyOf(reference: PDFObject): Int = sink.reserve().also { write(reference, it) }

    private fun write(original: PDFObject, place: Int) = when {
        original.isStream -> writeStream(original, place)
        original.isDictionary -> dictionaryOf(original).using { sink.write(place, it) }
        original.isArray -> arrayOf(original, 0).using { sink.write(place, it) }
        else -> original.resolve().using { sink.write(place, it) }
    }

    private fun writeStream(original: PDFObject, place: Int) {
        val isDrawn = original.get("Subtype").using { it.isNamed("Form") } || original.get("PatternType").using { it.isNumber }
        val isPruned = onlyUsed && isDrawn
        dictionaryOf(original, without = if (isPruned) setOf("Length", RESOURCES) else setOf("Length")).using { dictionary ->
            if (isPruned) original.get(RESOURCES).using { if (!it.isNull) putResources(dictionary, it, listOf(original)) }
            val bytes = original.readRawStreamBuffer()
            try {
                sink.write(place, dictionary, bytes)
            } finally {
                bytes.destroy()
            }
        }
    }

    /** Puts [resources] in [dictionary], for content made of [streams]: all of them, or only those it uses. */
    fun putResources(dictionary: PDFObject, resources: PDFObject, streams: List<PDFObject>) {
        if (!onlyUsed || !resources.isDictionary) return withCopyOf(resources) { dictionary.put(RESOURCES, it) }
        val used = usedResources.namesFor(streams, resources) ?: return withCopyOf(resources) { dictionary.put(RESOURCES, it) }
        sink.values.newDictionary().using { left ->
            resources.forEachEntry { category, items ->
                val isListed = items.isDictionary && FormValues.nameOf(category) in UsedResources.CATEGORIES
                if (isListed) itemsOf(items, used).using { left.put(category, it) } else withCopyOf(items) { left.put(category, it) }
            }
            dictionary.put(RESOURCES, left)
        }
    }

    private fun itemsOf(items: PDFObject, used: Set<String>): PDFObject = sink.values.newDictionary().also { left ->
        items.forEachEntry { key, item ->
            val name = FormValues.nameOf(key)
            if (name in used || name in UsedResources.ALWAYS) withCopyOf(item) { left.put(key, it) }
        }
    }

    /** Runs [block] with [value] as it is in [sink]: a reference leads to where that object goes, and is null if it stays behind. */
    inline fun <T> withCopyOf(value: PDFObject, block: (PDFObject) -> T): T {
        val copy = copyOf(value) ?: return block(value)
        return copy.using(block)
    }

    /** What [withCopyOf] runs with, for the caller to let go; null where the value itself will do. */
    fun copyOf(value: PDFObject, depth: Int = 0): PDFObject? {
        check(depth < MAX_DEPTH) { "Values nested too deep" }
        return when {
            value.isIndirect -> placeOf(value).let { if (it == 0) sink.values.newNull() else sink.values.newIndirect(it, 0) }
            value.isDictionary -> dictionaryOf(value, emptySet(), depth)
            value.isArray -> arrayOf(value, depth)
            else -> null
        }
    }

    private fun arrayOf(array: PDFObject, depth: Int): PDFObject = sink.values.newArray().also { copy ->
        for (index in 0 until array.size()) {
            array.get(index).using { item ->
                val own = copyOf(item, depth + 1)
                if (own == null) copy.append(item) else own.using(copy::append)
            }
        }
    }

    /** A copy of the entries of [dictionary], itself or the one it refers to, but for those [without] and what ties them to tags. */
    fun dictionaryOf(dictionary: PDFObject, without: Set<String> = emptySet(), depth: Int = 0): PDFObject =
        sink.values.newDictionary().also { copy ->
            dictionary.forEachEntry { key, item ->
                val name = FormValues.nameOf(key)
                if (name in without || name in TIED) return@forEachEntry
                val own = copyOf(item, depth + 1)
                if (own == null) copy.put(key, item) else own.using { if (!it.isNull) copy.put(key, it) }
            }
        }

    private companion object {
        const val TYPE = "Type"
        const val RESOURCES = "Resources"

        /** Deeper than anything a document writes in place. */
        const val MAX_DEPTH = 64

        val TIED = setOf("StructParent", "StructParents")

        val OUTSIDE = setOf(
            "Page", "Pages", "Template", "Catalog", "Outlines", "StructTreeRoot", "StructElem", "Thread", "Bead", "Annot",
        )
    }
}

/** Whether this reference leads to no object, or to one that cannot be read: the binding's `isNull` never says so of one. */
private fun PDFObject.leadsNowhere() = !(isDictionary || isArray || isNumber || isName || isString || isBoolean)

/**
 * Tells which resources content uses, by the names in it: any "/Name", wherever it is, counts, so what is an image's data or
 * a comment may keep one too many, but nothing that is used is missed. What a drawing names and does not have itself it takes
 * from the page, or in some readers from the drawing around it, so such a name counts everywhere.
 */
internal class UsedResources {
    /** The names in each drawing read so far, by object number. */
    private val read = HashMap<Int, Set<String>>()

    /** The names that drawings use and have no resource for. */
    private val lacking = HashSet<String>()

    /** Whether something drawn could not be read, or goes too deep to follow: what it uses is not known then. */
    private var isUnsure = false

    /** The names [streams], whose resources are [resources], and what they draw may use; null if that cannot be told. */
    fun namesFor(streams: List<PDFObject>, resources: PDFObject): Set<String>? {
        try {
            val names = streams.flatMapTo(HashSet(), ::namesIn)
            if (!isUnsure) follow(Scope(resources, names))
            return if (isUnsure) null else names + lacking
        } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
            // A stream that is damaged half way is drawn as far as it goes; all it may use stays.
            isUnsure = true
            return null
        }
    }

    /** [names] as they are looked up in [resources]. */
    private class Scope(val resources: PDFObject, val names: Set<String>)

    /** Reads what is drawn with the names of [first], and with those of what that draws, until nothing new is found. */
    private fun follow(first: Scope) {
        val scopes = mutableListOf(first)
        try {
            repeat(MAX_ROUNDS) {
                val before = read.size to lacking.size
                // Those found on the way take their turn in the same round.
                var next = 0
                while (next < scopes.size) scopes[next++].let { scope -> readDrawings(scope, scopes) }
                if (read.size to lacking.size == before) return
            }
            isUnsure = true
        } finally {
            scopes.drop(1).forEach { it.resources.destroy() }
        }
    }

    private fun readDrawings(scope: Scope, found: MutableList<Scope>) {
        for (category in listOf("XObject", "Pattern", "Font", "ExtGState")) {
            scope.resources.get(category).using { items ->
                items.forEachEntry { key, item ->
                    val name = FormValues.nameOf(key)
                    if (name !in scope.names && name !in lacking) return@forEachEntry
                    when (category) {
                        "Font" -> readFont(item, found)
                        "ExtGState" -> item.get("SMask").using { mask -> mask.get("G").using { readDrawing(it, found) } }
                        else -> readDrawing(item, found)
                    }
                }
            }
        }
    }

    /** The letters of a font may be drawings, with the resources of the font. */
    private fun readFont(font: PDFObject, found: MutableList<Scope>) = font.get("CharProcs").using { letters ->
        if (!letters.isDictionary || font.isIndirect && font.asIndirect() in read) return@using
        val names = HashSet<String>()
        letters.forEachEntry { _, letter -> if (letter.isStream) names += namesIn(letter) }
        if (font.isIndirect) read[font.asIndirect()] = names
        look(font, names, found)
    }

    private fun readDrawing(drawing: PDFObject, found: MutableList<Scope>) {
        if (!drawing.isStream || drawing.get("Subtype").using { it.isNamed("Image") }) return
        if (drawing.isIndirect && drawing.asIndirect() in read) return
        look(drawing, namesIn(drawing), found)
    }

    /** Takes in that [drawing] uses [names]: those it has resources for are looked up there, the others where it is drawn. */
    private fun look(drawing: PDFObject, names: Set<String>, found: MutableList<Scope>) {
        val own = drawing.get("Resources")
        found += Scope(own, names)
        val has = HashSet<String>()
        if (own.isDictionary) {
            own.forEachEntry { _, items -> items.forEachEntry { key, _ -> FormValues.nameOf(key)?.let(has::add) } }
        }
        lacking += names - has
    }

    private fun namesIn(stream: PDFObject): Set<String> {
        if (!stream.isStream) return emptySet()
        if (stream.isIndirect) read[stream.asIndirect()]?.let { return it }
        val names = HashSet<String>()
        val bytes = stream.readStreamBuffer()
        try {
            val chunk = ByteArray(CHUNK_BYTES)
            val scanner = NameScanner(names)
            for (start in 0 until bytes.length step CHUNK_BYTES) {
                scanner.scan(chunk, bytes.readBytesInto(start, chunk, 0, minOf(CHUNK_BYTES, bytes.length - start)))
            }
            scanner.finish()
        } finally {
            bytes.destroy()
        }
        if (stream.isIndirect) read[stream.asIndirect()] = names
        return names
    }

    companion object {
        /** What resources are listed by name in. */
        val CATEGORIES: Set<String> = setOf("ExtGState", "ColorSpace", "Pattern", "Shading", "XObject", "Font", "Properties")

        /** Color spaces that stand in for others without being named. */
        val ALWAYS: Set<String> = setOf("DefaultGray", "DefaultRGB", "DefaultCMYK")

        private const val CHUNK_BYTES = 64 * 1024

        /** How often names found in drawings may lead to more of them, far more than any document needs. */
        private const val MAX_ROUNDS = 32
    }
}

/** Adds every name in the bytes it is given, "/" and what follows up to a space or delimiter, to [names]. */
internal class NameScanner(private val names: MutableSet<String>) {
    private val name = StringBuilder()
    private var isInName = false

    fun scan(bytes: ByteArray, count: Int) {
        for (index in 0 until count) {
            val byte = bytes[index].toInt() and BYTE
            when {
                byte == '/'.code -> {
                    finish()
                    isInName = true
                }
                !isInName -> Unit
                byte <= ' '.code || byte.toChar() in DELIMITERS -> finish()
                // Longer than a name may be: data.
                name.length > MAX_NAME -> drop()
                else -> name.append(byte.toChar())
            }
        }
    }

    fun finish() {
        if (isInName && name.isNotEmpty()) names += decoded()
        drop()
    }

    /** The name, with each "#xx" turned back into its byte, read as UTF-8 as [FormValues.nameOf] does. */
    private fun decoded(): String {
        val bytes = ByteArray(name.length)
        var length = 0
        var index = 0
        while (index < name.length) {
            val escaped = if (name[index] == '#') name.substring(index + 1, minOf(index + ESCAPE, name.length)).hexOrNull() else null
            bytes[length++] = escaped ?: name[index].code.toByte()
            index += if (escaped == null) 1 else ESCAPE
        }
        return String(bytes, 0, length, Charsets.UTF_8)
    }

    private fun String.hexOrNull(): Byte? = if (length == 2 && all { it in HEX }) toInt(radix = 16).toByte() else null

    private fun drop() {
        name.clear()
        isInName = false
    }

    private companion object {
        const val BYTE = 0xFF
        const val DELIMITERS = "()<>[]{}/%"
        const val HEX = "0123456789abcdefABCDEF"

        /** How long "#xx" is. */
        const val ESCAPE = 3

        /** The most bytes of a name (ISO 32000-1, annex C), each written as "#xx". */
        const val MAX_NAME = 3 * 127
    }
}
