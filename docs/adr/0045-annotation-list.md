# ADR 0045: Annotation list

Status: accepted, 2026-12-17 (Phase 2 task 11).

## Context

`PLAN.md` asks for a panel that lists every annotation of a document by page, with its type, color, author and text, filtered by type and author, which goes to an annotation when it is chosen.
Review tools have one: a reader goes through a reviewed file comment by comment.
A document can have thousands of annotations over thousands of pages, and the engine reads them a page at a time (`DocumentSession.annotations`, ADR 0035), loading each page.
Reading them must never delay the pages on screen, as the thumbnails and the search do not (ADR 0020, ADR 0022).

## Decision

- **A side panel**: "Annotations" in the bar's menu opens a `SidePanel` (ADR 0021) in the three places the other panels take, after the bookmarks.
- **Read when the panel first opens**, so the list costs nothing to a reader who never opens it, then page by page from the reader's page to the last and then from the first, each page only once the pages on screen are drawn (`PageRenderer.awaitView`), as the search goes.
  The rows are always in the document's order; rows read later for earlier pages come in above, which leaves the rows on screen where they are.
  A panel that closes stops the reading, and the pages read are kept: opening it again goes on from where it stopped.
  The list is kept with the document (`DocumentContents`), so it survives turning the device.
- **What each row says**: the annotation's color as a swatch (a shape or text box with a fill shows the fill in a ring of its border color, as it is drawn; an empty ring for kinds that have no color), its text, its type and author, and its page.
  A row of an annotation without text names its type first.
  Notes are listed with their thread (ADR 0043): replies and statuses are no rows of their own, the note's row says how many replies it has and its status.
  Within a page, rows go from top to bottom, then from the start of the line, as people read a page.
  Each row keeps only what it shows (`ListedAnnotation`), not the annotation's points, so a long list stays small.
- **Filters**: a chip for the type and one for the author, each a menu of the values found so far with their counts, in the order of the reader's language ("No author" last), one chosen at a time; a chip shows only when there is more than one value to choose from.
  Annotations without an author are "No author".
  A line above the list says how many there are, how many of them the filters show, and while the reading goes on, that more may come.
- **At most 10,000 rows**: a document with more says the list shows the most it holds, as the search stops at its limit.
- **Following edits**: `DocumentChanges` keeps, for each page, the step at which it last changed (`PageVersions`), and the list reads again only the pages changed since it read them; a step that names no page changes them all.
- **Going to one**: a tap brings the annotation into view (`PageView.Around` its bounds) and marks it with the frame of the current search match for a few seconds (`PageMarks`), closing the panel where it covers the document.
  The list opens at the first annotation of the page the reader is on, or after it, once it is read, unless the reader scrolled first.

## Alternatives considered

- **Reading every page in one engine call**: fewer calls through binder, but a long document would hold the engine for seconds while the reader waits for the page they went to.
- **Reading the list when the document opens**: it would cost every reader the time and memory, most of whom never open it.
- **Rows for replies**: a thread's replies are read in the note's sheet (ADR 0043); listing them as rows of their own would bury the notes they answer.
- **Several types or authors at once**: menus of check boxes are harder to read and to use with TalkBack, and one review is mostly gone through by one reviewer or one type at a time.

## Consequences

- A document whose annotations the engine cannot read on a page (damaged) lists none for that page and goes on.
- The list's text is the annotation's own (`/Contents`); the text a highlight marks is not shown, which would read every marked page's text.

## Tests

- `DocumentAnnotationListTest` on the JVM, with the fake engine: the order of pages (from the reader's) and rows, waiting for the pages on screen before each page, threads folded into their notes, filters and their counts, reading again only the pages an edit changed, stopping and going on, and the limit.
- `AnnotationsPanelTest` on devices: the panel in its places, the rows of `annotations.pdf`, the filters, a tap that goes to an annotation and marks it, and an edit that the list follows.
- `AnnotationListEndToEndTest` in the real app and engine: qpdf's `overlay-copy-annotations.pdf` from the corpus (80 text boxes and attachments on 16 pages) listed whole and filtered, and a document written on the device with 5,000 annotations on 500 pages listed whole while the pages on screen are drawn and a jump to another page draws it.
