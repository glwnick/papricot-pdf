# ADR 0075: Removing hidden data

Status: accepted, 2026-12-26.

## Context

A PDF often holds more than its pages show: who wrote it and with what, scripts, attached files, layers that are switched off, small pictures of older pages, what apps keep for themselves, and whole earlier versions of the document.
Somebody who sends a document away wants to know what goes with it, and to take it out.
It must really be gone: a file that only no longer refers to something still holds it.

## Decision

### What is found

`HiddenData` names nine kinds: details, scripts, attachments, hidden layers, thumbnails, private data, earlier versions, comments and links.
`DocumentContents.hiddenData()` says how much there is of each, and the tool lists only what there is.
The first seven are chosen from the start.
Comments and links are seen on the pages, or felt, so they stay unless the reader chooses them.

### Removing is an edit

`DocumentEdit.RemoveHiddenData` takes the chosen kinds out in one journal step, so it can be undone until the document is saved, as any other edit.
`HiddenDataSweep` visits every object that can be reached from the trailer, once, and takes out entries by their names, wherever they are: a document may put metadata or a script in any dictionary.
A script that is followed by another action gives its place to that action, so a document that opened at a page still does.
Fields keep their values and looks; they no longer calculate.
The document's details are emptied in place, and `InformationReference` puts the trailer's reference to them right after an undo or redo, as MuPDF's journal does not follow the trailer.
After such an edit the viewer reads every page's fields, comments and links again, as scripts decide what a field takes.
An XFA form that is all there is to a document is left alone, as nothing would remain.

Links and comments go with their pop-ups, replies and descriptions for screen readers.
The pin of an attached file on a page goes with the file.

### Hidden layers

What a page draws only while a hidden layer is on is cut out of its content, not covered.
`hidden_layers.c` runs MuPDF's own sanitizing filter over the page, with one more rule: what is inside marked content of a hidden layer is not copied, neither the marks that name the layer.
A hidden shape goes with its outline, unless the outline also clips what is drawn after the layer; then it is kept, but not painted.
Text after a cut keeps its place, also where it is stretched or turned (`shown_text.c`, since ADR 0080), and forms and pictures that belong to a hidden layer are not referred to any more.
Layers that are shown stay layers.
A layer the content still asks about ("show this while that layer is off") stays, without its name, and switched off, or what depends on it would vanish or appear.

### Saving

A document that hidden data was taken out of is always written in full, without the objects nothing refers to (`savesWithoutRemains`), also when it is signed.
Appending would keep everything in the file, as an earlier version.
For the same reason earlier versions go whenever anything else does, and the dialog shows them chosen and fixed then.
Unsaved edits count as one more earlier version: a comment deleted a moment ago would stay in the file under what the save adds, though nothing else in the document is hidden.
Writing a signed document in full breaks its signatures, so the reader is asked first, as for organizing pages and protecting.

## How it is checked

`HiddenDataContract` runs on the fake, on MuPDF and through the isolated engine, against `hidden.pdf`, which has a marked text in every place there is.
`CorpusHiddenDataTest` takes the data out of the corpus files that have some; their pages must look and read the same.
`tools/corpus/check-sanitized.py` then searches the files with qpdf, in every object, used or not, for the marks and for entries that were to go, and compares the pages in Poppler.
Explained differences are in `sanitized-known-differences.tsv`.

## Consequences

- Text covered by a black box, white text on white and pictures cropped by a page are part of the page, and are not found: that is what redaction is for.
- Pictures lose the details PDF gives them, but not those inside a JPEG file, which readers of the PDF never show.
- A new kind of hidden place in PDF needs an entry in the sweep and a mark in `make_hidden.py`.
