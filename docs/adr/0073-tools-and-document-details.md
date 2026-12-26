# ADR 0073: Tools, and the details of a document

Status: accepted, 2026-12-26.

## Context

What the app does with whole documents and several files grew into the menus: merging at home, splitting, pictures and flattening in the viewer.
The viewer's menu no longer fit a phone's screen, and home showed nothing of what can be done with a document that is not open yet.
More of the kind is to come: passwords, removing hidden data and making files smaller.

A PDF says its title, author, subject and keywords in two places: the document information dictionary, and XMP metadata, which PDF 2.0 prefers.
Where the two differ, readers disagree about which holds.

## Decision

### Tools

- **One list of tools** (`Tool` in `:core:ui`), each with an icon, a name and what it does, for home and the viewer alike.
- **From home, the bar's Tools button** opens a screen of its own (`:feature:tools`): what makes a new PDF starts at once; for the rest the reader picks the document first, which then opens with the tool started (`ViewerDestination.tool`).
  A tool starts once (`StartingTool`), not again when Android brings the screen back.
  One that has nothing to do in the document, as splitting a single page, is told in a message.
  Tools that need a form are listed only in a document that has one.
- **In the viewer, "Tools" in the menu** opens a sheet with those the document can take (`ToolCommands`); they left the menu itself.
- Back from a tool's document leads to the tools, where the reader came from.

### Details

- **`DocumentEdit.SetDetails` is one step** of the journal that writes both places, so undo takes back both, and kept unsaved edits hold it like any other.
- **Only what changed is written.**
  The rest of the dictionary stays, and the XMP is copied token by token (`XmpWalk`, `XmpCopy`) with only the changed properties left out and written anew; what other programs keep there stays as it is.
  XMP that cannot be read is replaced by new, and a document without any gets it.
- **Keywords are written as one text and one by one** (`pdf:Keywords`, `dc:subject`), since readers look for either.
- **The information dictionary is read first, and the XMP for what it does not say** (`DocumentSession.metadata`).
  The dictionary is read directly, as MuPDF's `getMetaData` cuts texts after 255 bytes, in the middle of a letter.
- **A text is held up to 10,000 characters** (`DocumentMetadata.MAX_TEXT`): a file may hold megabytes, which do not fit into a message between the processes.
  One that is longer and was not changed stays whole in the file.
- **XMP is untrusted**: it is read as a stream with Android's pull parser, never as a tree, and a document type declaration is refused.

## Alternatives

- **MuPDF's `setMetaData`** writes only the dictionary, and leaves XMP that says otherwise.
- **Dropping the XMP** would keep both places from disagreeing, but loses licenses, history and the mark of PDF/A.
- **A tab bar at home for tools** would give them a permanent place on a screen whose purpose is to open a document.

## Consequences

- A new tool is an entry of `Tool` and a branch of `ToolCommands`.
- After a signature, changed details count as `Details` (ADR 0062): the pages are what was signed.

## Tests

- Engine: `DocumentWideEditsContract` and `DocumentSavingContract` (one step, undo, every kind of file, in the fake, MuPDF and the isolated engine), `XmpPacketTest`, `DocumentDetailsTest`, `LongDetailsTest`.
- Screens: `ToolsScreenTest` (phone and tablet, a picker that stops the app, no picker), `DocumentToolsTest` (what is offered, starting once, the dialog, undo).
- End to end: `DocumentDetailsEndToEndTest` changes details from home to Hebrew, Arabic, Japanese and emoji texts; `tools/corpus/check-details.py` reads them back with pdfinfo and qpdf, in both places.
