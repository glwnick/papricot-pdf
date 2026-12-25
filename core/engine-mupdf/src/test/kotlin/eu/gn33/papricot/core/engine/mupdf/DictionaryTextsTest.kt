// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The entries of dictionaries as MuPDF writes them, whatever their keys and values hold. */
class DictionaryTextsTest {
    @Test
    fun everyKindOfValueEndsWhereItDoes() {
        val text = """<</A 1/K#E4 5 0 R/S(a \) >> /B 7 0 R)/H<30803E>/D<</In[<<>> 2 0 R]/M/N>>""" +
            """/L[1 2 0 R/X(])]/N null/T true/F -1.5/E()/Last/Name>>"""
        assertThat(entriesIn(text)).containsExactly(
            "/A", "1",
            "/K#E4", "5 0 R",
            "/S", """(a \) >> /B 7 0 R)""",
            "/H", "<30803E>",
            "/D", "<</In[<<>> 2 0 R]/M/N>>",
            "/L", "[1 2 0 R/X(])]",
            "/N", "null",
            "/T", "true",
            "/F", "-1.5",
            "/E", "()",
            "/Last", "/Name",
        )
    }

    @Test
    fun anEmptyDictionaryHasNoEntries() {
        assertThat(entriesIn("<<>>")).isEmpty()
    }

    @Test
    fun onlyKeysWithoutEscapedBytesArePlain() {
        assertThat(isPlain("/Type")).isTrue()
        assertThat(isPlain("/gew#E4hlt")).isFalse()
    }
}
