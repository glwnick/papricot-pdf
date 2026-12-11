// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * Zero-based index of a page in a document.
 * Use [number] for the one-based page number shown to people.
 */
@JvmInline
value class PageIndex(val value: Int) : Comparable<PageIndex> {
    init {
        require(value >= 0) { "Page index must not be negative: $value" }
    }

    /** One-based page number, as shown in the UI. */
    val number: Int get() = value + 1

    override fun compareTo(other: PageIndex): Int = value.compareTo(other.value)

    override fun toString(): String = "PageIndex($value)"
}
