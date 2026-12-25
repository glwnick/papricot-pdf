// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.SignatureClaims
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.model.Certification

/** A field of a form, as the tree of fields says: [number] is its object's, null for one written where it is listed. */
internal class NamedField(val number: Int?, val name: String, val isSignature: Boolean, val isSigned: Boolean)

/** A signature field with a signature: [contents], [covered] as it claims, and the fields it [locks]. */
internal class SignedField(
    val name: String,
    val contents: ByteArray,
    val covered: SignedBytes?,
    val format: SignatureFormat,
    val claims: SignatureClaims,
    val locks: FieldLocks,
)

/** The fields nothing may change after a signature (`FieldMDP`): the [named] ones and those below them, or all but those. */
internal class FieldLocks(private val named: Set<String> = emptySet(), private val allButNamed: Boolean = false) {
    fun lock(field: String): Boolean = named.any { field == it || field.startsWith("$it.") } != allButNamed
}

/**
 * Walks the tree of a form's fields, each once, however many times it is listed, and no deeper or further than any real
 * form goes, as [FormFields] does for counting them. Must be called with exclusive use of the document.
 */
internal class SignatureFields private constructor(private val onField: (NamedField, value: PDFObject) -> Boolean) {
    private val seen = HashSet<Int>()
    private var visited = 0

    /** Walks [fields]; false once [onField] has had enough. */
    private fun walk(fields: PDFObject, parent: NamedField?, type: String?, depth: Int): Boolean {
        if (depth > MAX_DEPTH || !fields.isArray) return true
        for (index in 0 until fields.size()) {
            if (visited >= MAX_FIELDS) return false
            val goOn = fields.get(index).using { field ->
                val number = if (field.isIndirect) field.asIndirect() else null
                val isNew = number == null || seen.add(number)
                if (isNew && field.isDictionary) visit(field, number, parent, type, depth) else true
            }
            if (!goOn) return false
        }
        return true
    }

    private fun visit(field: PDFObject, number: Int?, parent: NamedField?, type: String?, depth: Int): Boolean {
        visited++
        val own = field.get("FT").using { FormValues.nameOf(it) ?: type }
        val name = listOfNotNull(parent?.name?.ifEmpty { null }, field.get("T").using { if (it.isString) it.asString() else null })
            .joinToString(".").take(DocumentSignature.MAX_TEXT)
        val goOn = field.get("V").using { value ->
            val isSigned = own == SIG && value.isDictionary
            val here = NamedField(number, name, own == SIG, isSigned || parent?.isSigned == true)
            onField(here, value) && field.get("Kids").using { walk(it, here, own, depth + 1) }
        }
        return goOn
    }

    companion object {
        /** Deeper than any real form. */
        private const val MAX_DEPTH = 32
        private const val MAX_FIELDS = 100_000
        private const val MAX_REFERENCES = 16

        /** More than a signature that locks its fields one by one ever names. */
        private const val MAX_LOCKED = 10_000
        private const val SIG = "Sig"

        /** `/P` where annotations may change as well. */
        private const val ANNOTATIONS_ALLOWED = 3
        private const val RANGE_NUMBERS = 4
        private val CMS_FORMATS = setOf("adbe.pkcs7.detached", "ETSI.CAdES.detached")

        fun forEach(document: PDFDocument, onField: (NamedField, value: PDFObject) -> Boolean) {
            document.trailer.using { trailer ->
                trailer.get("Root").using { root ->
                    root.get("AcroForm").using { form ->
                        form.get("Fields").using { val _ = SignatureFields(onField).walk(it, parent = null, type = null, depth = 0) }
                    }
                }
            }
        }

        /** The signature fields of [document] with a signature, in the form's order. */
        fun signed(document: PDFDocument): List<SignedField> = buildList {
            forEach(document) { field, value ->
                if (field.isSignature && value.isDictionary) add(signedField(field.name, value))
                size < DocumentSignature.MAX_IN_DOCUMENT
            }
        }

        private fun signedField(name: String, value: PDFObject): SignedField {
            val transforms = value.get("Reference").using(::transformsOf)
            val certification = transforms.firstNotNullOfOrNull { it.certification }
            return SignedField(
                name = name,
                contents = value.get("Contents").using { if (it.isString) it.asByteString() else null } ?: ByteArray(0),
                covered = value.get("ByteRange").using(::coveredBy),
                format = value.get("SubFilter").using { formatOf(FormValues.nameOf(it)) },
                claims = SignatureClaims(value.text("Name"), value.text("Reason"), value.text("Location"), value.text("M"), certification),
                locks = transforms.firstNotNullOfOrNull { it.locks } ?: FieldLocks(),
            )
        }

        private fun formatOf(name: String?): SignatureFormat = when (name) {
            in CMS_FORMATS -> SignatureFormat.Cms
            "ETSI.RFC3161" -> SignatureFormat.Timestamp
            else -> SignatureFormat.Other
        }

        private fun PDFObject.text(key: String): String =
            get(key).using { if (it.isString) it.asString() else null }.orEmpty().trim().take(DocumentSignature.MAX_TEXT)

        /** What a `/ByteRange` says, if it is one part from the start of the file and one after it. */
        fun coveredBy(range: PDFObject): SignedBytes? {
            if (!range.isArray || range.size() != RANGE_NUMBERS) return null
            val numbers = (0 until RANGE_NUMBERS).map { i -> range.get(i).using { if (it.isInteger) it.asInteger().toLong() else -1L } }
            val (firstEnd, secondStart, length) = numbers.drop(1)
            val isRange = numbers.first() == 0L && firstEnd in 1..<secondStart && length >= 0
            return if (isRange) SignedBytes(firstEnd, secondStart, secondStart + length) else null
        }

        /** What a signature says of changes after it, one of the two kinds. */
        private class Transform(val certification: Certification?, val locks: FieldLocks?)

        private fun transformsOf(references: PDFObject): List<Transform> {
            if (!references.isArray) return emptyList()
            return (0 until minOf(references.size(), MAX_REFERENCES)).mapNotNull { index ->
                references.get(index).using { reference ->
                    val method = reference.get("TransformMethod").using(FormValues::nameOf)
                    reference.get("TransformParams").using { parameters ->
                        when (method) {
                            "DocMDP" -> Transform(certificationOf(parameters), locks = null)
                            "FieldMDP" -> Transform(certification = null, locksOf(parameters))
                            else -> null
                        }
                    }
                }
            }
        }

        private fun certificationOf(parameters: PDFObject): Certification =
            when (parameters.get("P").using { if (it.isInteger) it.asInteger() else 0 }) {
                1 -> Certification.NoChanges
                ANNOTATIONS_ALLOWED -> Certification.FormsAndAnnotations
                // What the format says of one that names nothing.
                else -> Certification.Forms
            }

        private fun locksOf(parameters: PDFObject): FieldLocks {
            val names = parameters.get("Fields").using { fields ->
                if (!fields.isArray) return@using emptySet()
                (0 until minOf(fields.size(), MAX_LOCKED)).mapNotNullTo(HashSet()) { i ->
                    fields.get(i).using { if (it.isString) it.asString() else null }
                }
            }
            return when (parameters.get("Action").using(FormValues::nameOf)) {
                "All" -> FieldLocks(emptySet(), allButNamed = true)
                "Exclude" -> FieldLocks(names, allButNamed = true)
                else -> FieldLocks(names)
            }
        }
    }
}
