# ADR 0080: Redaction

Status: accepted, 2026-12-27.

## Context

People black out names, numbers and faces before they pass a document on.
A black rectangle over a text is not enough: the text is still in the file, and anyone can copy it out.
What was marked has to be gone from the file, wherever the file holds it, and what lies beside has to stay as it was.

MuPDF can redact a page, but it was not made for this promise.
It leaves what forms and patterns draw when another place shows them too, drops whole lines and shapes or keeps them whole, blackens pictures by their pixels only when they are not masked, and says nothing of fields, notes and titles that repeat the text.
Its content filter also moves what follows a letter it takes out of a stretched, turned or widely set line.

## Decision

### Marks, then one edit

A mark is a Redact annotation, as in other programs, so marks made elsewhere can be applied here and the other way round.
It is black where it says no color, and what it says to write over the area (`/OverlayText`, `/RO`) is not written.
`DocumentContents.pendingRedactions()` counts the marks and their pages, and with `withTitles` also the titles that repeat what is under them, which takes reading every marked page.
Only the question before the marks are applied asks for the titles; every save asks for the number alone (ADR 0082).
`DocumentEdit.ApplyRedactions` applies them all in one journal step.
Until the document is saved the step can be undone, as any other; the save that follows writes the document in full, without the objects nothing refers to, also when it is signed (ADR 0075).

### What a page draws

`redacting.c` goes through the content of the page twice with MuPDF's own processor: once to find what lies under a mark, once to write the content without it.

- A letter goes if any of what it paints lies under a mark, but for a sliver at its edge.
  The letters after it keep their place (`shown_text.c`).
- Shapes, lines and the shapes that clip are cut along the edge of the mark (`cut_paths.c`), so the rest of a table's line stays.
  What surrounds a mark on every side is the page's background and stays whole: under the mark it looks as it does beside it.
- Pictures lose the samples under a mark, and their masks do too (`pictures.c`).
  A sample that is larger than two points goes only if next to nothing of it can be seen beside the marks.
  A picture that cannot be read goes whole, as does a gradient made of a net of colors.
- Forms, patterns, masks and the letters of fonts that are drawn by content are gone through where they are drawn, and what changes is a copy for that place.
  A form that another page shows too stays there.
  One that does not say how large it is (no `/BBox`) counts as under every mark of its page: MuPDF draws nothing of it, but other readers draw all of it.
- Words that stand for what is drawn (`/ActualText`, `/Alt`), in the content and in the structure, go with it.
- The area is then painted in the mark's color.

### What else holds it

`Redactions` takes the rest out in the same step:

- Annotations with anything under a mark, with their pop-ups and all answers to them.
- A field under a mark loses its value everywhere, as other places of the field show the same.
  The XFA version of a form goes, unless it is all there is to the document.
- Text added to the page becomes part of it first, so a mark reaches it.
- `RedactionRemains` empties the pictures, forms and patterns that are drawn nowhere any more, though some list still names them, and the pages' old content, which an app may refer to under a name of its own.
- If asked, the titles of the outline and the document's details lose what repeats a marked text.
  `RedactedWords` looks for whole marked texts, and for the words of short ones, so "Smith, John" goes with "John Smith".
  Both the letters drawn and the words that stand for them are looked for.
- If asked, kinds of hidden data (ADR 0075) go in the same step.

The same words elsewhere in the text stay: a reader marks them by searching for them.

## On screen

"Redact" is a tool of Edit mode (ADR 0079), which `Tool.Redact` starts; `PageRedaction` marks, goes through the marks and applies them.

- **Marking.** Dragging over text or across an area, whole pages by their numbers, and `RedactionFinder`, which finds words, email addresses, phone numbers and card numbers on every page.
  What it finds is listed with the words around it, and the reader leaves out what is not meant, before anything is marked.
  `RedactionPattern` finds rather too much than too little; card numbers have to pass their check digit, and a number is also found where it goes on in the next line, unless it is whole before and a word follows, as in a date.
  Many marks are one step to undo (`DocumentEdit.MarkForRedaction`), and a mark on a whole page reaches what is drawn beside it too.
- **Looking through.** A bar over the tools counts the marks and goes from one to the next; TalkBack reads the words under each, there and on the page.
- **Applying.** The dialog says that a save makes it final and suggests a copy.
  It offers the titles with the same words, and hidden data of kinds nobody misses, chosen beforehand; a document too damaged to look for hidden data in is redacted without.
- **Marks not applied.** They hide nothing, so `UnappliedMarks` tells the reader before a save, a copy, printing, extracting, splitting, pictures, compressing, protecting and signing.
  Going on is accepted until more is marked.
- **Signatures.** Marks change the pages, so a signed document asks first, and a certified one refuses.
- **What the app keeps.** Once something was taken out, the texts, the search and the page previews are read again, and the next save takes the document's old thumbnail off the list of recent documents before it draws a new one.

## How it is checked

`RedactionContract` runs on the fake, on MuPDF and through the isolated engine, against `redact.pdf` (`tools/fixtures/make_redact.py`), which has a marked text in every way a page can show one, next to one that has to stay.
`CorpusRedactionTest` marks three words and an area on a page of every corpus file: no letter may be left there, and the rest has to look as it did.
`tools/corpus/check-redacted.py` then searches the files with other programs.
Of `redact.pdf` nothing marked may be in any object of the file, used or not.
In the corpus files PDFium and Poppler must read nothing under a mark, PDFium must draw nothing there once the black areas are taken off again, and a marked word the original has once must be nowhere in the file.
What the check finds that is explained is listed in `tools/corpus/redacted-known-differences.tsv`.
`RedactionEndToEndTest` redacts the same file through the app's screens, with one more word it searches for, and the check looks for that one too.
It was seen to fail on the unredacted `redact.pdf`, on an original in place of a redacted file, and on a file whose text was only painted over.

## Consequences

- A letter that a mark only touches goes whole: a mark takes a little more rather than a little less.
- Flattening leaves marks as they are, since a mark drawn into the page would be seen and hide nothing.
- A picture inside a page's content that is packed with LZW is written with room for the code that ends it (`inline_pictures.c`): without one PDFium lost the rest of the page.
- Text drawn as shapes, or in a picture, is not found in titles, as nobody reads it.
- What a document says of itself under other names (an attached file, a script) is only taken out when asked for; the app suggests it when the marks are applied.
