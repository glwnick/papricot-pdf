# 81. PDF/A after changes

Date: 2026-12-27

## Status

Accepted

## Context

PDF/A is PDF made to be kept: fonts are embedded, colors are defined, and nothing outside the file is needed.
Offices ask for it, and a document says in its XMP metadata which part of the standard it follows.
The app changes such documents like any other, and a change can break what the metadata says without anybody noticing.

## Decision

The app keeps a document valid wherever the change itself is allowed, and does not refuse the others.

- **Text** is written with embedded fonts in every document.
  PDF/A-1 also wants a list of the characters in each embedded font (`/CIDSet`), which `text_fonts.c` writes for documents of that part only, as PDF 2.0 no longer knows it.
- **Details** go only into the XMP of a PDF/A-4 document, which may not have them in the information dictionary.
- **Numbers** stay below 32,767, the most PDF/A-1 knows: the space laid out text is given is no larger.
- **Pop-up windows** of notes have the print flag, which PDF/A-1 asks of every annotation.
- **Dated signatures** name all they draw in the resources of their own look.
  Their picture used to be in a group that found it in the resources around it, which only old PDF allows.
  MuPDF takes a stamp that names a single picture for that picture alone and draws it again without the date, so the picture has a second name instead.
- **Compressing** writes no packed objects into a PDF/A-1 document, as decided in ADR 0076.

`archivePart()` tells which part a document says it follows.

## What breaks it

| Change | Why |
| --- | --- |
| Highlights, highlighter, see-through shapes, pictures with a transparent background, in PDF/A-1 | The part allows nothing one can see through. |
| Polygons, clouds and marks for redaction, in PDF/A-1 | These annotations came to PDF later. |
| Photos with a newer color profile, in PDF/A-1 | The part knows only profiles of version 2. |
| Anything drawn in a document without a color profile for red, green and blue | The app draws in these colors, which are undefined there. Most documents have the profile. |
| Filling in a form whose own font is not in the file | Fields are written in the font the form names, so that they look as its author meant. |
| Removing details | That the document is made for archives is one of them. |
| Removing attachments, in PDF/A-4f | The part is for documents with files in them. |
| Taking out or flattening what a file belongs to, in PDF/A-3 | The file belongs to nothing afterwards. |
| Extracting pages | They are a new document that says nothing of itself. |

Protecting a document with a password breaks it too, as PDF/A allows no encryption.

## How it is checked

`CorpusArchiveTest` makes 50 kinds of change from annotations to a digital signature, to about 70 valid files of veraPDF's own collection, spread over all parts of the standard.
`tools/interop/check-archive.py` has veraPDF judge the originals and every result.
A file that was valid and no longer is fails the check, unless `archive-known-differences.tsv` names the change, the part, the rule and the reason; an entry that explains nothing fails it too.
With `--report` it prints how many files of each part stay valid after each change.

veraPDF is a development tool, fetched by `tools/interop/fetch.py`, and is not part of the app.

## Consequences

- With a color profile for red, green and blue in the document, no kind of drawing breaks PDF/A-2, 3 or 4.
- The app does not tell the reader when a change breaks PDF/A, and the metadata goes on saying what it said.
  A note in the app would have to know the rules of each part, which veraPDF needs hundreds of checks for.
- Defining red, green and blue in what the app draws would keep documents without a profile valid as well.
  They are rare, and every look the app or MuPDF writes would have to carry the definition.
