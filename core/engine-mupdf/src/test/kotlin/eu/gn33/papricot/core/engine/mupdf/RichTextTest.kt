// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class RichTextTest {
    @Test
    fun linesBecomeOneParagraphWithLineBreaksAndMarkupIsEscaped() {
        val rich = RichText.richTextOf("a < b & c\nnext > line")
        assertThat(rich).startsWith("<?xml version=\"1.0\"?><body xmlns=\"http://www.w3.org/1999/xhtml\" ")
        assertThat(rich).endsWith("><p>a &lt; b &amp; c<br/>next &gt; line</p></body>")
        assertThat(rich).doesNotContain("dir=")
        assertThat(rich).doesNotContain("lang=")
    }

    @Test
    fun textStartingRightToLeftIsMarkedSo() {
        assertThat(RichText.richTextOf("שלום")).contains(" dir=\"rtl\"")
        assertThat(RichText.richTextOf("مرحبا")).contains(" dir=\"rtl\"")
        // The first character with a direction of its own decides, not digits or punctuation before it.
        assertThat(RichText.rightToLeft("12, ש")).isTrue()
        assertThat(RichText.rightToLeft("12, a ש")).isFalse()
        assertThat(RichText.rightToLeft("123")).isFalse()
    }

    @Test
    fun cjkTextIsInTheLanguageItIsWrittenIn() {
        assertThat(RichText.languageOf("日本語です", Locale.US)).isEqualTo("ja")
        assertThat(RichText.languageOf("한국어", Locale.US)).isEqualTo("ko")
        assertThat(RichText.languageOf("Latin only", Locale.JAPAN)).isNull()
        assertThat(RichText.richTextOf("한국어")).contains(" lang=\"ko\"")
    }

    @Test
    fun chineseCharactersAloneAreInTheDevicesLanguage() {
        val han = "中文"
        assertThat(RichText.languageOf(han, Locale.JAPAN)).isEqualTo("ja")
        assertThat(RichText.languageOf(han, Locale.KOREA)).isEqualTo("ko")
        assertThat(RichText.languageOf(han, Locale.SIMPLIFIED_CHINESE)).isEqualTo("zh-Hans")
        assertThat(RichText.languageOf(han, Locale.forLanguageTag("zh-Hans-HK"))).isEqualTo("zh-Hans")
        assertThat(RichText.languageOf(han, Locale.TRADITIONAL_CHINESE)).isEqualTo("zh-Hant")
        assertThat(RichText.languageOf(han, Locale.forLanguageTag("zh"))).isEqualTo("zh-Hant")
        assertThat(RichText.languageOf(han, Locale.US)).isEqualTo("zh-Hant")
    }

    @Test
    fun lineEndsBecomeNewlinesAndCharactersXmlCannotHoldAreDropped() {
        assertThat(RichText.cleaned("a\r\nb\rc\nd")).isEqualTo("a\nb\nc\nd")
        assertThat(RichText.cleaned("tab\there\u0000\u0007\u001B￾￿.")).isEqualTo("tab\there.")
    }
}
