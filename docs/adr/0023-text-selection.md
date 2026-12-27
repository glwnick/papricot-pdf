# ADR 0023: Text selection

Status: accepted, 2026-12-04 (Phase 1 item 17).

## Context

Phase 1 item 17 asks for text selection: a long press selects a word, handles change the selection across lines and pages, and the text can be copied, shared, and sent to apps the reader installed (Android's "Process text").
Right-to-left, Chinese and Japanese text must select correctly, vertical lines included.
The engine gave the text of a page only as a whole, without the places of its characters.
The accessibility pass (item 18) needs the same: the text in reading order, and where it is.

## Decision

### In the engine

- **`DocumentSession.textLayout` returns a page's text in the order people read it, with the four corners of each character** (`TextLayout`).
  The corners are named by reading: the left ones are where reading the character starts, so at the right for Hebrew and at the top for vertical text.
  Lines end with a line break, and the text has at most 500,000 characters per page.
- **MuPDF finds lines, words and columns; the order within a line is our own** (`TextLayoutReader`, `ReadingOrder`, `WrittenOrder`).
  MuPDF only turns runs of right-to-left letters around, so a Hebrew sentence with a number in it reads wrongly.
  We sort a line's characters by their place and undo the Unicode bidirectional algorithm.
  Android has the algorithm in one direction only (`java.text.Bidi`; ICU's class is missing on Android 9), which is what the JVM tests check our inverse against.
- **Vertical text is put together again** once MuPDF has read a page (`joined_letters.c`): MuPDF makes a line of each of its characters and places each one character too far down.
  Until 2026-12-27 this was done for selecting only; search found no word of more than one character in a vertical line, and marked it in the wrong place.
- **A page's layout crosses binder in as many replies as it needs**, like its matches, and replies that make no sense or never end are treated as damage (ADR 0004).

### In the viewer

- **A selection is two places in the document** (`SelectedText`: page and offset), so "Select all" of a long document costs no more than a word.
  Only the pages on screen are read to show it, and the others when the text is copied or sent.
  They are read once they are drawn and have rested for a moment, so scrolling with everything selected delays no page; while the reader changes the selection, at once.
- **A selection that is restored after the app was stopped is dropped if the document has fewer pages now.**
- **The text under a finger is found on the page's text alone** (`PageText`): lines are grouped into blocks, so dragging down a column stays in it.
  A ligature is never divided: MuPDF gives its first letter all of its width, and a place between its letters would copy less than is marked.
- **A long press selects even if the page's text comes after the finger left.**
  The touch is decided after Android's long-press time; on a slow device or a dense page the text may take longer.
  Moving the finger, or another touch, gives up waiting.
- **A long press dragged on selects by words, a handle by letters.**
  A handle dragged past the other goes on as that one.
- **Near the edges, the document moves on under the finger**, faster the nearer it is; page by page, it turns the page after a moment.
- **Selecting looks at touches before links and before scrolling** (`selectText` in the first pointer pass), so a long press on a link selects its text and a tap on it still follows it.
  A long press without a word near it (12 dp) selects nothing, and the finger can still move the document.
- **The menu is Android's own floating one** (`ActionMode`): Copy, Share, Select all, and then the apps that take text, which `<queries>` in the viewer's manifest lets the app see.
  It needs no permission, and nothing leaves the app until the reader chooses an app.
  The apps' names are looked up in the background, once for each selection.
- **The menu goes while the reader drags or scrolls**, and comes back when the view rests.
- **After Copy the selection goes; after Share or another app it stays**, so the reader can do more with it.
  A tap, Back or Escape gives it up, and does nothing else, also where the tap is on a link.
- **Copying or sending is given up when the selection changes**, so nothing happens to a selection the reader has left.
  A message says so when getting the text takes more than half a second, as in a long document without text.
- **The copied text has the document's lines**, without the spaces at their ends, and words hyphenated with a soft hyphen are joined.
  It has no label: the document's name would go along to every app that reads the clipboard.
- **At most 250,000 characters are copied and 100,000 sent to another app**, because Android hands texts over in transactions of at most 1 MB.
  More than that is refused with a message, rather than cut off without one.
- **The magnifier is Android's own**, and looks again ten times a second while a handle is held: it copies the screen when its place changes, which may be before the page below is drawn.
- **Keys**: Ctrl+A selects all, Ctrl+C and Ctrl+Insert copy, Escape gives up.
- **A document's "no copying" flag is not enforced**: the reader has opened the document, the flag protects nothing, and it would keep people from reading with a translator or a screen reader.

## Alternatives considered

- MuPDF's own selection (`StructuredText.highlight` and `copy`): a call across processes for each move of the finger, and Hebrew lines with numbers in the wrong order.
- Compose's `SelectionContainer` over invisible text: it lays text out itself, and cannot place each character where the document has it.
- A menu of our own: it would lack what readers know, and the room Android finds for it beside the text.
- Joining the lines of a paragraph when copying: right for prose, wrong for addresses, tables and code; the document does not say which it is.

## Consequences

- Text that was written against the bidirectional algorithm, or is ambiguous in it (Latin letters with percent signs and brackets inside Hebrew), can come out in another order than it was typed.
- Pages without text, such as scans, have nothing to select until text recognition comes (Phase 5).
- Changing a selection with the keyboard or with TalkBack belongs to item 18, which builds on `textLayout`.
- Marks on text are drawn along the lower edges of areas (ADR 0039), so an area takes its upper and lower edges from its characters, and a vertical character has its lower edge on the right.

## Verification

- `DocumentEngineContract` on the fake, the real engine and the engine across processes: each character's place, lines, columns, pages that do not exist, closed sessions.
- `CorpusTextLayoutTest`: a Hebrew file, a Chinese one and a vertical Japanese one, selected and searched, with the real engine across processes.
- `ReadingOrderTest` on the JVM: our order against `java.text.Bidi`, on random mixtures too.
- `ManyMatchesTest` and `HostileEngineTest`: a page with more text than a reply holds; replies that make no sense or never end.
- JVM: `PageTextTest` (places, words, columns, vertical and right-to-left lines), `TextSelectionTest` (selections over pages, what is read, what other apps get).
- `SelectTextTest` on devices: long press, handles over lines and past each other, right to left, the moving document, the menu, the keys, links, late text, a slow copy, drawing before reading, limits, and a screen made again.
- `SelectedTextToOtherAppsTest`: the installed app with the real engine, which sends and shares a word of a real file to another app.
