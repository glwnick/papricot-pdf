# ADR 0027: Document properties

Status: accepted, 2026-12-07 (Phase 1 item 21).

## Context

Phase 1 item 21 asks for a sheet with a document's title, author, subject, keywords, creator, producer, dates (readable, in local time), PDF version, page count and size, file size, encryption and permissions.
The engine already reported the information dictionary as written (`DocumentMetadata`, dates in PDF's own syntax) and the page count; it did not report the version, the encryption or the permissions.

## Decision

### In the engine

- **`DocumentInfo` gained `version` (`PdfVersion`, null if the engine does not know it) and `security` (`DocumentSecurity`)**: the encryption (`Encryption`: AES, RC4 or unknown, with the key length when known), and the uses the document denies to the reader who opened it (`DocumentPermission`: print, print in high quality, copy, accessibility, edit, annotate, fill forms, assemble; PDF 32000-2 table 22).
  Opened with its owner password, a document denies nothing.
  They cross the process boundary as plain numbers in `OpenReply` (the denied permissions as one bit each), and an unknown method or permission number from the engine process is read as unknown or ignored, never trusted.
- **MuPDF reads the version from `PDFDocument.getVersion()`** (17 for 1.7) and the encryption from `getMetaData("encryption")`, whose text ("Standard V4 R4 128-bit AES", or with streams and strings named apart) is parsed; text that does not match is an unknown method, never an error.
- **Permissions are read from the file's `/P` flags and from `hasPermission`, and a use is denied only when both deny it.**
  The binding's `hasPermission` returns `pdf_has_permission`'s `p & flag` as a `jboolean`, a byte, so every flag above bit 8 (fill forms, accessibility, assemble, high-quality printing) reads as denied whatever the file says (`platform/java/jni/document.c`, `source/pdf/pdf-crypt.c`).
  `/P` alone would not do either: `hasPermission` is what knows that the owner password unlocked everything (`access & 4`).
  So the flags say what the file denies, and `hasPermission` (which is right for the low bits and for the owner) lifts it for the owner.
  Only an integer `/P` counts, as for MuPDF, which takes any other value as allowing everything (`pdf_new_crypt`); such a file then opens only with its owner password, which grants everything anyway.
- **A document with only an owner password opens without asking, restricted**: MuPDF does not ask for a password it does not need, and a password given anyway is ignored, so the owner cannot unlock such a file in this app; that waits for editing (Phase 2), which is where the restrictions would matter.
- **The contract checks it all on two new fixtures** written by `tools/fixtures/make_properties.py` with qpdf (deterministic with `--static-id --static-aes-iv`): `properties.pdf`, PDF 1.6, three pages of two sizes, every information field (UTF-16 and PDF's own encoding, right-to-left and CJK letters, a long title, dates in two time zones), 128-bit AES with only an owner password denying all but accessibility; and `properties-protected.pdf`, the same with a user password too, which opens with either and with the owner's denies nothing.

### In the viewer

- **"Properties" at the end of the bar's menu, before "Open another", opens a bottom sheet** like the page layout and reading mode sheets: only fully open, scrolling when it does not fit.
  The top bar now takes one `onPanel` for everything its menu opens, instead of a callback each.
- **Three sections**: Document (title, author, subject, keywords, created, modified, the app that made it as "Made with" and the one that wrote the PDF as "Converted to PDF with"), File (name, size, PDF version, pages, page size) and Security (encryption, and restrictions when encrypted).
  A field the document leaves empty is left out, and a section with nothing in it too.
- **Each row is a label over its value**, read by TalkBack as one; values can be selected and copied.
  Values from the document keep their own text direction, aligned to the start of the sheet, as the document's text does everywhere (docs/design.md section 10).
- **Dates are shown in the reader's own format and time zone** (`DateUtils`, which follows the 24-hour setting), with the time when the file gives one.
  `PdfDate` reads `D:YYYYMMDDHHmmSSOHH'mm'`, everything after the year optional, and time zones written without or with other apostrophes, as many files do; a date without a time zone is taken as one in the reader's (the standard leaves it unknown); one that is not a date is shown as written.
  A date says no more than the file does: a year alone is shown as the year, a month as the month and year (ICU skeletons).
  A date without a time of day keeps its day whatever time zone it names: midnight at +14:00 would otherwise be the day before almost everywhere.
- **The file size** is given as Android writes sizes, with the exact bytes ("2.63 kB (2,629 bytes)"); under 1,000 bytes only the bytes.
  It comes from the source the document was opened from, so it is the size of the file as read.
- **The page size is the one of the page the reader is on**, in millimeters or, where the locale measures in inches (ICU's measurement system), in inches, with its name when it is a standard paper (A3, A4, A5, Letter, Legal, Tabloid, within 1.5 mm in either orientation); when pages differ in size, a note says so and which page the size is of.
  Only sizes read from the document count (`ShownDocument.readSizes`), never the estimates the layout uses for pages not read yet or too damaged to load: such a page's size is "Not known", and the note compares the sizes read, so it may appear moments after the sheet on a long document.
- **Restrictions are named one a line** ("No printing", "No copying text or images"...); high-quality printing only when printing itself is allowed, and never accessibility, which PDF 2.0 tells readers to allow regardless, as this app does.
  This app does not enforce the other restrictions while reading: copying selected text works in any document, as in most readers; editing (Phase 2) will decide how it respects them.

## Alternatives considered

- **Permissions from `hasPermission` alone**: wrong for half the flags, as the contract test showed (fill forms, assemble and high-quality printing all read as denied on a file that allows them).
- **Permissions from `/P` alone**: wrong for a document opened with its owner password.
- **A JNI fix of our own for `hasPermission`**: the flags and `hasPermission` together give the right answer with the bindings as they are (ADR 0002 keeps them unmodified); an upstream report is worth sending.
- **A dialog**: the design keeps dialogs for decisions; a sheet shows the document behind it and scrolls.
- **Every permission with "Allowed" or "Not allowed"**: eight rows that say little for most documents; naming only what is denied reads faster.
- **The size of the first page**: the page the reader is on is the one they ask about, and for most documents it is the same.

## Consequences

- An owner-only document stays restricted in this app; it does not matter until editing.
- The sheet shows what the file says about itself, which may be wrong or misleading (a title from another document, a made-up producer); it is labeled as the document's own text, not checked.

## Verification

- Engine contract (`DocumentEngineContract`, on the fake, MuPDF in process and the remote engine): the properties fixture's metadata, version, security and page sizes; with the user password the restrictions, with the owner password none; an unencrypted document denies nothing; the protected smoke document reports its encryption.
  The contract found the binding's `hasPermission` bug.
- Engine process boundary (`HostileEngineTest`): a version, encryption method, key length or permission bits the engine process makes up are read as unknown or ignored.
- JVM (`EncryptionDescriptionTest` in `:core:engine-mupdf`): MuPDF's encryption descriptions, including streams and strings named apart and unknown ones; (`DocumentPropertiesTest` in `:feature:viewer`): dates with time zones in their usual spellings, without a zone or time, and what is not a date; paper names in either orientation; equal page sizes; which restrictions are named.
- UI, on devices (`PropertiesSheetTest`): every field of the properties fixture, dates in local time, size, version, pages, page size with the note that sizes differ, encryption and restrictions, and Back closes it; a plain document leaves out what it does not have and shows a date it cannot read as written; a date without a time of day at +14:00 keeps its day, and a year alone is shown as the year (both failed before the fix); a page too damaged to load has no size of its own (failed before: it showed its neighbor's).
- Screenshots reviewed: light and dark, right to left, 200% text, tablet, and Android 9.
