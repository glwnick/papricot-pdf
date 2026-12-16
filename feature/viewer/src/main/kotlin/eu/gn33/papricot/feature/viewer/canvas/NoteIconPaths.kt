// SPDX-FileCopyrightText: 2014 Waybury
// SPDX-FileCopyrightText: 2017 Michael Amprimo
// SPDX-License-Identifier: MIT

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.NoteIcon

/**
 * The glyphs MuPDF draws notes' icons with, as `source/pdf/annotation-icons.h` of the vendored MuPDF has them: PDF path
 * operators in an 8 by 8 box, one per line. Comment, Key, Note and Help are from the open-iconic set
 * (https://github.com/iconic/open-iconic), Insert, NewParagraph and Paragraph from the Jam set
 * (https://github.com/michaelampr/jam), both MIT licensed.
 */
internal object NoteIconPaths {
    fun of(icon: NoteIcon): String = when (icon) {
        NoteIcon.Comment -> COMMENT
        NoteIcon.Key -> KEY
        NoteIcon.Note -> NOTE
        NoteIcon.Help -> HELP
        NoteIcon.NewParagraph -> NEW_PARAGRAPH
        NoteIcon.Paragraph -> PARAGRAPH
        NoteIcon.Insert -> INSERT
    }

    private const val COMMENT = """.09 0 m
.03 0 0 .04 0 .09 c
0 5.9 l
0 5.95 .04 6 .09 6 c
6 6 l
8 8 l
8 .08 l
8 .02 7.96 -.01 7.91 -.01 c
.1 -.01 l
h
f"""

    private const val KEY = """5.5 0 m
4.12 0 3 1.12 3 2.5 c
3 2.66 3 2.82 3.03 2.97 c
0 6 l
0 8 l
3 8 l
3 6 l
5 6 l
5 5 l
5.03 4.97 l
5.18 5 5.34 5 5.5 5 c
6.88 5 8 3.88 8 2.5 c
8 1.12 6.88 0 5.5 0 c
h
6 1 m
6.55 1 7 1.45 7 2 c
7 2.55 6.55 3 6 3 c
5.45 3 5 2.55 5 2 c
5 1.45 5.45 1 6 1 c
h
f"""

    private const val NOTE = """0 0 8 1 re
0 2 8 1 re
0 4 8 1 re
0 6 8 1 re
f"""

    private const val HELP = """1 0 0 1 1 0 cm
2.47 0 m
1.62 0 .99 .26 .59 .66 c
.19 1.06 .05 1.56 0 1.94 c
1 2.07 l
1.04 1.82 1.12 1.57 1.31 1.38 c
1.50 1.19 1.80 1 2.47 1.00 c
3.13 1 3.49 1.16 3.69 1.34 c
3.89 1.52 3.97 1.74 3.97 2 c
3.97 2.83 3.63 3.06 3.13 3.50 c
2.63 3.94 1.97 4.58 1.97 5.75 c
1.97 6 l
2.97 6 l
2.97 5.75 l
2.97 4.92 3.28 4.69 3.78 4.25 c
4.28 3.81 4.97 3.17 4.97 2 c
4.97 1.52 4.80 .98 4.38 .59 c
3.95 .20 3.31 0 2.47 .00 c
h
1.97 7 m
1.97 8 l
2.97 8 l
2.97 7 l
1.97 7 l
h
f"""

    private const val NEW_PARAGRAPH = """8 8 m
4 0 l
0 8 l
f"""

    private const val PARAGRAPH = """7 0 m
2 0 l
1 0 0 1 0 2 c
0 3 1 4 2 4 c
3 4 l
3 8 l
4 8 l
4 1 l
5 1 l
5 8 l
6 8 l
6 1 l
7 1 l
f"""

    private const val INSERT = """8 5 m
4 0 l
0 5 l
f"""
}
