// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RedactedWordsTest {
    private fun left(title: String, vararg pieces: String) = RedactedWords(pieces.toList()).leftOutOf(title)

    @Test
    fun aRedactedTextIsLeftOutWhateverItsCaseAndSpaces() {
        assertThat(left("Letter to JOHN  SMITH, 2026", "John Smith")).isEqualTo("Letter to …, 2026")
        assertThat(left("Letter to John\nSmith", "John Smith")).isEqualTo("Letter to …")
    }

    @Test
    fun theWordsOfAShortOneAreLeftOutToo() {
        assertThat(left("Smith, John", "John Smith")).isEqualTo("…, …")
        assertThat(left("Report on Smithson", "John Smith")).isNull()
    }

    @Test
    fun wordsAnyTitleHasStay() {
        assertThat(left("The report with figures", "report with the")).isNull()
        assertThat(left("The first and the last", "A long sentence of the First and Last")).isNull()
        assertThat(left("Page 7 of it", "7")).isNull()
        assertThat(left("Anything", "", " - ")).isNull()
        assertThat(left("Anything")).isNull()
    }

    @Test
    fun whatStandsAroundARedactedTextIsNotPartOfIt() {
        assertThat(left("Account 4711-22: closed", "(4711-22).")).isEqualTo("Account …: closed")
    }

    @Test
    fun lettersSetApartAreOneWord() {
        assertThat(left("About Secret", "S e c r e t")).isEqualTo("About …")
    }

    @Test
    fun scriptsWithoutSpacesNeedNone() {
        assertThat(left("報告書田中太郎様", "田中太郎")).isEqualTo("報告書…様")
        assertThat(left("田中さん", "田中")).isEqualTo("…さん")
    }

    @Test
    fun otherAlphabetsFollowTheSameRules() {
        assertThat(left("מכתב אל ישראל ישראלי", "ישראל ישראלי")).isEqualTo("מכתב אל …")
        assertThat(left("ישראלים", "ישראל")).isNull()
    }

    @Test
    fun aPatternInTheTextIsOnlyText() {
        assertThat(left("a.b*c\\E", "a.b*c\\E")).isEqualTo("…")
        assertThat(left("axbbc", "a.b*c")).isNull()
    }
}
