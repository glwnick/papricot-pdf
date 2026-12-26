// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/**
 * The form that fields copied into [sink] join, which has [existing] (null for none yet): what is copied from several
 * documents gets names and fonts apart from one another's.
 */
internal class ForeignForm(private val sink: ObjectSink, existing: PDFObject?) : AutoCloseable {
    private val names = HashSet<String>()

    /** What tells the fonts of the form from others, by their name in it, and those that [join] is to add. */
    private val fonts = HashMap<String, String?>()
    private val added = LinkedHashMap<String, PDFObject>()

    /** The fields added at the top of the form, by object number. */
    private val fields = mutableListOf<Int>()

    /** Whether a form fields came from asks readers to draw them. */
    var asksForDrawing: Boolean = false

    val isEmpty: Boolean get() = fields.isEmpty()

    init {
        existing?.get(FIELDS)?.using { list ->
            for (index in 0 until if (list.isArray) list.size() else 0) {
                list.get(index).using { field -> field.get("T").using { if (it.isString) names += it.asString().orEmpty() } }
            }
        }
        existing?.get(RESOURCES)?.using { resources ->
            resources.get(FONT).using { list ->
                list.forEachEntry { key, font -> FormValues.nameOf(key)?.let { fonts[it] = identityOf(font) } }
            }
        }
    }

    /** Adds the field that is object [number] at the top; returns the name it goes by, made of [name] if that is taken. */
    fun add(number: Int, name: String): String {
        fields += number
        return (sequenceOf(name) + generateSequence(2) { it + 1 }.map { "$name $it" }).first(names::add)
    }

    /** The name [font], called [name] where it comes from, goes by in this form, which it joins with [copy] of it. */
    fun nameOf(name: String, font: PDFObject, copy: (PDFObject) -> PDFObject): String {
        val candidates = sequenceOf(name) + generateSequence(2) { it + 1 }.map { "${name}_$it" }
        val identity = identityOf(font)
        return candidates.first { candidate ->
            if (candidate in fonts) return@first identity != null && fonts[candidate] == identity
            fonts[candidate] = identity
            added[candidate] = copy(font)
            true
        }
    }

    /** What [font] is, if it is one of those every reader has; null for one that a file brings along. */
    private fun identityOf(font: PDFObject): String? {
        if (!font.get("FontDescriptor").using { it.isNull }) return null
        return listOf("Subtype", "BaseFont", "Encoding").joinToString(" ") { key -> font.get(key).using { it.contentText() } }
    }

    /** Adds the fields, and the fonts they use, to [form], a form's dictionary. */
    fun join(form: PDFObject) {
        form.listAt(FIELDS, sink).using { list -> for (number in fields) sink.reference(number, list::append) }
        if (added.isEmpty()) return
        form.dictionaryAt(RESOURCES, sink).using { resources ->
            resources.dictionaryAt(FONT, sink).using { list ->
                for ((name, font) in added) sink.values.newName(name).using { list.put(it, font) }
            }
        }
    }

    override fun close() = added.values.forEach { it.destroy() }

    private companion object {
        const val FIELDS = "Fields"
        const val RESOURCES = "DR"
        const val FONT = "Font"
    }
}

/** The list this dictionary has at [key], put there empty if there is none; the caller lets it go. */
internal fun PDFObject.listAt(key: String, sink: ObjectSink): PDFObject {
    if (!get(key).using { it.isArray }) sink.values.newArray().using { put(key, it) }
    return get(key)
}

/** The dictionary this one has at [key], put there empty if there is none; the caller lets it go. */
internal fun PDFObject.dictionaryAt(key: String, sink: ObjectSink): PDFObject {
    if (!get(key).using { it.isDictionary }) sink.values.newDictionary().using { put(key, it) }
    return get(key)
}

/**
 * Copies the fields of the widgets copied from [source] into [form] (docs/adr/0067-copying-pages-between-documents.md): each
 * field with those above it, once for all its widgets, and only the widgets copied. Used under the lock of both documents.
 */
internal class ForeignFields(
    private val source: PDFDocument,
    private val sink: ObjectSink,
    private val objects: ForeignObjects,
    private val form: ForeignForm,
) : AutoCloseable {
    /** A field above widgets or other fields, written once all of those are known. */
    private class Node(val place: Int, val copy: PDFObject) {
        val kids = mutableListOf<Int>()

        /** The states its widgets are in; null once anything else is below it. */
        var states: MutableSet<String>? = HashSet()
    }

    private val nodes = LinkedHashMap<Int, Node>()
    private val defaults = source.withForm { _, form -> form.takeIf { it.isDictionary }?.resolve() }

    /** The field above each widget that does not say it, by object number; gone through only if one does not. */
    private val listed: Map<Int, Int> by lazy(LazyThreadSafetyMode.NONE, ::readKids)

    /** Ties [copy], of [original] and to be written at [place], to its field; anything but a widget is left alone. */
    fun add(original: PDFObject, copy: PDFObject, place: Int) {
        if (!original.get("Subtype").using { it.isNamed("Widget") }) return
        val isSigned = isSignature(original) && original.getInheritable(VALUE).using { !it.isNull }
        // Its look says that it is signed.
        if (isSigned) copy.delete("AP")
        settle(original, copy)
        val states = attach(original, copy, place, chain = emptySet())?.states ?: return
        copy.get("AS").using { FormValues.nameOf(it) }?.let(states::add)
    }

    /** Puts [copy], at [place], under the copy of the field above [original], which it returns, or at the top of the form. */
    private fun attach(original: PDFObject, copy: PDFObject, place: Int, chain: Set<Int>): Node? {
        val hasName = original.get(NAME).using { !it.isNull }
        val parent = if (chain.size < MAX_DEPTH) parentOf(original, chain) else null
        if (parent != null) {
            return parent.using { above ->
                nodeOf(above, chain).also { node ->
                    node.kids += place
                    sink.reference(node.place) { copy.put(PARENT, it) }
                }
            }
        }
        // A widget of no field at all is left as it is, for whatever a reader makes of it.
        if (!hasName) return null
        for (key in listOf(APPEARANCE, "Q")) {
            if (!original.get(key).using { it.isNull }) continue
            defaults?.get(key)?.using { value -> if (!value.isNull) objects.withCopyOf(value) { copy.put(key, it) } }
            if (key == APPEARANCE) renameFonts(copy)
        }
        val name = original.get(NAME).using { if (it.isString) it.asString().orEmpty() else "" }
        sink.values.newString(form.add(place, name)).using { copy.put(NAME, it) }
        return null
    }

    private fun nodeOf(field: PDFObject, chain: Set<Int>): Node {
        nodes[field.asIndirect()]?.let { return it }
        val node = Node(sink.reserve(), objects.dictionaryOf(field, without = setOf(KIDS, PARENT, ACTIONS)))
        nodes[field.asIndirect()] = node
        settle(field, node.copy)
        attach(field, node.copy, node.place, chain + field.asIndirect())?.states = null
        return node
    }

    /** The object of the field above [original]; null if there is none, or it is below it as well, by [chain]. */
    private fun parentOf(original: PDFObject, chain: Set<Int>): PDFObject? {
        val parent = original.get(PARENT)
        if (parent.isDictionary && parent.isIndirect && parent.asIndirect() !in chain) return parent
        parent.destroy()
        if (original.get(NAME).using { !it.isNull } || !original.isIndirect) return null
        return listed[original.asIndirect()]?.let { source.newIndirect(it, 0) }
    }

    /** Has [copy] of [original], a field or widget, hold what is its own only: no signature, and no scripts but its field's. */
    private fun settle(original: PDFObject, copy: PDFObject) {
        if (isSignature(original)) copy.delete(VALUE)
        copy.delete(ACTIONS)
        original.get(ACTIONS).using { actions ->
            if (!actions.isDictionary) return@using
            val others = actions.keyList().mapNotNullTo(HashSet()) { key -> key.using(FormValues::nameOf) } - OWN_ACTIONS
            objects.dictionaryOf(actions, without = others).using { own ->
                if (own.keyList().onEach(PDFObject::destroy).isNotEmpty()) copy.put(ACTIONS, own)
            }
        }
        renameFonts(copy)
    }

    private fun isSignature(field: PDFObject) = field.getInheritable("FT").using { it.isNamed("Sig") }

    /** Has the default appearance of [copy] name its fonts as the form does; one already renamed is not again. */
    private fun renameFonts(copy: PDFObject) {
        val text = copy.get(APPEARANCE).using { if (it.isString) it.asString() else null } ?: return
        val renamed = FONT_CHOSEN.replace(text) { match -> "/" + nameOf(match.groupValues[1]) + match.groupValues[2] }
        if (renamed != text) sink.values.newString(renamed).using { copy.put(APPEARANCE, it) }
    }

    private val fontNames = HashMap<String, String>()

    private fun nameOf(font: String): String = fontNames.getOrPut(font) {
        defaults?.get("DR")?.using { resources ->
            resources.get("Font").using { list ->
                list.get(font).using { found -> if (found.isDictionary) form.nameOf(font, found, ::fontCopy) else null }
            }
        } ?: font
    }

    private fun fontCopy(font: PDFObject): PDFObject = objects.copyOf(font) ?: font.resolve()

    private fun readKids(): Map<Int, Int> {
        val found = HashMap<Int, Int>()
        var level = defaults?.get("Fields")?.using(::numbersIn).orEmpty()
        while (level.isNotEmpty()) {
            level = level.flatMap { number ->
                val kids = source.newIndirect(number, 0).using { field -> field.get(KIDS).using(::numbersIn) }
                kids.filter { found.putIfAbsent(it, number) == null }
            }
        }
        return found
    }

    private fun numbersIn(list: PDFObject): List<Int> = (0 until if (list.isArray) list.size() else 0).mapNotNull { index ->
        list.get(index).using { if (it.isIndirect) it.asIndirect() else null }
    }

    /** Writes the fields above the widgets, once all of these are copied. */
    fun finish() {
        for (node in nodes.values) {
            sink.putList(node.copy, KIDS, node.kids)
            dropMissingState(node)
            sink.write(node.place, node.copy)
        }
        val asks = defaults?.get("NeedAppearances")?.using { it.isBoolean && it.asBoolean() } == true
        if (asks && !form.isEmpty) form.asksForDrawing = true
    }

    /** A group of buttons whose chosen one stays behind has none chosen. */
    private fun dropMissingState(node: Node) {
        val states = node.states ?: return
        val value = node.copy.get(VALUE).using(FormValues::nameOf) ?: return
        if (value !in states) node.copy.delete(VALUE)
    }

    override fun close() {
        nodes.values.forEach { it.copy.destroy() }
        defaults?.destroy()
    }

    private companion object {
        const val NAME = "T"
        const val VALUE = "V"
        const val KIDS = "Kids"
        const val PARENT = "Parent"
        const val ACTIONS = "AA"
        const val APPEARANCE = "DA"

        /** What a field does as it is typed in, shown and checked; calculating names other fields. */
        val OWN_ACTIONS = setOf("K", "F", "V")

        const val MAX_DEPTH = 32

        /** Where a default appearance chooses a font. */
        val FONT_CHOSEN = Regex("""/([^\s/\[\]<>(){}%]+)(\s+[-+.\d]+\s+Tf)""")
    }
}

/** Copies the state of the layers of [source] (ISO 32000-2, 8.11.4): which are off, and when one shows by itself. */
internal class ForeignLayers(private val source: PDFDocument, private val sink: ObjectSink) {
    /** Adds the layers [copied], whose number in [source] leads to the one in [sink], to [properties], a document's. */
    fun join(copied: Map<Int, Int>, properties: PDFObject) = source.withForm { catalog, _ ->
        if (copied.isEmpty()) return@withForm
        properties.listAt(GROUPS, sink).using { list -> append(list, copied.values) }
        catalog.get(PROPERTIES).using { own ->
            own.get(DEFAULT).using { from ->
                properties.dictionaryAt(DEFAULT, sink).using { to ->
                    to.listAt("Order", sink).using { append(it, copied.values) }
                    val (off, on) = copied.keys.partition(isOffIn(from))
                    // Said only where the document would take it otherwise.
                    val areOff = to.get(BASE).using { it.isNamed(OFF) }
                    val said = if (areOff) on else off
                    if (said.isNotEmpty()) to.listAt(if (areOff) ON else OFF, sink).using { append(it, said.map(copied::getValue)) }
                    joinUses(from, to, copied)
                }
            }
        }
    }

    private fun append(list: PDFObject, numbers: Collection<Int>) = numbers.forEach { sink.reference(it, list::append) }

    private fun isOffIn(configuration: PDFObject): (Int) -> Boolean {
        val on = configuration.get(ON).using(::numbersIn).toHashSet()
        val off = configuration.get(OFF).using(::numbersIn).toHashSet()
        val areOff = configuration.get(BASE).using { it.isNamed(OFF) }
        return { layer -> if (areOff) layer !in on else layer in off }
    }

    /** What has layers turn on and off by themselves, as for printing. */
    private fun joinUses(from: PDFObject, to: PDFObject, copied: Map<Int, Int>) = from.get(USES).using { uses ->
        for (index in 0 until if (uses.isArray) uses.size() else 0) {
            uses.get(index).using { use ->
                val layers = use.get(GROUPS).using(::numbersIn).mapNotNull(copied::get)
                if (layers.isEmpty()) return@using
                sink.values.newDictionary().using { copy ->
                    for (key in listOf("Event", "Category")) {
                        use.get(key).using { value ->
                            when {
                                value.isName -> copy.put(key, value)
                                value.isArray -> sink.values.newArray().using { list ->
                                    for (at in 0 until value.size()) value.get(at).using { if (it.isName) list.append(it) }
                                    copy.put(key, list)
                                }
                            }
                        }
                    }
                    sink.putList(copy, GROUPS, layers)
                    to.listAt(USES, sink).using { it.append(copy) }
                }
            }
        }
    }

    private fun numbersIn(list: PDFObject): List<Int> = (0 until if (list.isArray) list.size() else 0).mapNotNull { index ->
        list.get(index).using { if (it.isIndirect) it.asIndirect() else null }
    }

    companion object {
        const val PROPERTIES: String = "OCProperties"
        private const val GROUPS = "OCGs"
        private const val DEFAULT = "D"
        private const val BASE = "BaseState"
        private const val ON = "ON"
        private const val OFF = "OFF"
        private const val USES = "AS"
    }
}
