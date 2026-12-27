# ADR 0022: Search

Status: accepted, 2026-12-04 (Phase 1 item 16).

## Context

Phase 1 item 16 asks for full-text search that streams its results, can be cancelled, marks what it finds on the pages and lists it, goes to the next and previous match, and can match case and whole words.
First results must be there within 500 ms on the 1,000-page document (`PLAN.md` section 7).
The engine does one thing at a time, so a search must not keep it from drawing the pages the reader looks at.

## Decision

### In the engine

- **`DocumentSession.search` takes a page and a `SearchQuery`** (text, match case, whole words) and returns a `SearchHit` for each match: an area for each line it covers, and an excerpt of the text around it.
- **MuPDF does the matching** (`PageSearch`), which knows ligatures, accents written as characters of their own, and words hyphenated over two lines.
  Without "Match case", accents make no difference either.
- **The text of a page is gone through once more only if the page has a match**, for the words around it and for whole words.
  Whether a match is whole words is up to Android's ICU, which knows languages that write no spaces.
  Only the text near a match is copied for its excerpt: copying the paragraph each time took 54 seconds on one of 67,000 characters.
- **The areas of letters that follow each other to the left are joined** (`PageSearch`): MuPDF does so only to the right, which gave Hebrew and Arabic matches an area for each letter.
- **At most 10,000 matches per page, in as many replies as they need**: one reply holds about 700, and a dense page has more for a single letter.
- **`StructuredText.search` is not used**: it would need only one extraction, but its binding in MuPDF 1.28.6 crashed the process on the first match (it called `toArray(T[])` without the argument; 1.28.7 has it right).
  `Page.search` works and extracts the text the same way.

### In the viewer

- **One page at a time, from the reader's page to the end, and then from the start** (`DocumentSearch`).
  The first match is the first from where the reader is, not the first of the document, and the engine is free for other work between two pages.
- **Before each page, the search waits until the pages on screen are drawn**, so scrolling stays as fast as without it.
- **A changed search starts again from where the reader first searched only while they are still where the search took them** (`SearchStart`).
  Where they went on their own, by next and previous, the list or any other way, it goes on from there.
- **A first match that is found late does not move a reader who went on reading**: it is marked and counted, and next or previous goes there.
- **A new query cancels the old one at once, and starts 150 ms after the last letter.**
  The old results stay until there is something new to show, or 400 ms have passed, so nothing flickers while typing.
- **It stops at 10,000 matches** and says so with a plus sign; nobody goes through that many, and it keeps the memory bounded.
- **The search belongs to the document**, so it goes on when the device is turned.
  After the system ended the app's process, what was typed is still there and is searched for again.

### On screen

- **The search bar takes the place of the top bar**, and the bars stay while it is open.
  A pill at the bottom has the list, "3 of 12" ("3 of 12…" while it goes on), previous and next; the list is a `SidePanel`, as the table of contents is.
- **A match goes a quarter down the free part of the view**, and the view does not move for one that is already in sight.
- **A tap or a scroll on the document puts the keyboard away**; the search stays.
- **The first jump leaves a way back** (ADR 0021) to where the reader was; going from match to match adds no more.
  System back closes the search first.
- **Marks are yellow, and orange with a frame for the current one** (`PageMarks`), the same in both themes, as pages are white in both.
- **Keys**: Ctrl+F opens the search, Enter and F3 go to the next match, with Shift to the previous one, Escape closes it.
- **`MainActivity` uses `adjustResize`**: without it, Android 9 does not tell the app how high the keyboard is, and the keyboard covered the pill.
- **"Open another" moved into the menu**, so the top bar has the title, search and the menu, as `PLAN.md` describes it.

## Alternatives considered

- An index of the document's text: fast for a second search, but it costs time, memory or storage for each document, and one page takes about a millisecond.
- Matching in the app on text from the engine: whole pages of text across binder, and MuPDF's knowledge of ligatures and hyphens written again.
- Several pages per call: fewer calls, but a longer wait for a page that has to be drawn.

## Consequences

- A phrase that is far from the reader's page takes as long as the pages before it: about 1.3 ms each on the phone emulator.
- MuPDF's own matching takes four times as long for twice the matches on a page, and cannot be stopped: 1.5 seconds for 18,000 and 5.8 for 36,000 on the phone emulator.
  Real pages are far from that (about 10 ms for 1,000); a file made for it can keep its own engine session busy.
- MuPDF finds nothing for queries with characters beyond the Basic Multilingual Plane (emoji, rare Chinese characters).
- `PageMarks` can mark other passages too, such as a text selection.

## Measured

On the emulators on 2026-12-04, while building; baselines follow with item 26.

| Operation | Phone | Android 9 |
|---|---|---|
| First results on the 1,000-page document, with the 150 ms wait | 156 ms | 160 ms |
| 50 pages without a match, across processes | 65 ms | 107 ms |
| 50 pages with many matches, across processes | 277 ms | 420 ms |

The first row is for a word that is on most pages.

## Verification

- `DocumentEngineContract` on the fake, the real engine and the engine across processes: case, whole words, areas, excerpts.
- `SearchOverLinesTest`: a phrase over two lines, and a hyphenated word; `SearchUnusualTextTest`: Hebrew, and a very long paragraph.
- `ManyMatchesTest`: more matches on a page than a reply holds; `HostileEngineTest`: replies that make no sense or never end.
- JVM: `SearchTest`, `DocumentSearchTest` (order, cancelling, typing, limits, errors), `DocumentCanvasStateTest`.
- `SearchInDocumentTest` on devices: the bar, the marks, next and previous, the options, the list, the keys, the way back, where a changed search starts, and a match found late.
- `SearchEndToEndTest`: the real app with the real engine and the keyboard on screen; it failed on Android 9 before `adjustResize`.
- `SearchBenchmark.firstResults` with the 500 ms target; `search50Pages` and `search50PagesWithManyMatches` in `:benchmark:engine`.
