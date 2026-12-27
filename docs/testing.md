# Testing

Nothing here runs on a server: every check runs on the machine of whoever changes the app.

```bash
scripts/doctor.sh                                  # what the machine needs, and how to get what is missing
python3 -I tools/corpus/fetch.py                   # once: the public PDFs tests read (tools/corpus/README.md)
python3 -I tools/interop/fetch.py                  # once: other PDF programs that check what the app writes
scripts/create-avds.sh && scripts/start-emulators.sh   # the emulators: a phone, and an Android 9 device with little memory
scripts/check-all.sh                               # everything that needs no device
scripts/check-all.sh --device                      # everything
```

The full run takes hours.
While working, run what the change touches: `./gradlew :feature:viewer:testDebugUnitTest detekt`, or one device test with `./gradlew :feature:viewer:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=NAME`.

## Kinds of tests

- **On the JVM** (`src/test`): logic without Android, with the fake engine of `:core:testing`.
- **Contracts** (`:core:testing`, names ending in `Contract`): the same tests for every engine, run on the fake, on MuPDF in the test's process and on the isolated engine of the app.
  A fake can only be trusted if it passes what the real one does.
- **On devices** (`src/androidTest`): screens with Compose's test rule, each with Android's accessibility checks on, and the engine.
- **End to end** (`:e2e`): the installed app, driven from outside as a person would, through Android's own file picker, share sheet and print dialog, and stopped and started again.
- **The corpus** (names starting with `Corpus`): 3,884 public PDFs, many of them broken on purpose, opened, changed, saved and opened again.
- **Other programs** (`tools/corpus/check-*.py`, `tools/interop/check-*.py`): Poppler, Ghostscript, PDFium, pdf.js, qpdf, veraPDF, pyHanko and pdfsig read the files those tests wrote; the app is never the only judge of its own files.
- **Hostile input** (names starting with `Hostile`): files and answers made to stop the app.
- **Benchmarks** (`:benchmark:*`, `docs/adr/0007-benchmarks.md`): against stored baselines and the targets of `PLAN.md`, section 7.
- **Rules** (`:tools:architecture-tests`): what modules may use, and that the tests this page names exist.

## A bug

1. Reproduce it in a test as close to what the person did as possible, and see it fail.
2. Fix it, and see the test pass.
3. If a file was the cause, make the smallest one that shows it, in the test itself or with a script in `tools/fixtures`; never add a file someone sent.

A test that fails sometimes is a bug as well, and is fixed at once, never run again until it passes.

## Adding a file to the corpus

Files are not kept in the repository: `tools/corpus/sources.json` says where they come from, and `tools/corpus/manifest.json` what each holds, with its checksum.
[tools/corpus/README.md](../tools/corpus/README.md) has the steps.
Where a program differs from the app for a good reason, the file is listed with that reason in the `known-differences.tsv` of the check that found it.

## What 1.0 promises, and the tests that prove it

One row for each feature `PLAN.md`, section 2, requires for 1.0 (P0).

### Reading

| Feature | Proven by |
|---|---|
| Opening from the picker, other apps, recents | `OpenPdfEndToEndTest`, `OpenFromFilesAppTest`, `SentDocumentsTest`, `ReopenRecentTest` |
| Encrypted documents, passwords | `DocumentEngineContract`, `CorpusEngineTest`, `CorpusProtectionTest`, `ViewerScreenTest` |
| Damaged documents repaired, with a notice | `DocumentEngineContract`, `RepairNoticeTest` |
| Continuous, single page, paging sideways | `LayoutModesTest` |
| Two pages with or without a cover, right to left | `LayoutModesTest`, `DocumentLayoutTest` |
| Pinch, smart zoom, fit width or page | `DocumentCanvasTest`, `SmartZoomTest`, `LayoutModesTest` |
| Sharp at any zoom | `DocumentEngineContract`, `DocumentCanvasTest` |
| Page thumbnails | `ThumbnailsPanelTest` |
| Table of contents, links | `OutlineAndLinksTest`, `LinksEndToEndTest` |
| Go to page, page slider | `PageNavigationTest` |
| Search with a list, match case, whole words | `SearchInDocumentTest`, `SearchEndToEndTest`, `DocumentEngineContract` |
| Selecting text, copy, share, other apps | `SelectTextTest`, `SelectedTextToOtherAppsTest`, `CorpusTextLayoutTest` |
| Night, sepia, own colors | `ReadingModesTest` |
| The place in each document | `RememberedPlaceTest`, `RememberedPlaceDeviceTest` |
| Bookmarks, also into the table of contents | `BookmarksTest`, `BookmarksEndToEndTest`, `DocumentWideEditsContract` |
| Printing, with or without annotations | `PrintEndToEndTest`, `PrintAnnotationsTest`, `DocumentPrintingContract`, `CorpusPrintingTest` |
| Document properties | `PropertiesSheetTest` |
| Volume keys, screen on, orientation | `ReadingOptionsTest`, `ReadingOptionsEndToEndTest` |

### Annotating

| Feature | Proven by |
|---|---|
| Highlight, underline, strikeout, squiggly | `MarkTextTest`, `CorpusTextMarkupTest` |
| Ink with pressure and palm rejection | `InkDrawingTest`, `InkMatchTest` |
| Shapes | `ShapeDrawingTest`, `ShapeMatchTest` |
| Text boxes and callouts | `TextBoxTest`, `DocumentEditingContract` |
| Notes with replies and status | `NoteTest`, `NoteMatchTest` |
| Erasing, selecting, moving, resizing, recoloring | `SelectAndEraseTest`, `AnnotationChangesContract` |
| Annotation list with filters | `AnnotationsPanelTest`, `AnnotationListEndToEndTest` |
| Undo and redo without a limit | `DocumentEditingContract`, `DocumentChangesTest` |
| Author's name from the settings only | `SettingsScreenTest`, `AnnotateModeTest` |
| Other readers draw all of it alike | `InteropFilesTest` |

### Forms

| Feature | Proven by |
|---|---|
| Text, checkboxes, radio buttons, lists, dates | `DocumentFormsContract`, `FillModeTest`, `FieldChoicesTest`, `CorpusFormsTest`, `FillFormEndToEndTest` |
| Calculations and checks, which can be turned off | `FormScriptsContract`, `CorpusFormScriptsTest`, `FormScriptsEndToEndTest` |
| Next field, keyboard | `FieldTourTest`, `TabOrderTest` |

### Signing

| Feature | Proven by |
|---|---|
| Signatures and initials drawn, typed or from a picture, kept sealed | `NewSignatureTest`, `SignatureVaultTest`, `SignatureVaultEndToEndTest` |
| Placed as an annotation or as part of the page | `SignByHandTest`, `SignByHandEndToEndTest` |

### Pages and documents

| Feature | Proven by |
|---|---|
| Moving, turning, deleting, copying pages | `OrganizePagesTest`, `OrganizePagesEndToEndTest`, `CorpusPagesTest` |
| Blank pages, pages of another PDF, pictures as pages | `InsertPagesTest`, `InsertPagesEndToEndTest`, `CorpusForeignPagesTest` |
| Extracting and splitting | `SplitDocumentTest`, `SplitDocumentEndToEndTest` |
| Merging PDFs, with their contents and links | `MergeFilesTest`, `MergeFilesEndToEndTest`, `NewDocumentContract` |
| Compressing, with an estimate | `CompressDocumentTest`, `DocumentCompressingContract`, `CorpusCompressionTest` |
| Password, limits, taking the password off | `ProtectDocumentTest`, `ProtectDocumentEndToEndTest`, `CorpusProtectionTest` |
| Title, author, subject, keywords | `DocumentToolsTest`, `DocumentDetailsEndToEndTest` |
| Removing hidden data | `HiddenDataDialogTest`, `HiddenDataEndToEndTest`, `CorpusHiddenDataTest` |
| Text on pages, with the reader's own fonts | `PageTextTest`, `TextOnPageEndToEndTest`, `FontsEndToEndTest` |
| Redaction, and finding what to redact | `RedactionTest`, `RedactionEndToEndTest`, `CorpusRedactionTest` |
| Pictures to PDF (JPEG, PNG, WebP, HEIC) | `MergeFilesTest`, `MergeFilesEndToEndTest`, `PicturePagesTest` |
| PDF to pictures | `SavePicturesTest`, `SavePicturesEndToEndTest` |

TIFF pictures are the one part of these rows that is not there: Android cannot read them.

### Files

| Feature | Proven by |
|---|---|
| Recents, favorites, search, incognito | `HomeScreenTest`, `RecentDocumentsTest`, `PrivacyEndToEndTest` |
| Any app that provides documents | `LentDocumentEndToEndTest`, `MediaStoreNameTest`, `SavedCopyEndToEndTest` |
