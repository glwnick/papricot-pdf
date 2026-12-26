# ADR 0072: PDF to pictures

Status: accepted, 2026-12-26.

## Context

A page is often wanted as a picture: for a chat, a website or a form that takes nothing else.
Pages may be of any size, and at a printer's resolution a large one has more pixels than a phone has memory for.

## Decision

- **"Save as pictures" in the viewer's menu** (`PicturesDialog`): the page on screen, all, or those named; JPEG or PNG; 150, 300 or 600 dots per inch; into a folder, or to another app.
- **Drawn by the engine as on screen**, with annotations and what forms hold, and without the reader's own colors for reading.
  Each page is drawn while edits wait, so no picture shows half of one.
- **In strips of 16 MB** (`DocumentSession.draw`), written as they come by encoders of our own (`PngEncoder`, `JpegEncoder`), so a page of any size takes the same memory.
  Android's encoders need the whole picture first.
  The JPEG is baseline, of quality 92 with full color resolution, as halved colors blur the edges of colored text, and has the standard's own tables, so it is a little larger than Android's.
  PNG tries three filters on each row.
- **A picture has at most 65,535 pixels across and down**, which is all a JPEG can say; a page beyond that, more than 2.7 m long at 600 dots per inch, gets fewer dots per inch, and the file says how many.
- **Files are written by what splits documents** (`PageExport`, ADR 0069): whole or not at all, never over another, with progress and a way to stop.
- **For another app, the pictures are made in the app's cache**, all of them or none, and lent through a `FileProvider` that knows that one folder (`SharedFiles`).
  The app they go to may take its time and never says when it is done, so they stay for a day and are removed at the next start or share after that.
  "Delete all data" removes them at once.
- **At most 500 at once to another app**: Android passes the addresses in one message of limited size, and the app would crash beyond it.
  More can be saved into a folder.

## Alternatives

- **Android's encoder with the whole page in memory** would fail for a poster on exactly the phones with little memory, or need a second way for them.
- **MuPDF's writers** also want the whole page for JPEG, and would run in the engine, which has no file to write to.

## Consequences

- A page of 34 million pixels takes about 1.5 s on the emulators, and the app stays below 80 MB.
- Other tools may share files through `SharedFiles`.

## Tests

- Devices: `PictureEncoderTest` (every pixel of a PNG, how close a JPEG is, odd sizes, strips), `SharedFilesTest` (what can be read, for how long), `PageExportTest` (sizes, strips, all or none), `SavePicturesTest` (the dialog, what is lent).
- End to end: `SavePicturesEndToEndTest` saves three pages into a folder and shares two with another app; `tools/corpus/check-pictures.py` compares them with Poppler's drawing.
