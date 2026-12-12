# ADR 0014: Page navigation: a page scroller, "Go to page" with page labels, and page keys

Status: accepted, 2026-11-29.

## Context

Phase 1 item 8 asks for ways to reach any page of a long document quickly: a draggable page scroller on the edge that shows the page number and a small preview while dragging, a "Go to page" command that takes a page number or one of the document's own page labels, and the keys Page Up, Page Down, Home and End.
It must show page 900 of the 1,000-page document within the open-to-page target for 1,000-page files (`PLAN.md` section 7, under 1 s), and TalkBack must be able to use the scroller.
Page labels ("iv" for a preface, "A-3" for an appendix) are defined by a PDF's `/PageLabels` number tree, which the engine API did not expose.

## Decision

- **Page labels come from the engine as ranges, and are formatted in the app.**
  `DocumentSession.pageLabels()` returns `PageLabels` (`:core:model`): the ranges the file lists (first page, style, prefix, start), normalized, with formatting and lookup in plain Kotlin.
  The MuPDF engine reads the number tree itself (`PageLabelTree`), because MuPDF's bindings only label a loaded page, which would load every page of a long document.
  Labels are formatted exactly as MuPDF formats them (`pdf_page_label`): a start below 1 counts as 1, pages before the first range have their numbers, and a label is cut after 99 characters, as MuPDF's buffer cuts it.
  The tree comes from the file, so it is read defensively: a node reached twice is read once, depth (32) and entries (100,000) are bounded, entries that are not what the specification says are skipped, and a broken object ends the reading with the ranges read so far.
  Two ranges for one page keep the later; unsorted entries are sorted (MuPDF's lookup assumes sorted entries and gives inconsistent labels otherwise).
  Labels are a convenience, so they are never reported as damage: a document whose labels cannot be read is numbered.
  The reply crosses binder as parallel arrays, at most 128 KB, so a hostile file cannot exceed binder's transaction limit and look like an engine crash; larger label sets are left out.
- **The viewer reads labels right after the first view**, like the remaining page sizes, so they never delay the first page.
  Captions say "Page 4 of 20", or with a label that is not the page number "iv (4 of 20)", in the top bar, the scroller and TalkBack's page state; the label keeps its own direction inside a sentence of the other (`BidiFormatter`).
- **The page scroller** is a thumb on the end edge of the canvas: an 8 by 48 dp pill in the page margin, in `outline` (`primary` while dragged), with a 48 by 56 dp touch target excluded from the system back gesture.
  Its position is how far the camera is through the document's scroll range, and dragging it points at the page `currentPage` would be with the camera there, so the first and last positions are the first and last pages and the thumb's place at rest points back at the page on screen.
  It shows with the viewer's bars, and while the document moves (down, or across in paged flow) and for 1.5 s after, so it can be grabbed mid-fling; it fades in and out in 150 ms.
  For TalkBack, one step goes to the next page in that direction, or to the next row if that page is beside the current one (`pageToTurnTo`), where the document would not move.
  The page the reader went to stays the current page until they move the document (ADR 0020), so a step never leaves the reader stuck, also where several pages are on screen.
  While dragged, a bubble beside the thumb shows a preview of the page and its caption; the document does not move until the thumb is let go, then goes to that page.
  So a drag across 900 pages renders nothing for the pages it passes, and the reader still sees where they are going.
  The thumb is drawn from a hardware bitmap (as icons are, ADR 0013), since it is on the first frame of a document whenever the bars are.
- **Previews render one at a time** (`PagePreviews`): while one renders, only the newest page asked for waits, so a fast drag queues no work for pages already passed and the engine is at most one page behind the finger.
  The last eight previews are kept, a few hundred kilobytes each; letting go stops the render, so it does not compete with the page the reader chose.
  While the finger keeps moving faster than pages render, the bubble shows blank paper of the page's shape (docs/design.md section 7), not an older page under a newer caption.
- **Going to a page** places the page's top below the bars with the gap between it and the page before centered on the bars' edge.
  The page gap is twice the paper shadow's room, so the page before, shadow and all, stays under the bars.
  It keeps the zoom and the horizontal position, and moving the document hides the bars as any move does.
  Each jump is a trace section (`Papricot.goToPage`) from the request until the view with that page is drawn.
  The viewer's trace sections now use AndroidX tracing, which writes them on Android 9 as well; it was already in the app through Compose, and it was updated to 2.0.5 (2026-11-29), the version lint requires once it is declared.
  The view model gets its tracer with its dispatchers (`ViewerRuntime`), so JVM tests trace nothing: AndroidX tracing's Android 9 fallback cannot run against Android's stub classes there.
- **"Go to page" is a dialog** opened from the top bar's new overflow menu (the menu's first item).
  The field takes a page number, or a label, which wins where it looks like a number ("5" is the page labeled 5); below the field it says where the input goes ("iv (4 of 20)"), the range when empty, or that there is no such page, each on one line so the dialog does not change height while typing.
  Labels need letters, so the number pad is used only when labels are page numbers.
  The field asks for focus once it is placed: a request made as the dialog composes comes before its content is attached and is lost, and then the keyboard does not come up (found on the emulator; the window-focus flag Compose offers never turns true inside a dialog).
- **Keys**: Page Down and Page Up scroll 90% of the space between the bars, Home and End go to the start and the end, from anywhere on the viewer (the canvas or a bar button), and hide the bars like any move.
  So that keys work before the reader moves focus, the canvas takes focus when it appears; its focus line shows only while a keyboard is in use.

## Alternatives considered

- **Labels through MuPDF's `Page.getLabel()`**: exact by definition, but it loads every page, which for a 5,000-page document is seconds of engine time for a caption.
- **A scroller that moves the document while dragging**: the usual Android fast scroller, but every page passed would be laid out and rendered for nothing; the preview shows where the reader is going for one small render at a time.
- **A scroller mapped by page index** (each page an equal share of the track): simpler, but in a document of mixed page sizes the thumb would not match the scroll position, and grabbing it would jump.
- **Showing the latest preview rendered while the finger moves**: livelier, but its caption would name a page it does not show.
- **"Go to page" inline in the top bar** instead of a dialog: no new window, but the bar is hidden while reading, and an inline field there would crowd the title on phones; a dialog with one field is the common pattern and works with every input method.

## Findings

- Going to page 900 of the 1,000-page text document through the menu and the dialog (`GoToPageBenchmark`, median of 20, request to the view drawn): 34 ms on the phone emulator and 64 ms on the Android 9 emulator, against the 1 s target (56 and 104 ms while the emulators still rendered in software).
- Warm opens on Android 9 read up to 16% slower in one gate run; alternating runs from fresh boots showed it was the emulator, not this change: tracing 2.0.1 and 2.0.5 gave the same times, the warm text open was level with its baseline, and the home screen, which this change does not touch, was as much slower as the rest.
- The 57 corpus files that qpdf finds valid and that mention page labels are labeled by the engine exactly as MuPDF labels their loaded pages (first 64 pages each); page labels of all 3,866 corpus files are read through the isolated engine without an error or a hang.

## Verification

- `PageLabelsTest` (formatting as MuPDF does, bounds, normalization, lookup in both directions), `GoToPageTest` (labels before numbers), `DocumentCanvasStateTest` (jumps, page keys, progress), `PagePreviewsTest` (newest request wins, stopping, damaged pages), `ViewerViewModelTest` (labels after the first view).
- Engine contract: page labels of `smoke.pdf` (numbers) and `page-labels.pdf` (written by `tools/fixtures/make_page_labels.py`: a nested tree, an indirect label and a UTF-16 prefix), on the fake, MuPDF in process and the isolated engine.
  `PageLabelTreeTest`: the fixture and the corpus labeled as MuPDF labels them, and hostile trees (a cycle, junk entries, unsorted entries, 40 levels, a missing object).
  `CorpusEngineTest` reads the labels of every corpus file.
- `PageNavigationTest` (Android 17 and Android 9): "Go to page" with a number, a label and the keyboard's Go key, and with no such page; dragging the scroller shows the target page in the bubble without moving the document and goes there when let go; the scroller shows with the bars and while moving; TalkBack's scroll forward on the scroller node in the real accessibility tree turns one page; page keys from the start without touching anything, and while a bar button has focus (keys sent through Android's input system).
- Screenshots reviewed: phone light and dark, 200% font, right-to-left, tablet portrait and landscape, Android 9 light and dark; rest, dragging, menu and dialog in each.

## Consequences

- The overflow menu exists now; later commands (search, document properties, print) join it.
- The thumbnails panel (item 14) can reuse `PagePreviews`' approach for low-priority renders, and the outline (item 15) goes to pages with `DocumentCanvasState.goTo`.
- The outline reply has no size bound yet; it gets one with item 15, as the labels reply has.
- Beside the thumb, a counter says the current page while the scroller shows (`docs/adr/0034-page-counter.md`).
