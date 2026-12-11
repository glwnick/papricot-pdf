// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Names of websites in other scripts, which need Android, are in `WebsiteNamesTest`. */
class ExternalAddressTest {
    private fun hostOf(uri: String) = ExternalAddress.of(uri).let { address -> address.host?.let(address.text::substring) }

    @Test
    fun webEmailAndPhoneLinksOpenAsTheyAreWritten() {
        for (uri in listOf("https://example.org/a?b=c#d", "http://example.org", "mailto:a@example.org?subject=x", "tel:+359123")) {
            val address = ExternalAddress.of(uri)
            assertWithMessage(uri).that(address.canOpen).isTrue()
            assertWithMessage(uri).that(address.text).isEqualTo(uri)
        }
    }

    @Test
    fun otherAddressesNeverOpen() {
        val others = listOf(
            "javascript:alert(1)", "JavaScript:alert(1)", "file:///sdcard/a.pdf", "content://x/y", "intent://x#Intent;end",
            "data:text/html,x",
            "market://details?id=x", "android-app://x", "sms:123", "example.org", "", ":",
            "https", "https:", "https://", "https:/a", "https:///a",
            "https://?x", "http://user@/", "mailto:", "tel:", " \u0000javascript:x",
            "java\nscript:x", "https\u200b://example.org",
        )
        for (uri in others) assertWithMessage(uri).that(ExternalAddress.of(uri).canOpen).isFalse()
    }

    @Test
    fun theSchemeIsWrittenAsAndroidLooksForIt() {
        assertThat(ExternalAddress.of(" HTTPS://Example.ORG/Path ").text).isEqualTo("https://example.org/Path")
    }

    @Test
    fun theHostIsTheWebsiteThatReallyOpens() {
        assertThat(hostOf("https://example.org:8080/a")).isEqualTo("example.org")
        assertThat(hostOf("https://bank.example.com@evil.example/login")).isEqualTo("evil.example")
        assertThat(hostOf("https://bank.example.com:443@evil.example:80/@x")).isEqualTo("evil.example")
        assertThat(hostOf("https://evil.example?https://bank.example.com")).isEqualTo("evil.example")
        // Browsers read a backslash as a slash, so left alone, the website would be evil.example.
        assertThat(
            ExternalAddress.of("https://evil.example\\@bank.example.com/").text
        ).isEqualTo("https://evil.example%5C@bank.example.com/")
        assertThat(hostOf("mailto:a@example.org")).isNull()
    }

    @Test
    fun whatDoesNotShowAsItselfIsWrittenOut() {
        // Text turned around, an invisible space, a line break, and a space.
        assertThat(ExternalAddress.of("https://example.org/\u202Egpj.exe").text).isEqualTo("https://example.org/%E2%80%AEgpj.exe")
        assertThat(ExternalAddress.of("https://example.org/a\u200Bb\nc d").text).isEqualTo("https://example.org/a%E2%80%8Bb%0Ac%20d")
        // Letters of other languages stay readable.
        assertThat(
            ExternalAddress.of("https://example.org/\u043A\u043D\u0438\u0433\u0430").text
        ).endsWith("/\u043A\u043D\u0438\u0433\u0430")
    }
}
