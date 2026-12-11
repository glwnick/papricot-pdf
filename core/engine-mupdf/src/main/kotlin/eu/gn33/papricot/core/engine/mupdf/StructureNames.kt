// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFObject

/**
 * Whether MuPDF's Java binding can hand over the structure of a document's pages (ADR 0024). Walking a page's text with its
 * structure passes each element's name (`/S`) to Java as a string, and a name that is not modified UTF-8 aborts the whole
 * process (`NewStringUTF`), so a file with one is read without its structure. MuPDF reaches elements only through the
 * structure tree's parent tree, from the marked content of pages, forms and annotations, and goes up from them to the root:
 * these are the names read here.
 */
internal class StructureNames private constructor(private val aborted: () -> Boolean) {
    /** Elements and tree nodes already read: each is read once, and a tree that refers back to itself ends. */
    private val seen = HashSet<Int>()

    /** Elements read, by number, with how many elements there are from each one up to the root, itself included. */
    private val depths = HashMap<Int, Int>()
    private var isReadable = true

    private fun <T> PDFObject.child(name: String, block: (PDFObject) -> T): T {
        val child = get(name)
        return try {
            block(child)
        } finally {
            child.destroy()
        }
    }

    private fun <T> PDFObject.child(index: Int, block: (PDFObject) -> T): T {
        val child = get(index)
        return try {
            block(child)
        } finally {
            child.destroy()
        }
    }

    /** False for an object seen before, which also makes sure the walk ends. */
    private fun PDFObject.isNew(): Boolean = !isIndirect || seen.add(asIndirect())

    private fun walkTree(node: PDFObject, depth: Int) {
        if (depth > MAX_DEPTH || !isReadable || aborted()) return
        node.child("Kids") { kids ->
            if (kids.isArray) {
                for (index in 0 until kids.size()) {
                    kids.child(index) { kid -> if (kid.isNew() && kid.isDictionary) walkTree(kid, depth + 1) }
                }
            }
        }
        node.child("Nums") { nums ->
            // Pairs of a number and what it stands for: the elements of a page's marked content, or one element.
            if (nums.isArray) {
                for (index in 1 until nums.size() step 2) {
                    nums.child(index) { value ->
                        if (value.isArray) {
                            for (item in 0 until value.size()) value.child(item, ::readUp)
                        } else {
                            readUp(value)
                        }
                    }
                }
            }
        }
    }

    private fun readFrom(trailer: PDFObject) {
        trailer.child("Root") { root ->
            root.child("StructTreeRoot") { treeRoot ->
                treeRoot.child("ParentTree") { tree -> if (tree.isNew() && tree.isDictionary) walkTree(tree, depth = 0) }
            }
        }
    }

    /**
     * Reads the names of [element] and of the elements above it, up to one read before, and how deep each is. A loop, not a
     * recursion: a hostile file can have a chain of parents of any length. MuPDF goes up it in a loop too, but nests its text
     * as deep as the chain and goes down that in a recursion, so a page deeper than [MAX_ELEMENT_DEPTH] is not readable.
     */
    private fun readUp(element: PDFObject) {
        // The elements read on the way up, by number; null for one that is not an indirect object.
        val chain = ArrayList<Int?>()
        var above = 0
        var current = element
        try {
            while (canGoUpFrom(current, chain.size)) {
                val number = if (current.isIndirect) current.asIndirect() else null
                // Each element of this chain is 0 until it ends, so a chain that comes back to itself ends there.
                val known = number?.let(depths::get)
                if (known != null) {
                    above = known
                    break
                }
                if (number != null) depths[number] = 0
                chain += number
                current.child("S") { name -> if (!name.isPassable()) isReadable = false }
                val parent = current.get("P")
                if (current !== element) current.destroy()
                current = parent
            }
        } finally {
            if (current !== element) current.destroy()
        }
        chain.forEachIndexed { index, number -> if (number != null) depths[number] = chain.size - index + above }
        if (chain.size + above > MAX_ELEMENT_DEPTH) isReadable = false
    }

    private fun canGoUpFrom(element: PDFObject, steps: Int): Boolean =
        isReadable && !aborted() && element.isDictionary && steps <= MAX_ELEMENT_DEPTH

    /** Whether MuPDF can pass this name to Java, which prints it with every byte outside of printable ASCII as `#xx`. */
    private fun PDFObject.isPassable(): Boolean {
        if (!isName) return true
        // The name of a reference cannot be printed, only that of the object itself.
        if (isIndirect) return false
        val printed = toString(true, true)
        if ('#' !in printed) return true
        return isModifiedUtf8(decode(printed.substring(1)))
    }

    companion object {
        /** Deeper than any real tree; a hostile one stops here. */
        private const val MAX_DEPTH = 64

        /** Elements from one on a page up to the root, at most, far more than in any real document; MuPDF takes these. */
        internal const val MAX_ELEMENT_DEPTH = 256

        /**
         * Whether the pages of [document] can be read with their structure: true for one without any, null if [aborted]
         * returned true first. A broken tree counts as unreadable. Must be called with exclusive use of [document].
         */
        fun areReadable(document: Document, aborted: () -> Boolean): Boolean? {
            val pdf = document.asPDF() ?: return true
            val names = StructureNames(aborted)
            val trailer = pdf.trailer
            try {
                names.readFrom(trailer)
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") damaged: RuntimeException) {
                // MuPDF reports a broken object as a RuntimeException.
                return false
            } finally {
                trailer.destroy()
                pdf.destroy()
            }
            return if (aborted()) null else names.isReadable
        }

        /** The bytes of a printed name without its `/`, with each `#xx` turned back into its byte. */
        internal fun decode(printed: String): ByteArray {
            val bytes = ArrayList<Byte>(printed.length)
            var index = 0
            while (index < printed.length) {
                if (printed[index] == '#' && index + ESCAPE_LENGTH <= printed.length) {
                    bytes += printed.substring(index + 1, index + ESCAPE_LENGTH).toInt(HEX).toByte()
                    index += ESCAPE_LENGTH
                } else {
                    bytes += printed[index].code.toByte()
                    index++
                }
            }
            return bytes.toByteArray()
        }

        /**
         * Whether Android takes [bytes] as modified UTF-8 in `NewStringUTF`: sequences of one, two or three bytes. MuPDF's
         * names end at a zero byte. Four-byte sequences are refused too, as not every Android version takes them.
         */
        internal fun isModifiedUtf8(bytes: ByteArray): Boolean {
            val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
            var index = 0
            while (index < end) {
                val length = sequenceLength(bytes[index].toInt() and BYTE)
                val isWhole = length > 0 && index + length <= end
                if (!isWhole || (index + 1 until index + length).any { !bytes[it].isContinuation() }) return false
                index += length
            }
            return true
        }

        /** How many bytes a sequence that starts with [lead] takes; 0 if none can. */
        private fun sequenceLength(lead: Int): Int = when {
            lead < CONTINUATION -> 1
            lead and TWO_BYTES_MASK == TWO_BYTES_LEAD -> 2
            lead and THREE_BYTES_MASK == THREE_BYTES_LEAD -> THREE
            else -> 0
        }

        private fun Byte.isContinuation(): Boolean = toInt() and CONTINUATION_MASK == CONTINUATION

        private const val HEX = 16
        private const val ESCAPE_LENGTH = 3
        private const val BYTE = 0xFF
        private const val CONTINUATION_MASK = 0xC0
        private const val CONTINUATION = 0x80
        private const val TWO_BYTES_MASK = 0xE0
        private const val TWO_BYTES_LEAD = 0xC0
        private const val THREE_BYTES_MASK = 0xF0
        private const val THREE_BYTES_LEAD = 0xE0
        private const val THREE = 3
    }
}
