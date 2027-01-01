# ADR 0071: Pictures to PDF

Status: accepted, 2026-12-26.

## Context

People photograph receipts, letters and notes, and are asked for one PDF.
Photos are large, lie on their side with a note that says so, and carry where and when they were taken.

## Decision

- **The screen of merging, for pictures only** (`OutputKind`, ADR 0070): the same list, order, picker, progress and way to stop, so there is one thing to learn and one to maintain.
  One picture is enough, and what is no picture is left out and named.
- **Reached from home's menu and the share sheet**: one picture or several sent to the app become a PDF, while pictures sent together with PDFs are merged.
  The app still does not offer to open pictures.
- **The pages** (`PictureLayout`): A4 or Letter, whichever is used where the reader is, or the shape of the picture; paper lies as each picture does unless the reader fixes it; no margin, a quarter of an inch or three quarters.
  A page of the picture's shape is as long as A4 paper, as pixels say nothing of a size on paper and what cameras claim makes pages of a meter or more.
- **The pictures themselves** are written as for inserted pages (`PicturePages`, ADR 0068): a JPEG's own data without loss where it fits, turned by its orientation; anything else is decoded, and made smaller only where the device's memory asks for it.
- **Nothing else of the picture is kept**: place, time and camera stay out of the PDF.
- **Written without the engine, checked with it**: the app writes the PDF picture by picture, and the engine opens it before the reader's file is touched.
- **Thumbnails** say which picture is which, as camera names do not; two at a time are read, at their small size.

## Alternatives

- **TIFF** cannot be read by Android.
  MuPDF has a reader for it, which this build leaves out with all other formats that are not PDF; adding it means new native code to keep safe, a new engine call and a larger app, so 1.0 goes without it (decided 2027-01-01).
- **A screen of its own** would repeat the list and its handling of files that other apps lend.

## Consequences

- The layout chosen is kept while the screen is, also after Android stopped the app, and not from one time to the next.

## Tests

- JVM: `PictureLayoutTest` (every size, direction and margin with ordinary and extreme pictures).
- Devices: `PicturePagesTest` (JPEG, PNG, WebP and HEIC, orientation, transparency, huge pictures, no place in the PDF, thumbnails), `MergeFilesTest` (options, one picture, what is no picture or gone, stopping), `SentDocumentsTest`.
- End to end: `MergeFilesEndToEndTest` shares two pictures through Android's share sheet; `tools/corpus/check-organized.py` checks that they fill pages of their shape.
