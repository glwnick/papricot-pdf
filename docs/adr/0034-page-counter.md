# ADR 0034: A page counter beside the page scroller

Status: accepted, 2026-12-12.

## Context

The maintainer asked for the current page and the number of pages ("12 / 340") next to the scroll bar while the reader scrolls, shown only while the scroll bar is and hidden when it hides.
The scroll bar is the page scroller of ADR 0014: a thumb on the end edge of the canvas that shows with the viewer's bars, while the document moves and for 1.5 s after, and while it is dragged, fading in and out in 150 ms.
Until now the reader saw the page only in the top bar, which hides as soon as the document moves.

## Decision

- **The counter is part of the scroller** (`PageCounter`, in `PageScroller`'s track), so it shows and fades with it by construction: there is no second visibility state to keep in step.
  It sits beside the thumb's pill, 8 dp from it, centered on the thumb and following it along the track.
  While the thumb is dragged, the bubble with the preview (ADR 0014) takes its place: it names the page the thumb points at, and two captions beside one thumb would say two different pages.
- **The current page is `DocumentCanvasState.currentPage`**: the page across the middle of the screen, or the page the reader went to until they move on (ADR 0020).
  It is the page the top bar, the scroller's TalkBack value, the bookmark button and "Go to page" start from, and the thumb's place at rest points back at it (ADR 0014), so the counter never disagrees with them.
  With two pages side by side it is the one the top bar names.
- **It says "12 / 340"**, and for a page the document labels other than by its number, the label first: "iv (4 / 20)", as the top bar says "iv (4 of 20)".
  Whether a label is shown is decided in one place for both (`ownLabel`).
  Figures are tabular, so the counter keeps its width from page to page while it follows the thumb.
  Its direction is that of its first letters, else left to right: "4 / 1000" in every language, a number with a slash being read left to right, where the layout's direction gave "1000 / 4" in Hebrew; a label leads, so a Hebrew label makes the counter right to left, and it is not wrapped for the layout's direction as captions are (that made "3 (6 / 7)" read "(7 / 6) 3").
  The counter itself is placed at the end edge, mirrored in right-to-left layouts with the scroller.
- **Looks** (docs/design.md): `bodySmall` in `onSurface` on a `surfaceContainerHigh` pill, as the bubble, 4 dp above and below the text and 8 dp at the sides; it grows with the font size.
- **Screen readers do not read it**: the scroller's value already says "Page 12 of 340", so the counter's text is hidden from accessibility services (`hideFromAccessibility`, on the text itself: on the box around it, the text stayed in the tree, as the device test found).
- **It costs the first frame nothing new.**
  The scroller is on a document's first frame whenever the bars are, and a rounded shape would be a GPU program of its own there (ADR 0010, ADR 0013).
  So the pill is drawn as the thumb's is, from a hardware bitmap: the two halves of a disc as its ends and a plain rectangle between them, all on whole pixels.
  The disc is made on a background thread the first time (making a hardware bitmap costs 7 to 12 ms of the main thread on the emulators, ADR 0017) and kept for the process, one per theme and font size; until it is there the counter shows nothing, a frame or so.

## Alternatives considered

- **Showing the counter only while the document moves, not with the bars**: it would not repeat the top bar's caption, but the maintainer asked for it whenever the scroll bar shows, and one rule is easier to learn than two.
- **Its own visibility, with the same timings as the scroller's**: two states that must agree; a change to one would leave the counter behind.
- **Keeping the counter during a drag, next to the bubble**: two pages named at once.
- **A Material `Surface` with a rounded shape**: simpler, but a new GPU program on the first frame of every document.
- **Reading it to TalkBack as well**: the same page twice in a row, once from the scroller and once from the counter.

## Verification

- `PageCounterTest` (JVM): when a label is shown (numbers, preface and appendix labels, a label equal to the number, an unlabeled cover), the pill's pieces meet on whole pixels and fill its width for even and odd heights, and the counter's place beside the thumb, kept on the track.
- `PageNavigationTest` (Android 17 and Android 9): the counter shows with the bars, saying "1 / 1000"; it goes when the bars hide; while the document moves it is back with the page the scroller and the canvas report; it fades with the scroller and is never there without it, or the other way round; with page labels it says "Cover (1 / 7)", accessibility services see it as neither visible nor important, the bubble replaces it while dragging and it says the last page after letting go.
- Screenshots reviewed: phone light and dark, at rest with the bars and while scrolling; Hebrew (right to left), with numbers and with labels; 200% font, with numbers and labels; tablet in two-page layout, light and dark; Android 9 light and dark.
- The Baseline Profile was recorded again, and the open and fling benchmarks run in the full gate (Findings).

## Findings

- The full gate passed on Android 17 and Android 9 (2026-12-12), with all 94 benchmark results within their baselines and targets.
- Opening a document and flinging through it got no slower beyond the run-to-run spread of the emulators: on Android 9 the fling's frame time was 5.2 ms at the median (baseline 5.4 ms) and 11.9 ms at P90 (baseline 11.5 ms); on Android 17 2.1 ms and 3.1 ms (baselines 2.0 ms and 3.5 ms).
  Open to first page moved between -18% and +14% across the documents and devices, with no direction common to them.
- In Hebrew a counter of plain numbers first read "1000 / 4": its direction now comes from its content, left to right when it has none, and a label is not wrapped in direction marks, which put its number on the wrong side of the brackets.
- Hiding the counter from accessibility services works on the text itself; hidden on the box around it, the text stayed in the tree.
