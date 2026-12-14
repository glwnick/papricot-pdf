# ADR 0013: Viewer bars float over the document, which keeps a fixed room for them

Status: accepted, 2026-11-28.

## Context

Phase 1 item 7 asks for immersive reading: a tap shows or hides the viewer's top bar and the system bars, predictive back leaves the document, and the page must not jump when the bars come or go.
Until now the viewer had a header above the canvas, which pushed the document down, and the status and navigation bars were always shown.
`PLAN.md` section 6.1 describes the viewer as immersive by default, with the top bar shown on a tap.

## Decision

- **The bars float over the canvas; the canvas never changes size for them.**
  The canvas fills the screen, and its `Viewport` has a fixed top padding (status bar, the top bar's row and its hairline) and bottom padding (navigation bar), in screen pixels, independent of zoom.
  The camera can scroll the document up to that padding at the start and end, so page 1 starts below the top bar and the last page ends above the navigation bar, while pages scroll on under the bars in between.
  Saved positions (`CameraAnchor`) describe what is just below the top padding, where the reader sees the top of the screen.
  Showing or hiding a bar changes nothing in the layout, so the page cannot jump; the tests compare the page's position before and after, and screenshots of both states differ only in the bars.
- **Bar sizes never depend on whether the bars are shown.**
  Insets come from `WindowInsets.systemBarsIgnoringVisibility` with the display cutout, which keep their size while the system bars are hidden (on Android 9 too, checked on the emulator).
  The top bar's row is Material's 64 dp, or taller when large fonts need it for the title and page lines; its height is computed from the type scale's line heights while composing, so the first frame already has the right padding, with no second layout pass.
- **Immersive by default.**
  The bars show when a document opens, so the reader sees its name and the way back, and hide as soon as the reader moves the document (a drag, pinch or mouse wheel); a single tap shows or hides them.
  A tap that stops a fling is not a tap on the document, so stopping the page never brings the bars back.
  The system bars hide with the viewer's bars (`WindowInsetsControllerCompat`, shown again for a moment by a swipe from the edge) and come back when the viewer is left.
- **The top bar** is Material's `TopAppBar` on `surfaceContainer` with a hairline below: back, the document's name and "Page N of M", and "Open another".
- **Behind 3-button navigation, the same surface** (added 2026-12-08, owner): Android's translucent scrim there lay over the pages, a gray band in the dark theme under an opaque top bar.
  While the bars are shown, `NavigationBarBackdrop` draws `surfaceContainer` with a hairline toward the document where the navigation bar has buttons (`tappableElementIgnoringVisibility`: at the bottom, or at a side of a phone held sideways), and slides away with the bars; gesture navigation gets nothing.
  The viewer turns Android's scrim off while it is shown (`WithoutNavigationBarScrim` in `:core:ui`), and `MainActivity` gives the window a transparent navigation bar with a fixed light or dark style, which also keeps Android 10 and newer from drawing its own scrim for contrast; other screens keep the scrim.
  When the bars are hidden, a swipe shows the system bars for a moment on Android's own translucent background, as in other immersive apps.
  Icon buttons have their label as content description and as a plain tooltip (shown on long press, hover and keyboard focus).
- **Icons are drawn from small hardware bitmaps** (`BitmapIcon` in `:core:ui`), not with Material's `Icon`.
  Material's `Icon` draws a vector through a cached bitmap and a color filter; on the first frame of a document opened from another app, compiling that GPU program took 54 ms of the render thread's 206 ms frame on the phone emulator (system trace), and the bar made the cold open about 210 ms slower in alternating runs (396 against 625 ms).
  `BitmapIcon` renders the vector once with its color applied and draws it the way the pages and their shadow are drawn (ADR 0010), so it needs no new GPU program; rendered icons are kept for the process, so a warm open renders none.
  On screen it matches Material's icons within 4 levels of brightness out of 255.
  An overflow menu comes with its first items (later Phase 1 tasks); an empty menu would only be a dead end.
- **TalkBack and keyboards.**
  The canvas offers its tap as a click action labeled "Show controls" or "Hide controls", and says where the reader is ("Page 3 of 20") as its state, since the bar with the page number may be hidden.
  With a keyboard, the bar's buttons come first in focus order, then the canvas, where Enter shows or hides the bars; the focused canvas is marked with a 2 dp line in the primary color around its edges.
- **Back is Navigation's own.**
  The viewer no longer intercepts back, so Navigation Compose plays Android's predictive back animation to home, and from a document another app sent, Android's own animation back to that app.
  The document closes when the viewer's navigation entry is gone for good: a small ViewModel scoped to the entry closes it in `onCleared`, which runs when the entry is popped but not when the activity is recreated, and only if no other viewer entry shows the same file (opening it again from home while the back animation runs keeps it open).

## Alternatives considered

- **Bars that push the canvas** (the old header): every toggle would resize the canvas and move the page, which the task rules out.
- **Adding the padding to the document layout** instead of the camera: it would scale with zoom, so zoomed in, page 1 would start far below the bar.
- **Measuring the bar while laying out** (a subcomposition): exact for any content, but the hidden bar would need to be composed just to be measured, and an unplaced bar risks being reachable by focus and TalkBack.
- **Hiding the bars only on a tap**, never when the document moves: simpler, but the bars would cover the top of the page while reading until the reader thinks of tapping, which is not immersive.

## Findings

Alternating runs from fresh boots, cold open of the text document to the complete first view (median of 20):

| | Phone emulator | Android 9 |
|---|---|---|
| No bars (for comparison) | 396 and 421 ms | 716 and 733 ms |
| Bars with Material's icons | 621 and 632 ms | 855 and 898 ms |
| Bars with `BitmapIcon` | 519 and 522 ms | 824 and 833 ms |

- What remains above "no bars" is mostly the bar's text: the first text on screen compiles its GPU program (55 ms on the phone emulator), which the header before this change paid too; the cold open is level with the last measurement before the bars (540 ms phone, 830 ms Android 9).
- Warm opens are the same with either kind of icon, except that Android 9 drew its first frame about 7 ms later while rendering the icons, which the process-wide cache of rendered icons removes.
- On real phones, compiled GPU programs are cached across launches, so these first-frame costs are paid once after installing; the benchmarks clear that cache on purpose and measure the first launch.

## Verification

- `CameraTest`: the start clears the top padding, scrolling stops there, the end is unchanged, and positions survive a different padding.
- `ViewerChromeTest` (Android 17 and Android 9): bars at first with page 1 below them; a tap hides and shows them with the page in the same place; moving the document hides them; a tap that stops a fling does not show them; TalkBack's click action; Enter on the focused canvas and the focus order into the bar outside touch mode; labels, tooltips and button actions.
- `OpenPdfEndToEndTest`: back from the viewer returns home and closes the document; the same file opens again; the bar's back button returns home.
  `OpenFromFilesAppTest`: back from a sent document returns to the Files app.
- `NavigationBarEndToEndTest` (Android 17 and Android 9, 3-button navigation): in the viewer the navigation bar has the top bar's color; back on home, Android's scrim is there again.
- Screenshots reviewed with the bars shown and hidden: phone light and dark, 200% font, right-to-left, landscape, tablet, Android 9 light and dark; pixel comparisons of the page area found no movement in any of them.

## Consequences

- New viewer controls go into the top bar (and its overflow menu, once it has items) or a bottom bar that floats the same way; anything that would resize the canvas needs a new decision.
- Every new canvas mode (item 9) keeps the viewport paddings.
- Annotate mode's tool bar (ADR 0038) floats the same way: at the bottom it is a cover the document's end scrolls clear of, as the search bar is (ADR 0022), and at the side a rail over the document.
