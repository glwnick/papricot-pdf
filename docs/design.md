# Design spec

How Papricot looks, moves and speaks, so that screens built across many sessions feel like one app.
`PLAN.md` section 6 lists the screens and the quality bar; this file sets the rules they follow.
When a rule here and the code disagree, fix the code or change this file on purpose, never neither.

## 1. Principles

1. **The document comes first.**
   App chrome stays quiet and gets out of the way; the page is the brightest thing on screen.
2. **Calm and honest.**
   Plain words, no surprises, no dark patterns, no nagging.
   Privacy promises are stated exactly and kept (for example, "never saved" means never written anywhere).
3. **Fast, really fast.**
   Speed is a core feature, not polish (2026-11-27): the targets in `PLAN.md` section 7 are requirements.
   Something meaningful appears at once, then sharpens; touches answer within one frame; no spinner for work that finishes in a blink.
   Every common task takes as few steps as possible.
4. **Native Android.**
   Material 3 components and behavior, dynamic color, edge-to-edge, predictive back; no custom look for its own sake.
5. **Everyone can use it.**
   Large fonts, TalkBack, keyboards, right-to-left languages and small or old phones are first-class, not afterthoughts.

## 2. Layout

### 2.1 Spacing scale

All spacing comes from a 4 dp grid: **4, 8, 12, 16, 24, 32, 48** dp.
Other values need a reason in a code comment.

| Use | Value |
|---|---|
| Between related items (label and value, icon and text) | 4 or 8 dp |
| Between controls in a row (buttons) | 8 dp |
| Padding inside bars and cards | 8 dp vertical, 16 dp start, 8 dp end when the row ends in a button |
| Screen margin on compact width | 16 dp |
| Screen margin on medium and expanded width | 24 dp |
| Margin around centered empty, loading and error content | 32 dp |
| Between sections of a centered message (text to buttons) | 24 dp |
| Between a header block and its main action | 32 dp |

### 2.2 Adaptive layout

Layouts follow the Material window size classes.

| Width class | Width | Layout |
|---|---|---|
| Compact | under 600 dp | One pane. Panels (thumbnails, outline, search results, annotations) open as bottom sheets. |
| Medium | 600 to 839 dp | One pane, panels as a side sheet that overlaps the page. |
| Expanded | 840 dp and more | Two panes: a persistent side panel (360 dp) next to the document. |

- Text-centered content (empty states, password prompt, settings) is limited to **400 dp** wide for forms and messages, and **840 dp** for reading-width content, centered.
- Settings, About, the licenses and the crash reports are lists of reading width (840 dp at most, centered), with 16 dp margins below 600 dp and 24 dp above (docs/adr/0030-settings-about-licenses.md).
- The document canvas lays pages out at most 840 dp wide at zoom 1, centered, and zooms in from there (ADR 0009).
- Foldables follow the same classes; content never sits under the hinge (use `WindowLayoutInfo` when it matters).

### 2.3 Edge-to-edge and insets

- Every screen draws behind the system bars (`enableEdgeToEdge()`), in both orientations and on every API level.
- Bars and fixed controls pad themselves with `WindowInsets.safeDrawing` for the sides they touch.
- Scrolling content scrolls under the system bars and ends with a spacer of the bottom inset, so the last item can scroll clear of the navigation bar.
- Forms account for the keyboard (`safeDrawing` includes the IME), so the focused field and its buttons stay visible.
- The translucent scrim Android draws behind 3-button navigation is expected; do not fight it, except in the viewer.
  There it lay over the pages under an opaque top bar, a gray band in the dark theme, so while its bars are shown the viewer draws the top bar's surface and a hairline behind the navigation buttons instead (`NavigationBarBackdrop`, ADR 0013).
  A screen that does so turns Android's scrim off with `WithoutNavigationBarScrim` (`:core:ui`); `MainActivity` applies it to the window.
- The viewer is immersive: its bars and the system bars float over the document and hide together, and the canvas keeps a fixed room for them, measured with insets that ignore visibility (`systemBarsIgnoringVisibility` and the display cutout), so the page never moves when they come or go (ADR 0013).
- The page scroller sits on the end edge of the canvas, between the bars' room, in the page margin; it shows with the bars and while the document moves, and its thumb is excluded from the system back gesture (ADR 0014).
- While reading, a bar along the bottom edge below 600 dp leads to the modes (Annotate, Fill & Sign, Organize): 64 dp high with a hairline above it, each item an icon over a `labelMedium` label, at most 120 dp wide, centered.
  If any label does not fit on one line, all items are icons alone.
  From 600 dp the modes are buttons in the top bar (ADR 0066).
- The organizer's grid has 96 dp cells at least below 600 dp and 136 dp from there, 8 dp apart; a selected page has a `secondaryContainer` cell, a `primary` frame and a check in its top start corner, and a 4 dp `primary` line with round ends shows where dragged pages go (ADR 0066).
- While no page is selected, the organizer's bottom bar offers what can come in (Blank page, From a PDF, Pictures); once some are, what can be done to them (ADR 0068).
- Annotate mode's tool bar runs along the bottom edge below 600 dp, 64 dp high with a hairline above it, and floats as a rounded rail at the start edge from 600 dp; the bottom bar is a cover the document's end scrolls clear of, never a change of the canvas's room (ADR 0038).

## 3. Color

### 3.1 Sources

- Android 12 and newer use dynamic color from the wallpaper.
- Older versions, and dynamic color turned off, use the apricot brand palette (seed `#F5A05A`, the launcher icon's background) in `core/ui/.../theme/Theme.kt`.
  Every role of the color scheme is defined there, light and dark: a role left out falls back to Material's purple baseline (this happened once on Android 9).
- The app follows the system light or dark setting.

### 3.2 Roles

Always use `MaterialTheme.colorScheme` roles; never hard-code a color in a screen.

| Element | Role |
|---|---|
| Screen background | `background` |
| Top and bottom bars, panels | `surfaceContainer` |
| Dividers and hairlines | `outlineVariant` |
| Main text | `onBackground` / `onSurface` |
| Secondary text, messages, captions | `onSurfaceVariant` |
| Main action (one per screen) | filled `Button` (`primary`) |
| Other actions | `TextButton` (`primary` text) |
| Status line such as "Early development build" | `primary` |
| Field errors | `error` (through the component's `isError`) |

### 3.3 The page

- A page is paper: drawn with its own colors, white where the document has no background, in both app themes.
  The app's dark theme changes the chrome, never the document.
- Page thumbnails in lists (home's recent files) are paper too: white, square, fitted into a 56 dp square, with a 1 dp `outlineVariant` hairline around the image, never over it; blank paper of a portrait page shows until the image is decoded.
- The thumbnails panel shows pages the same way, on a grid with a label under each; the current page has a 3 dp `primary` frame, 3 dp away from its paper, and its label in `primary` and medium weight, at the same line height as the others.
- Links on a page look as the document draws them: only the touch, the pointer's hover and a 2 dp frame for keyboard focus, just outside the link, are drawn over them (ADR 0021); the frame has the light theme's `primary` in both themes, as paper is white in both, and on dark reading paper the lighter of `primary` and `inversePrimary`.
- Paper has square corners, a 2 dp shadow and nothing drawn over its edge pixels (no border); a border once covered page pixels and let a corner show through.
  The canvas draws the shadow from an image fitted to Material's 2 dp elevation shadow (`PaperShadow`, ADR 0010), which looks the same and costs far less on the first frames; other surfaces keep Material's elevation.
- Reading modes color the paper and the text of pages, separately from the app theme (ADR 0025): original colors, night (light gray on near-black), sepia (dark brown on warm paper) and custom.
  Pictures keep their own colors in every mode, while a scanned page takes the mode's colors like any other; colored text and links keep their hue, lighter on dark paper.
  Thumbnails and the page scroller's previews are drawn in the mode too, and a page shows its paper until its pictures are known, so a photo never shows turned over.
- "Reading mode…" in the viewer's menu opens a bottom sheet: one row per mode with a radio button and an "Aa" sample in its colors, and for custom, paper and text swatches (48 dp circles, 4 dp apart, in balanced rows; the chosen one has a 2 dp ring 2 dp outside it).
  Each choice applies at once, behind the sheet; colors with less than 4.5 to 1 contrast show a warning but stay allowed, and the sheet ends with "Pictures keep their own colors."

- The table of contents shows rows at least 48 dp high, 16 dp further in for each level up to the fifth, titles on up to four lines, and the page at the end in `onSurfaceVariant`; the current section has a `secondaryContainer` background with 24 dp corners, inset 12 dp.
- "Back to page N" after following a link is a filled tonal button, centered 16 dp above the navigation bar.
- Beside the page scroller's thumb, while it shows and is not dragged, a counter says the current page and the number of pages ("12 / 340", or "iv (4 / 20)" with the document's own label): `bodySmall` with tabular figures in `onSurface` on a `surfaceContainerHigh` pill, 8 dp from the thumb's pill and centered on it; left to right unless its text starts with right-to-left letters, and not read by TalkBack, as the scroller says the same (ADR 0034).
- The top bar's bookmark button shows an outlined ribbon for a page without a bookmark and a filled one for a bookmarked page (ADR 0026); bookmarking says so in a message that offers "Name it", and removing offers "Undo".
- The bookmarks panel shows rows at least 56 dp high, by page: the name (or the page as the top bar names it) in `bodyLarge` on up to three lines, a named one's page label at the end in `onSurfaceVariant`, and a 48 dp menu button; the bookmark on a page on screen is marked like the current section of the table of contents.
  A bookmark removed in the panel leaves a row with "Undo" in its place until the panel closes.
- While searching, the bar with the search field takes the place of the top bar, and a pill at the bottom holds the list, the count and the buttons for the previous and the next match; it stays above the keyboard, and none of the bars hide (ADR 0022).
- While filling in a form, the same pill holds the list of fields, the name of the field the reader is at (`labelLarge`, one line) and the buttons for the previous and the next field; at an end it says "No more fields" and that button is off (ADR 0052).
- The field the reader is at has a 2 dp ring in `onPaperColor()` just outside it, never inside, where it would fill a small checkbox.
- The list of a form's fields shows each field's name in `bodyLarge`, what it holds in `bodyMedium`, and its page at the end in `onSurfaceVariant`; "Required, still empty" is in `primary`, and a filter chip shows only those.
- Matches are marked as with a marker on paper, the same in both themes: yellow, and orange with a 1.5 dp frame for the one the reader is at, which therefore does not depend on color alone.
- Selected text has the light theme's `primary` at 30% over it, in both themes, as paper is white in both; black text on it stays easy to read.
  On dark reading paper it takes the lighter of `primary` and `inversePrimary` instead, and so do its handles.
  Its handles are Android's drops, 22 dp in that color with 48 dp to touch, below the text and away from it; while one is held, Android's magnifier shows the text under the finger (ADR 0023).
- The menu for selected text is Android's own, beside the text, with Copy, Share and Select all first and the reader's other apps after them; it goes while the selection or the document moves.

### 3.4 Contrast

Text and essential icons meet WCAG AA (4.5:1 for body text, 3:1 for large text and icons) on their background, in both themes and in the fallback palette.
Color is never the only signal: errors also have text, selected items also have a shape or check.

## 4. Typography

- The system font (Roboto on stock Android) through the Material 3 type scale; no bundled UI fonts.
- Text sizes are always `sp` from the type scale, so the system font size applies everywhere, up to 200%.

| Use | Style |
|---|---|
| App or empty-state title | `headlineMedium` |
| Screen or prompt title (for example "This PDF is protected") | `headlineSmall` |
| Document name in a bar | `titleMedium`, one line, ellipsis at the end |
| Messages and descriptions | `bodyLarge`; `bodyMedium` for supporting text under a title |
| Captions such as "Page 1 of 2" | `bodySmall` |
| List rows: name, then supporting text such as when a file was opened | `bodyLarge` (two lines at most), then `bodyMedium` in `onSurfaceVariant` |
| List section headings such as "Favorites" | `titleSmall` in `primary`, marked as headings for TalkBack |
| Buttons, status labels | `labelLarge` |

- Short centered text uses `LineBreak.Heading` (balanced lines, no single-word last line); messages use `LineBreak.Paragraph`.
- Centered text is for short empty, loading and error states only; everything else starts at the start edge.
- Long names truncate at the end with an ellipsis; essential text (messages, errors, legal text) never truncates: it wraps, and the screen scrolls if it must.

## 5. Shape, elevation and icons

- Material 3 default shapes for components (fully rounded buttons, rounded text fields and sheets).
  Document pages and page thumbnails are the exception: square, like paper.
- Elevation is shown with tonal surfaces (`surfaceContainer*`), not shadows, except for the page shadow.
- Icons: Material Symbols, Outlined, weight 400, 24 dp, imported one by one as vector drawables (Apache-2.0, annotated in `REUSE.toml`).
  The deprecated `material-icons-extended` artifact is not used; it is very large.
  Importing icons needs the maintainer's approval for the download, as any download does.
- Icons that point a direction (back, next page, undo) mirror in right-to-left layouts; icons of real objects do not.
- Every icon-only button has a content description and a tooltip.
- Icons are drawn with `BitmapIcon` (`:core:ui`), not Material's `Icon`, whose color filter costs a GPU program of its own on the first frame (ADR 0013).

## 6. Motion

- Material 3 motion: short durations (100 to 200 ms) for state changes on a component, medium (250 to 400 ms) for sheets and panels, standard easing.
- Motion follows the system animation scale; with animations off, changes are instant and nothing depends on an animation finishing.
- Page content never animates for decoration; it moves only with the user's own scroll, fling and zoom.
- **Progress appears only after 400 ms.**
  Work that finishes sooner shows no spinner at all, so fast opens do not flash (as in `FirstPageScreen`).
- A screen that stays the same during work keeps showing itself instead of being replaced by a progress screen.
  For example, the password prompt stays visible, with its buttons disabled, while the password is checked.

## 7. States and feedback

| State | Pattern |
|---|---|
| Empty | Title, one sentence about what the screen is for, one main action. |
| Loading | Nothing for 400 ms, then a progress indicator with a short label ("Opening…"). For pages, the paper shape with the page's aspect ratio appears at once and fills in, with no spinner; while zooming, the page scales at once and then sharpens. |
| Error | What happened in plain words, then what the user can do, and the action that helps: "Try again" only when trying again can work, otherwise the alternative ("Open another") as the main button. Errors are announced politely to TalkBack (live region). |
| Notice | Something the user should know but need not act on, such as a damaged file that was repaired: a snackbar with a close button, after the content shows, never a dialog. It may offer one action that helps ("Save a copy"). Snackbars are shown through `MessageHost` (`:core:ui`), which puts the buttons below the text when the text is large. |
| Success | Usually silent: the result is the feedback. A snackbar only when the result is not visible (saved to a folder, copied). |
| Destructive actions | Undo through a snackbar wherever possible; a confirmation dialog only when the action cannot be undone, naming exactly what will be lost. |

Removing an item from a list takes it away at once and offers "Undo" in a snackbar; it goes for good when the snackbar does, or when the user leaves the screen.
A search field over a list is a filled pill (`surfaceContainerHigh`, no underline), Material's search bar look, and says when nothing matches rather than showing an empty list.

Dialogs are for decisions that block (unsaved changes, irreversible actions) and for a short input that needs the keyboard ("Go to page"), never for information a snackbar or inline text can give.
A dialog's buttons go through `DialogButtons` (`:core:ui`), from the one that changes nothing to the main action: in a row at the end while they fit, otherwise stacked at the end with the main action on top, as with three buttons on a phone or a large font.
What a document itself says or asks is shown under a title that says whose words they are, in the text's own direction, so a document cannot pose as the app (docs/adr/0053-form-scripts.md).
Choices that change how something looks, such as the page layout, go in a bottom sheet that applies each choice at once, so the effect shows behind it; a sheet that fits opens fully, never half way.
Facts about something, such as a document's properties, go in a bottom sheet too: sections with headings, and in each a label (`bodyMedium` in `onSurfaceVariant`) over its value (`bodyLarge`), read as one by TalkBack and selectable; a value the document gives keeps its own text direction, aligned to the start of the sheet.
Settings that change how reading works, such as the volume keys turning pages, go in a bottom sheet of switches, each a whole row that applies at once; a switch whose meaning depends on the moment says it below its label ("Stays in portrait while reading") (docs/adr/0029-reading-conveniences.md).
Printing opens Android's own print dialog at once, with nothing of the app's in front of it; the dialog shows the preview, the choices and any error (docs/adr/0028-print.md).
The settings screen is a list in sections (a `titleSmall` heading in `primary`); a setting that is on or off is a whole-row switch, one that is chosen from a few values is a row showing the current value that opens a sheet of radio rows (the theme), and a row that leads elsewhere shows what is there below its label ("1 report, kept on this device").
A setting that deletes something (turning recent files off, clearing them) asks first, naming what goes and what stays, and only when there is something to lose.
License texts and crash reports are shown as they are written, in English and left to right in every language: license texts reflowed to wrap to the screen, crash reports monospace and scrolling sideways, both selectable.
A dialog's field takes focus when the dialog opens, so the keyboard comes up at once, and says below itself what the input will do, on one line, so the dialog keeps its height while the user types.

## 8. Writing

- Sentence case everywhere ("Open another", not "Open Another").
- Buttons say what they do, with a verb: "Open PDF", "Try again", "Save a copy".
- Messages say what happened, then what to do; they never blame the user and never show codes or exception names (a crash report is not a message: it shows the error as recorded).
- Typographic apostrophes and the ellipsis character (’ and …); no em dashes.
- Exact privacy wording: say only what is literally true ("It is used only to open the file and is never saved").
- No "please", no exclamation marks, no jokes in errors.
- The file name a user chose is shown as it is; paths and internal names are not.
- All user-visible text lives in string resources, so it can be translated; strings with values use numbered placeholders (`%1$s`).

## 9. Accessibility

- Touch targets are at least 48 by 48 dp, even when the visible icon is smaller.
- Rendered pages have a content description ("Page 1 of 2"), and while an accessibility service is on, each block of their text is a node of its own, in reading order, with the page's links after the block they are in (ADR 0024).
- Custom drawn content that holds text gives TalkBack the text, its movement by letter, word and line, and its selection; anything a long press or a gesture does also has an accessibility action ("Select text").
- Password fields use secure text fields, which mark them as passwords for TalkBack and keep their text out of saved state.
- Focus order follows reading order; the main field of a prompt takes focus when the prompt appears.
- Everything works with a keyboard and with switch access; focused elements are visibly marked.
  Buttons with text come from `:core:ui` (`FilledButton`, `TonalButton`, `PlainButton`), which draw a 2 dp ring in `primary`, 2 dp outside the button, while it has the keyboard's focus (`focusRing`); they are 48 dp tall, so the ring follows the button and not its touch area.
  Material's own mark, a faint tint, differs from the unfocused button by about 1.25:1 in contrast.
  Icon buttons in the bars show their tooltip on focus, and the canvas and links have their own 2 dp line.
- Controls that set a value, such as the page scroller, are adjustable for TalkBack (a range with steps), so swiping up or down changes the value one step at a time.
- Layouts are checked at 200% font size; they may wrap and scroll, but never cut off essential text or overlap.
- Every Compose UI test runs Google's accessibility checks (touch targets, contrast, labels); a finding fails the test.

## 10. Right-to-left and languages

- Use `start` and `end`, never `left` and `right`, in layouts and padding.
- The UI mirrors in right-to-left languages; document pages, page order controls and the document's own text keep the direction of the document.
- Every text runs in the direction of its own words and starts on the side where the screen's lines do: `PapricotTheme` puts both into the typography, so a style is taken from there and never sets a direction, except for text that is always left to right (addresses, code, licenses).
- Strings never build sentences by concatenation; every sentence is one resource with placeholders.

## 11. Privacy in the interface

- Passwords live only in memory: never in saved state (`rememberSaveable`, `SavedStateHandle`), logs or crash reports.
- Document content does not appear in notifications.
  With the "hide from screenshots and recents" setting (Phase 1), every window sets `FLAG_SECURE`.
- Incognito mode (Phase 1) shows a persistent, calm indicator, and leaves no recents, positions or thumbnails behind.
- External links show the full address and open only after the user confirms; the app never fetches anything itself.
  The website's name is bold, invisible and misleading characters are written out, and only web, email and phone links open (`ExternalLinkDialog`, the one place that opens an address).

## 12. Review checklist for every UI change

Screenshots from the emulators, inspected at full size and zoomed into edges and corners:

1. Phone light and dark (`ol_phone_api37`).
2. 200% font size.
3. Right-to-left: `adb shell cmd locale set-app-locales eu.gn33.papricot --locales he`.
4. Tablet in landscape (`ol_tablet_api37`).
5. Android 9 with the fallback palette, light and dark (`ol_lowend_api28`).
6. Every state of the screen: empty, loading (and that fast work shows no spinner), error, and content.

Look for: colors from the wrong role or Material's purple baseline, clipped or overlapping text, controls under system bars or the keyboard, spinner flashes, misaligned baselines, and anything drawn over page pixels.
Fix what looks off even when it is not part of the change.
