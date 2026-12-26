// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PdfVersion

/** The PDF version a document declares, from MuPDF's version number (17 for 1.7); null if it gives none. */
internal fun versionOf(document: Document): PdfVersion? {
    val number = (document as? PDFDocument)?.version ?: return null
    return if (number > 0) PdfVersion(number / VERSION_BASE, number % VERSION_BASE) else null
}

/**
 * How [document] is encrypted, and what it denies the reader, and others.
 *
 * A permission is denied if the file's own permission flags (`/P` in its encryption dictionary) deny it and MuPDF does
 * not grant it, as it grants everything to a reader who gave the owner password. MuPDF alone is not enough: its binding
 * reports each permission whose flag is above the eighth bit (forms, accessibility, assembly, printing at high quality)
 * as denied unless it grants everything (`Document_hasPermission` keeps `p & flag` in a `jboolean`, which loses those
 * bits). Asking both is right with that bug and without it.
 */
internal fun securityOf(document: Document): DocumentSecurity {
    val encryption = encryptionOf(document.getMetaData(Document.META_ENCRYPTION)) ?: return DocumentSecurity()
    val flags = permissionFlags(document)
    val deniedByFile = PERMISSIONS.filter { flags == null || flags and it.flag == 0 }
    val denied = deniedByFile.filterNot { document.hasPermission(it.code) }
    return DocumentSecurity(
        encryption,
        denied.mapTo(mutableSetOf()) { it.permission },
        deniedByFile.mapTo(mutableSetOf()) { it.permission },
    )
}

/**
 * The permission flags of an encrypted PDF document (`/P`), if it has them. Only an integer counts, as for MuPDF, which
 * takes any other value as allowing everything (`pdf_new_crypt`); such a file opens only with its owner password.
 */
private fun permissionFlags(document: Document): Int? {
    val trailer = (document as? PDFDocument)?.trailer ?: return null
    return trailer.using { it.get("Encrypt").using { encrypt -> encrypt.get("P").using(::integerOrNull) } }
}

/** The flags (`/P`) that allow [permissions]. */
internal fun permissionFlags(permissions: Collection<DocumentPermission>): Int =
    PERMISSIONS.filter { it.permission in permissions }.fold(0) { flags, permission -> flags or permission.flag }

private fun integerOrNull(value: PDFObject): Int? = if (value.isInteger) value.asInteger() else null

/** Runs [block] with this object, then releases it, also when [block] fails. */
/**
 * Reads MuPDF's description of a document's encryption (`pdf_lookup_metadata` in `pdf-xref.c`): "None", "Standard V4 R4
 * 128-bit AES", or with different methods for streams and strings "Standard V4 R4 128-bit streams: AES strings: RC4",
 * where the streams' method (the content's) is the one that counts. Null for a document that is not encrypted; one
 * described otherwise is encrypted in a way not known.
 */
internal fun encryptionOf(description: String?): Encryption? {
    if (description.isNullOrBlank() || description == NOT_ENCRYPTED) return null
    val match = DESCRIPTION.matchEntire(description) ?: return Encryption(EncryptionMethod.Unknown)
    val bits = match.groups["bits"]?.value?.toIntOrNull()
    val method = (match.groups["streams"] ?: match.groups["method"])?.value
    return Encryption(
        method = when (method) {
            "AES" -> EncryptionMethod.Aes
            "RC4" -> EncryptionMethod.Rc4
            else -> EncryptionMethod.Unknown
        },
        keyBits = bits,
    )
}

private const val VERSION_BASE = 10

private const val NOT_ENCRYPTED = "None"

private val DESCRIPTION = Regex("""Standard V\d+ R\d+ (?<bits>\d+)-bit (?:streams: (?<streams>\S+) strings: \S+|(?<method>\S+))""")

/** A [permission], with MuPDF's [code] for it and its [flag] in a file's permission flags (PDF 32000-2, table 22). */
private class Permission(val permission: DocumentPermission, val code: Int, bit: Int) {
    val flag: Int = 1 shl (bit - 1)
}

private val PERMISSIONS = listOf(
    Permission(DocumentPermission.Print, Document.PERMISSION_PRINT, bit = 3),
    Permission(DocumentPermission.Edit, Document.PERMISSION_EDIT, bit = 4),
    Permission(DocumentPermission.Copy, Document.PERMISSION_COPY, bit = 5),
    Permission(DocumentPermission.Annotate, Document.PERMISSION_ANNOTATE, bit = 6),
    Permission(DocumentPermission.FillForms, Document.PERMISSION_FORM, bit = 9),
    Permission(DocumentPermission.Accessibility, Document.PERMISSION_ACCESSIBILITY, bit = 10),
    Permission(DocumentPermission.Assemble, Document.PERMISSION_ASSEMBLE, bit = 11),
    Permission(DocumentPermission.PrintHighQuality, Document.PERMISSION_PRINT_HQ, bit = 12),
)
