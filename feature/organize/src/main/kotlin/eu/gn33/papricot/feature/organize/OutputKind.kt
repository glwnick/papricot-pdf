// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

/** What is made of the files on the list, with the words for it. */
internal enum class OutputKind(
    val title: Int,
    val empty: Int,
    val choose: Int,
    val add: Int,
    val action: Int,
    val newName: Int,
) {
    /** One document of PDFs and pictures (docs/adr/0070-merging.md). */
    Merged(
        R.string.merge_title,
        R.string.merge_empty,
        R.string.merge_choose,
        R.string.merge_add,
        R.string.merge_action,
        R.string.merge_new_name,
    ),

    /** One document with a page for each picture (docs/adr/0071-pictures-to-pdf.md). */
    Pictures(
        R.string.pictures_title,
        R.string.pictures_empty,
        R.string.pictures_choose,
        R.string.pictures_add,
        R.string.pictures_action,
        R.string.pictures_new_name,
    ),
    ;

    /** How many files make sense. */
    val least: Int get() = if (this == Merged) 2 else 1

    /** The MIME types of the files that go in. */
    val types: List<String> get() = if (this == Merged) listOf("application/pdf", "image/*") else listOf("image/*")
}
