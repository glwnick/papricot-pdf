# ADR 0067: Copying pages between documents

Status: accepted, 2026-12-26 (Phase 4 task 4).

## Context

Inserting pages of another PDF, extracting, splitting and merging are all one thing: pages of one document written into another.
Read in the vendored MuPDF 1.28.6:

- `pdf_graft_mapped_object` copies whatever a page refers to by calling itself for each object, so a chain of a few thousand links ends the process, and it follows links, field parents and threads into pages that were not asked for.
- `pdf_graft_page` copies a page without its annotations, fields and links.
- MuPDF reads which layers are off once, so a hidden layer that comes with an inserted page would show; `layers.c` has them read again.
- A document made in memory keeps every stream it was given there until it is saved, so a merged book of scans would not fit.

## Decision

- **Two calls do it**: `DocumentSession.extractPages` writes chosen pages of an open document, with its unsaved edits, as a PDF of their own, and `DocumentEdit.InsertPages` puts all pages of such a file into another document as one step that can be undone.
  The document pages come from is open with its password already, and the file written has none, so no password reaches the edit or what is kept of it.
- **One way of copying** (`ForeignPages`) for both, which differ only in where objects go (`ObjectSink`): straight into a file (`PdfFileSink`), which holds one stream in memory at a time whatever the size, or into the open document (`DocumentSink`), inside its journal.
- **Objects are copied from a queue, each once**, so nothing depends on how deep they refer to each other, and fonts and pictures that pages share stay shared.
- **What belongs to other pages is a border that is not crossed**: a reference to a page, annotation, field, tag or thread that was not chosen becomes none.
- **A page takes only the fonts, pictures and other resources its content names** when it is extracted, as many documents list those of all pages for each.
  Any name in the content counts, so one too many may stay, but none that is used goes.
  A drawing may take what it does not have itself from the page or from the drawing around it, so a name it uses without defining it counts everywhere.
- **Links and outline entries come along when they lead to a page that does**, written as a place on that page; others go.
  An outline entry whose own page stays behind goes too, and those below it move up; a heading without a page stays while something is left below it.
- **Fields keep their name, unless the document has one of that name**: then the field at the top is renamed ("address 2.city"), so nothing is joined.
  Fonts their text is written in are added to the form's under a new name if theirs is taken by another font.
  Calculations are left out, as they name fields that may be missing, and so are scripts that are not the field's own; a signed field comes without its signature.
- **Layers keep their state**: one that was off is off.
- **Colors**: a page keeps the colors it was written in.
  What they are to look like in print (output intents) is said once for a whole document: a new file takes the first source's word, and a page put into another document is shown as that document says.
- **Left out**: tags, page labels, embedded files, scripts of the document, its title and author, and the private data of other apps.
- **Unsaved edits keep a copy of the inserted file** beside their log (ADR 0037), which goes with it.
  Several read the file and finish at different times, so it is a `SharedFile`, open until the last of them closed it.
- **Names of any bytes** are copied as they are: a dictionary's entry is found by its place (`dictionary_entries.c`), as the binding ends the process on a name that is no UTF-8.
- What was written is opened again and checked before it is called done, as after a save (ADR 0036).

## Consequences

- An inserted file is held in memory until the next save, as every edit is; merging whole documents therefore writes a new file instead.
- Extracted pages are not tagged, so a screen reader reads them in the order of their content, and text that only the tags give for what is drawn is not found in them.
- A form that leaves drawing its fields to the reader has them drawn when it comes into a document that does not.

## Tests

`ForeignPagesContract` runs on the fake, MuPDF in process and the isolated engine; `ForeignPagesTest` looks at what is written and left out: other pages' resources, hidden layers, protected documents, long chains and circles, and fields left to the reader to draw.
`CorpusForeignPagesTest` copies pages of every corpus file into a file and from that into another document, and compares their text and drawing; `tools/corpus/check-copied.py` checks both files with qpdf and Poppler.
What comes out different for a reason is listed in `copied-known-differences.tsv`, once for each of the two; anything else fails.
`HostileForeignPagesTest` inserts files that are not what they are said to be, go round in circles or are damaged at random.
`UnsavedEditStoreTest` covers the files kept beside the log.

## Alternatives

- MuPDF's grafting: see above.
- Copying the whole document and deleting the other pages: carries document scripts, embedded files and names of what was deleted, and reads a whole book for one page.
- Inserting from the other document directly: its password, or the file itself, which another app may only lend, would have to be kept for restoring unsaved edits.
