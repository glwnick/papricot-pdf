// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith

/** What XMP metadata says of a document, however it is written, and that changing it leaves the rest of it alone. */
@RunWith(AndroidJUnit4::class)
class XmpPacketTest {
    @Test
    fun detailsAreReadHoweverTheyAreWritten() {
        val lists = packet(
            """
            <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:pdf="http://ns.adobe.com/pdf/1.3/">
              <dc:title><rdf:Alt><rdf:li xml:lang="de">Titel</rdf:li>
                <rdf:li xml:lang="x-default">Title &amp; &#x1F4DA;</rdf:li></rdf:Alt></dc:title>
              <dc:creator><rdf:Seq><rdf:li>Dana</rdf:li><rdf:li>José</rdf:li></rdf:Seq></dc:creator>
              <dc:description><rdf:Alt><rdf:li xml:lang="en">About</rdf:li></rdf:Alt></dc:description>
              <dc:subject><rdf:Bag><rdf:li>one</rdf:li><rdf:li>two</rdf:li></rdf:Bag></dc:subject>
            </rdf:Description>""",
        )
        assertThat(XmpPacket.read(lists)).isEqualTo(
            mapOf(Detail.Title to "Title & 📚", Detail.Author to "Dana; José", Detail.Subject to "About", Detail.Keywords to "one, two"),
        )
        // As attributes, under another prefix, with the keywords as one text, which comes first.
        val short = packet(
            """<rdf:Description xmlns:p="http://ns.adobe.com/pdf/1.3/" p:Keywords="a &lt; b" xmlns:d="http://purl.org/dc/elements/1.1/">
            <d:subject><rdf:Bag><rdf:li>other</rdf:li></rdf:Bag></d:subject></rdf:Description>""",
        )
        assertThat(XmpPacket.read(short)).containsExactly(Detail.Keywords, "a < b")
        // The same names in another namespace, or deeper inside something else, are something else.
        val others = packet(
            """<rdf:Description xmlns:dc="http://example.com/" xmlns:e="http://example.com/e" xmlns:d="http://purl.org/dc/elements/1.1/">
            <dc:title>No</dc:title><e:ingredient rdf:parseType="Resource"><d:title>No</d:title></e:ingredient></rdf:Description>""",
        )
        assertThat(XmpPacket.read(others)).isEmpty()
    }

    @Test
    fun aChangeLeavesTheRestAlone() {
        val packet = packet(
            """<!-- kept -->
            <rdf:Description rdf:about="uuid:1" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:pdf="http://ns.adobe.com/pdf/1.3/"
              xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/" pdfaid:part="2" pdf:Keywords="old" pdf:Producer="A &quot;tool&quot;">
              <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Old</rdf:li><rdf:li xml:lang="de">Alt</rdf:li></rdf:Alt></dc:title>
              <dc:creator><rdf:Seq><rdf:li>Dana</rdf:li><rdf:li>José</rdf:li></rdf:Seq></dc:creator>
              <dc:subject><rdf:Bag><rdf:li>old</rdf:li></rdf:Bag></dc:subject>
            </rdf:Description>
            <rdf:Description rdf:about="uuid:1" xmlns:xmp="http://ns.adobe.com/xap/1.0/">
              <xmp:Label>L &amp; M</xmp:Label></rdf:Description>""",
        )

        val changed = XmpPacket.write(packet, mapOf(Detail.Title to "New <1> & 📚\u0001", Detail.Keywords to "a; b, c"))

        val text = changed.decodeToString()
        assertThat(XmpPacket.read(changed))
            .isEqualTo(mapOf(Detail.Title to "New <1> & 📚", Detail.Author to "Dana; José", Detail.Keywords to "a; b, c"))
        val rest = listOf("<!-- kept -->", "pdfaid:part=\"2\"", "A &quot;tool&quot;", "L &amp; M", "<rdf:li>José</rdf:li>", "end=\"w\"?>")
        for (kept in rest) {
            assertWithMessage(kept).that(text).contains(kept)
        }
        for (gone in listOf("Old", "Alt<", "old")) assertWithMessage(gone).that(text).doesNotContain(gone)
        assertThat(text).contains("<rdf:li>a</rdf:li><rdf:li>b</rdf:li><rdf:li>c</rdf:li>")
        assertThat(text.split("New ")).hasSize(2)

        assertThat(XmpPacket.read(XmpPacket.write(changed, Detail.entries.associateWith { "" }))).isEmpty()
    }

    @Test
    fun whatIsNoXmpIsReplaced() {
        val entities = "<!DOCTYPE x [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;\">]>" +
            String(packet("<rdf:Description/>&b;"))
        val unended = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF"
        val useless = listOf(null, "", "nothing", "<x/>", unended, entities, String(packet("&b;")))
        for (packet in useless) {
            val bytes = packet?.encodeToByteArray()
            if (bytes != null) assertWithMessage(packet).that(XmpPacket.read(bytes)).isEmpty()
            val written = XmpPacket.write(bytes, mapOf(Detail.Title to "Title", Detail.Author to ""))
            assertWithMessage(packet).that(XmpPacket.read(written)).containsExactly(Detail.Title, "Title")
            assertThat(written.decodeToString()).startsWith("<?xpacket begin=\"\uFEFF\" id=")
        }
        // One without a description gets one, and other encodings are read too.
        val utf16 = String(packet("")).toByteArray(Charsets.UTF_16)
        assertThat(XmpPacket.read(XmpPacket.write(utf16, mapOf(Detail.Subject to "S")))).containsExactly(Detail.Subject, "S")
    }

    private fun packet(descriptions: String): ByteArray = (
        "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">$descriptions</rdf:RDF></x:xmpmeta>" +
            "\n   \n<?xpacket end=\"w\"?>"
        ).encodeToByteArray()
}
