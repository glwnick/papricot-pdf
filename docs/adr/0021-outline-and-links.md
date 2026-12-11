# ADR 0021: Table of contents and links

Status: accepted, 2026-12-03 (Phase 1 item 15).

## Context

Phase 1 item 15 asks for a nested table of contents with the current section marked, for links on pages that work, with a way back from links inside the document, and for a confirmation with the full address before anything opens outside the app (`docs/design.md` section 11).
Both come from files nobody vouches for: an outline can be endless or huge, and a link can say one thing and lead to another.

## Decision

### Reading them

- **The outline has limits in the engine**: 50,000 entries, 64 levels, titles of 1,000 characters and addresses of 8,192 (`OutlineReader`, `LinkTargets`).
  MuPDF refuses outlines that go in circles, and reading a long one can be cancelled.
- **Replies across binder are bounded at 256 KB** (`EngineSessionBinder`): the outline crosses in as many parts as it needs, a page's links are cut off at the first that do not fit.
  Binder's limit is 1 MB for all calls at once; without a bound, 15,000 entries looked like an engine that had crashed, and so did a page with as many links.
- **The outline is read when its panel first opens**, so it costs nothing when opening a document.
  The menu therefore always has "Table of contents", and the panel says so if there is none.
  The engine does nothing else with the document meanwhile, so the reading ends when the panel closes.
  Measured on the emulators (2026-12-04) with 50,000 entries that each lead to their own named destination: 1 to 1.8 seconds to read, and 8 ms or less until the engine is free again after a cancel.
  Real outlines are several times shorter, so it is not read in batches.
- **Links are read once the view is complete and has stayed the same for 100 ms**, at most 500 per page, so they never compete with rendering and a fling reads none.

### The table of contents

- **One panel frame for both**: `SidePanel` is what the thumbnails panel was (ADR 0020), and shows either, one at a time, in the three places.
  The panel takes its full height from the start: a sheet that first fits a little and then more opens to its full height, and one that follows its content moves under the finger when a section opens or closes.
- **The current section** is the last entry that starts at or before the place the reader is at: where they went, or the first line below the bars once they move on (`DocumentCanvasState.readingPlace`).
  Of entries that start at the same place, as all do that name only a page, it is the one the reader chose, and otherwise the last.
  If it is in a section that is closed, the closest entry shown above it is marked.
- **Open at first** are as many levels as keep the list at 20 rows, a single title at the top, and the way to the current section; after that, what the reader opens and closes stays so while the document is open.
- **A tap on a row goes there; the arrow before it opens and closes it.** A row that leads nowhere opens and closes with a tap anywhere.

### Links on pages

- **Each link is a real element over the page** (`PageLinks`), not a hit test in the canvas's tap: touch feedback, keyboard focus, TalkBack and the mouse's hand then work as they do everywhere.
  It draws nothing but the touch and the focus ring; how a link looks is up to the document.
  Scrolling moves the page with its links and does not lay them out again.
- **A touch that stops a fling follows no link**, a drag that starts on one scrolls, and a pinch zooms, also when one of its fingers rests on a link.
- **While the bars are hidden, a tap on a link that covers more than half of the screen shows them**, and the next one follows it.
  Slides and scans often link a whole page, and the reader would have no place left to tap for the bars.
- **A link that gets keyboard focus comes into view between the bars, and when it leaves the screen the canvas takes the focus**, so Enter never follows a link the reader does not see.
- **TalkBack reads an address as the confirmation shows it** (`ExternalAddress`), not as the file writes it.

### The way back

- **Following a link on a page remembers the exact view it was followed from** (`WayBack`, the last 20), also when the screen is recreated.
  Going to a page by the table of contents, the thumbnails or "Go to page" does not: there the reader chose the place, and system back would become unpredictable if every jump added a step.
  In another page layout than the link was followed in, going back shows the page from its top, as changing the layout does.
- **System back goes back link by link, and then leaves the document**; the arrow in the top bar always leaves.
- **A button "Back to page N"** appears at the bottom after the jump, goes when the reader moves on, and comes back with the bars.

### Addresses

- **`ExternalLinkDialog` is the only place that opens an address**, after "Open"; the app itself fetches nothing.
  The request is a browsable view request, so it reaches only activities that expect addresses from untrusted places.
- **Only `http`, `https`, `mailto` and `tel` open.** For every other scheme (`javascript`, `file`, `content`, `intent` and the rest) the dialog shows the address and says that it does not open.
- **What is shown is what opens** (`ExternalAddress`): characters that are invisible, turn text around or that browsers read differently (a backslash) are percent-encoded, host names with letters of other scripts show in Punycode (by Android's ICU with the rules browsers use now; `java.net` stays out of the app), and the host is bold, so `https://bank.example@evil.example/` is recognizable.
- Where no app opens the address, or Android does not let this one start it, a message says so.
- The address can be copied; that opens nothing.

## Alternatives considered

- Links in the canvas's own tap handling: less to lay out, but keyboard focus, TalkBack and hover would each need their own second implementation.
- Every jump on the way back, as a browser's history has it: after browsing the thumbnails, leaving the document would take many presses.
- Hiding the menu entry for documents without an outline: needs the outline read before the menu opens.
- Remembering hosts the reader trusts: a list of websites they visited, which the app should not keep.

## Consequences

- `goTo` takes what to show of the page (`PageView`): its top, a point, or an exact view.
- Where a link's destination gives only a height, the point is at the page's left edge.
- New sources of addresses (annotations, properties) must use `ExternalLinkDialog`.

## Verification

- `DocumentEngineContract` on the fake, the real engine and the engine across processes: links, outline, nesting and destinations of `contents.pdf`; the contract tested only documents without any before.
- `LongOutlineTest`: 15,000 entries and 15,000 links across binder; `HostileEngineTest`: an outline without end.
- JVM: `OutlineTest`, `DocumentOutlineTest`, `ExternalAddressTest`, `WayBackTest`, `SessionLinksTest`, `DocumentCanvasStateTest`.
- `WebsiteNamesTest` on devices: website names in other scripts.
- `OutlineAndLinksTest` on devices: the panel in its places, the marked section, opening and closing, the way back by button and by system back, a tap that stops a fling, a pinch on a link, a link over the whole page, the keyboard, and that no address opens without "Open".
- `LinksEndToEndTest`: the same main paths in the real app with the real engine, with a stand-in for the browser.
