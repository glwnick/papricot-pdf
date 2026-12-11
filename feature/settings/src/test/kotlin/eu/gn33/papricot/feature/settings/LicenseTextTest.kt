// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.feature.settings.LicenseBlock.Heading
import eu.gn33.papricot.feature.settings.LicenseBlock.Paragraph
import eu.gn33.papricot.feature.settings.LicenseBlock.Preformatted
import org.junit.Test

class LicenseTextTest {
    @Test
    fun linesOfAParagraphAreJoinedSoItWraps() {
        val text = """
            Permission is hereby granted, free of charge, to any person obtaining
            a copy of this software and associated documentation files (the
            "Software"), to deal in the Software without restriction.

            THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.
        """.trimIndent()

        assertThat(LicenseText.blocks(text)).containsExactly(
            Paragraph(
                "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and " +
                    "associated documentation files (the \"Software\"), to deal in the Software without restriction.",
            ),
            Paragraph("THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND."),
        ).inOrder()
    }

    @Test
    fun shortLinesAndListItemsKeepTheirLineBreaks() {
        val text = """
            Copyright (c) 2014, John MacFarlane
            All rights reserved.
            Redistribution and use in source and binary forms, with or without modification, are
            permitted provided that the following conditions are met:
              * Redistributions of source code must retain the above copyright
                notice, this list of conditions and the following disclaimer.
              1. Another item, also long enough to be written on more than one line
                 of the license text.
        """.trimIndent()

        assertThat(LicenseText.blocks(text)).containsExactly(
            Paragraph(
                "Copyright (c) 2014, John MacFarlane\nAll rights reserved.\nRedistribution and use in source and binary " +
                    "forms, with or without modification, are permitted provided that the following conditions are met:\n" +
                    "* Redistributions of source code must retain the above copyright notice, this list of conditions and " +
                    "the following disclaimer.\n1. Another item, also long enough to be written on more than one line of " +
                    "the license text.",
            ),
        )
    }

    @Test
    fun spacesThatJustifyALineAreOne() {
        assertThat(LicenseText.blocks("The FreeType  2 font  engine is  copyrighted work")).containsExactly(
            Paragraph("The FreeType 2 font engine is copyrighted work"),
        )
    }

    @Test
    fun anUnderlinedTitleIsAHeadingAndRulesGo() {
        val text = "Legal Terms\n===========\n\n------------\n\nText."
        assertThat(LicenseText.blocks(text)).containsExactly(Heading("Legal Terms"), Paragraph("Text.")).inOrder()
    }

    @Test
    fun columnsStayAsTheyAre() {
        val text = "OVERVIEW            General description of JPEG and the IJG software.\n" +
            "LEGAL ISSUES        Copyright, lack of warranty, terms of distribution."
        assertThat(LicenseText.blocks(text)).containsExactly(Preformatted(text))
    }

    @Test
    fun aTextWrittenAsACommentLosesItsMarks() {
        val text = "/*\n * The copyright in this software is being made available.\n *\n * Copyright (c) 2002-2014, UCL\n */"
        assertThat(LicenseText.blocks(text)).containsExactly(
            Paragraph("The copyright in this software is being made available."),
            Paragraph("Copyright (c) 2002-2014, UCL"),
        ).inOrder()
    }

    @Test
    fun windowsLineEndsTabsAndPageBreaksAreNoTrouble() {
        assertThat(LicenseText.blocks("One\r\nline\u000C\r\nTwo\tthree")).containsExactly(Paragraph("One line"), Paragraph("Two three"))
            .inOrder()
    }

    @Test
    fun aParagraphFramedByQuoteMarksIsQuoted() {
        val text = "   \"\"\"\n    Portions of this software are copyright © <year> The FreeType\n" +
            "    Project (https://freetype.org).  All rights reserved.\n   \"\"\""

        assertThat(LicenseText.blocks(text)).containsExactly(
            Paragraph(
                "“Portions of this software are copyright © <year> The FreeType Project (https://freetype.org). All rights reserved.”"
            ),
        )
    }

    @Test
    fun aListItemMarkedWithTheLetterOGetsABullet() {
        val text = "  o We don't promise that this software works.  However, we will be\n" +
            "    interested in any kind of bug reports.\n  o Another item\n\no but not this one"

        assertThat(LicenseText.blocks(text)).containsExactly(
            Paragraph(
                "• We don't promise that this software works. However, we will be interested in any kind of bug reports.\n• Another item"
            ),
            Paragraph("o but not this one"),
        ).inOrder()
    }

    @Test
    fun eachCopyrightLineStaysOnItsOwnLine() {
        val text = """
            Copyright (c) 2002-2014, Universite catholique de Louvain (UCL), Belgium
            Copyright (c) 2002-2014, Professor Benoit Macq
            Copyright 2005 Herve Drolon, FreeImage Team
            THE SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS, IN NO EVENT SHALL THE
            COPYRIGHT OWNER BE LIABLE. Redistributions must retain the above
            copyright notice.
        """.trimIndent()

        assertThat(LicenseText.blocks(text)).containsExactly(
            Paragraph(
                "Copyright (c) 2002-2014, Universite catholique de Louvain (UCL), Belgium\n" +
                    "Copyright (c) 2002-2014, Professor Benoit Macq\nCopyright 2005 Herve Drolon, FreeImage Team\n" +
                    "THE SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS, IN NO EVENT SHALL THE COPYRIGHT OWNER BE " +
                    "LIABLE. Redistributions must retain the above copyright notice.",
            ),
        )
    }

    @Test
    fun centeredLinesAreAHeading() {
        val text = "                    GNU AFFERO GENERAL PUBLIC LICENSE\n                       Version 3, 19 November 2007\n\n" +
            " Copyright (C) 2007 Free Software Foundation, Inc. <https://fsf.org/>\n" +
            " Everyone is permitted to copy and distribute verbatim copies\n" +
            " of this license document, but changing it is not allowed.\n\n" +
            "                            Preamble\n\n" +
            "        an indented line that is far too long to be a title, as it goes on and on"

        assertThat(LicenseText.blocks(text)).containsExactly(
            Heading("GNU AFFERO GENERAL PUBLIC LICENSE\nVersion 3, 19 November 2007"),
            Paragraph(
                "Copyright (C) 2007 Free Software Foundation, Inc. <https://fsf.org/>\n" +
                    "Everyone is permitted to copy and distribute verbatim copies of this license document, " +
                    "but changing it is not allowed.",
            ),
            Heading("Preamble"),
            Paragraph("an indented line that is far too long to be a title, as it goes on and on"),
        ).inOrder()
    }

    @Test
    fun theListTheBuildWritesIsRead() {
        val index = "MuPDF\t1.28.6\tAGPL-3.0-or-later\thttps://mupdf.com\t\tthird_party_mupdf_COPYING\t\n" +
            "Okio\t\tApache-2.0\thttps://square.github.io/okio/\t\tLICENSES_Apache-2.0.txt\t" +
            "com.squareup.okio:okio-jvm:3.17.0 com.squareup.okio:okio:3.17.0\n"

        assertThat(ThirdPartyLicenses.parse(index)).containsExactly(
            Component("MuPDF", "1.28.6", "AGPL-3.0-or-later", "https://mupdf.com", "", listOf("third_party_mupdf_COPYING"), emptyList()),
            Component(
                "Okio",
                "",
                "Apache-2.0",
                "https://square.github.io/okio/",
                "",
                listOf("LICENSES_Apache-2.0.txt"),
                listOf("com.squareup.okio:okio-jvm:3.17.0", "com.squareup.okio:okio:3.17.0"),
            ),
        ).inOrder()
    }
}
