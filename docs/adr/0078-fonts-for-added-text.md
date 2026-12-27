# ADR 0078: Fonts for added text

Status: accepted, 2026-12-27.

## Context

Text boxes, stamps and soon text on the page itself need fonts, and the fonts must go into the file, or other readers show other letters.
Three things were missing:

- MuPDF's own fonts are the 14 standard ones, with Latin, Greek and Cyrillic letters in one style of each; for every other script it takes Android's.
- MuPDF embedded each font whole, so a text box with one Japanese word added 24 MB.
  Its own cutter, made for compressing, fails on large fonts numbered by character (CID-keyed CFF): it reads signed numbers as unsigned ones.
- Letters that a font joins or shapes (ligatures, Arabic, Hindi) could not be read back as text.

## Decision

### Only the letters used

`text_fonts.c` (in `third_party/mupdf-android/src/main/c`) watches what MuPDF draws when it makes an appearance or page content out of laid out text, collects the glyphs of each font with the characters they stand for, and embeds a font cut to them.
  A document that follows PDF/A-1 also gets the list of the letters it wants (`/CIDSet`, ADR 0081).

- **Cutting is HarfBuzz's** (`hb_subset`), which MuPDF already brings and uses to shape text, so no code is added to the library's sources.
  Glyphs keep their numbers; a CFF font numbered by character gets a list of those numbers instead (`cff_numbers.c`), as its tables for 65,000 glyphs would weigh 84 KB for one word.
- **Checked before use**: each glyph of the cut font must have the outline and the width it had in the whole one; otherwise MuPDF embeds the font as it always did.
- **Characters per glyph**: the file says for each glyph which characters it stands for, several for a ligature, so text reads as it was typed.
- A font whose maker forbids cutting (`fsType`, bit 8) goes in whole.

### Words that read as typed

Readers find the words of a page by the glyphs and guess their order, so `word_texts.c` writes words in the way that every reader tried understands.

- A word with a glyph for several characters, or several glyphs for one, says its text itself (`ActualText`); a Hindi word came out in the order it is drawn in without it.
- A word that runs right to left is drawn from left to right, as Chrome and most programs write it, and without `ActualText`: PDFium turns the letters round whatever their order, and Poppler does with an `ActualText`.
- A joined lam and alef is named by its one character, or readers turn the two letters round as well.

MuPDF turned those two letters round itself when it read such a page, so no search found an Arabic word with them in it, whoever wrote the file.
`joined_letters.c` puts them back in order once a page's text is read.

A text box or stamp in any of eleven scripts tried adds less than 12 KB.

### Fonts of the app

Noto Sans, Noto Serif (each regular, bold, italic, bold italic) and Noto Sans Mono (regular, bold) come with the app as assets of `:core:fonts`, which the isolated engine can read too.
`tools/fonts/make_fonts.py` makes them from the project's published files, pinned by hash: cut to Latin, Greek and Cyrillic with marks, punctuation, currencies and common signs, without hinting and ligatures.
They add 1.06 MB to a download of 37 MB.
For every other script the engine goes on taking Android's fonts, which cover them all.

### Fonts people add

The Fonts screen in the settings adds fonts from files and removes them, with undo.

- **Only the isolated engine opens a font file** (`FontReader`), as fonts are programs with a long history of attacks.
  It writes the font anew with HarfBuzz: checked, without hinting programs and tables it does not know, the first font of a collection, a variable font at its default with outlines in one of the two formats PDF knows.
  A file is read past its first four bytes only if they are those of a font, as any file can be picked.
  The app keeps that copy and never the file itself.
- **Rights**: a font whose maker allows no embedding (`fsType` restricted, or bitmaps only) is refused with that reason, as text written in it could not go into a document.
- `ImportedFonts` (`:core:storage`) keeps them in private storage that is never backed up, named by the hash of their content, so the same font is there once.
  A font counts once its details are written, the last step, so an app stopped half way leaves nothing behind but a file that the next start removes.
- Names come from the font, so they are cut to 100 characters without control characters before the app shows them.
- There is no limit on size or number.

## What was considered

- **Embedding by name only**: small, but every reader then shows its own font.
- **Whole Noto fonts with every script**: more than 100 MB, for what Android has already.
- **MuPDF's own cutter with a fix**: its sources stay unmodified, and HarfBuzz's is the one browsers and fontTools' users rely on.
- **Showing each font's name in its own letters**: the app's process would have to load fonts of others, which only the engine does.

## How it is checked

- `TextFontsTest` (`:core:engine-mupdf`): text boxes and stamps in eleven scripts stay small, look the same in the saved file, and read as typed and are found by a search once flattened.
- `FontReaderContract` (`:core:testing`) on MuPDF in process and in the isolated engine: good fonts, collections, rights, unknown tables, files that are no fonts, and 220 cut off or damaged ones; `MuPdfFontReaderTest` also reads every font Android has.
- `ImportedFontsTest`, `FontsViewModelTest`, `FontsScreenTest` and `FontsEndToEndTest` for keeping, removing and undoing.
- `InteropFilesTest` writes a page in nine scripts, which `check-interop.py` compares in four readers and whose text Poppler and PDFium must read.

## Consequences

- A new way to write text goes through `Story`, or its letters must be collected as `text_fonts.c` does.
- After a MuPDF update, `TextFontsTest` says whether the functions wrapped still are the ones that write fonts.
