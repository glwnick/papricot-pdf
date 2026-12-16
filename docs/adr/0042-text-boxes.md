# ADR 0042: Text boxes and callouts

Status: accepted, 2026-12-16 (Phase 2 task 8).

## Context

`PLAN.md` asks for text boxes and callouts written on a page, in any language, with a text color, a size, a fill, a border and, for callouts, a line to what they point at.
PDF has one annotation for both: `FreeText`, a callout being one with `/IT /FreeTextCallout`, its line in `/CL` and the ending of that line in `/LE`.
A text box's look is described twice: `/DA` and `/DS` give the font, size and color of its text, and `/RC` may give the text itself as rich text, an XHTML subset; `/C` is the fill.
MuPDF synthesizes the appearance from these entries, as for shapes (ADR 0041), and every reader draws a saved text box from that appearance.
MuPDF lays out plain text (`/Contents` with `/DA`) with its own simple code: one font (Helvetica, or a substitute that covers Latin, Greek and Cyrillic only), no right-to-left order and no line breaking by script.
For rich text it uses its HTML engine instead, the one behind `Story`, which orders bidirectional text, finds a font for each script among the fonts it can load (Android's own, which it embeds in the file) and chooses CJK forms by the text's `lang`.
The reader writes a box while it is open, before there is an annotation, in a text field that Android's keyboards, input methods and accessibility services can work with.

## Decision

- **The model**: a text box is an `AnnotationContent` of kind `FreeText` whose `color` is its text's (black when a file says nothing), `interiorColor` its fill, `borderWidth` its border, `fontSize` its size in points (12 when a file says nothing) and `callout` the point a callout points to, with its ending in `lineStart`.
  They are carried through binder, the edit log (format version 4) and the fake engine, which fits a box with fixed character widths (`FakeTextBoxes`).
- **Rich text, always**: the engine writes the text as `/Contents` and as `/RC` (`RichText.richTextOf`), one paragraph with a line break for each line, `dir="rtl"` when the text starts right to left and the `lang` its CJK characters are written in (Japanese with kana, Korean with hangul, Chinese by the device's language, Traditional where it does not say).
  `/DA` says Helvetica at the size and color, and `/DS` the same as CSS, with the text aligned to the side it starts on; `/DS` is written through the annotation's dictionary, as the binding's `setRichDefaults` has no native method (ADR 0002).
  Line ends become line breaks, and characters XML cannot hold (controls other than line breaks and tabs, and the noncharacters U+FFFE and U+FFFF) are dropped before writing (`RichText.cleaned`).
- **Fitting the box**: the engine lays the text out with `Story`, with MuPDF's own style for rich content and the box's `/DS`, from twice the border width in from the box's left and top edges to four times it in from its right edge, as `pdf-appearance.c` lays it out.
  The box is as wide as its longest line and a quarter of the size more, within the room it was given, and as high as its lines; a box narrower than its room keeps the side its text starts on.
  So the saved text never runs out of its box, whatever font MuPDF finds for it.
- **Writing**: the text box tool is an entry of `AnnotateTool` (ADR 0038) with two kinds, box and callout, each an `AnnotatingTool` with its own style in the settings (`ToolKind.TextBox`), red text at 12 points with no fill as shipped.
  A tap opens a box there, its text going from the tap towards the page's end for the way it is written, at most 216 points wide, 36 points from the edge and at least 48 points wide; while the box is empty it is laid out as the screen's layout goes.
  A drag across opens a box as wide as the drag, and a callout is dragged from what it points to to where its text goes; a tap with the callout kind says to drag instead.
  While a box is open, a tap anywhere on the pages finishes it, and so do choosing another tool, Done and Back; a box with nothing but space makes nothing.
- **The open box**: the text is written in a Compose text field over the page (`TextBoxes`), drawn at the page's zoom in the system's sans-serif font, at the size the page shows regardless of the font scale, with its border, fill and callout line drawn as the saved box will be; a box without a border shows a dashed outline meanwhile.
  The callout line is clipped at the box as MuPDF clips it (`calloutEnd`, a port of the clipping in `pdf_set_annotation_callout_point`).
  The style chosen in the sheet applies to the open box at once; the box takes the style as it is when it is finished.
  Colors go through the reading colors, so a box on dark paper looks as the saved one will.
- **Undo and redo** act on the open box's text first (its field's own undo history), and undo with nothing left to take back closes the box; once finished, the box is one edit like any other (ADR 0035).
- **The keyboard**: the bottom tool bar rises with the keyboard, so the style can be changed while writing; the side tool bar stays between the top bar and the keyboard, scrolling to the text box tool and its style while a box is open.
  The canvas counts the keyboard in what covers its bottom (`BarRoom.underAnnotating`), and the document scrolls so the open box stays above the keyboard and the bar, no further than its top reaching the top bar.

## Alternatives considered

- **Plain text only (`/Contents` and `/DA`)**: MuPDF would draw Hebrew and Arabic in the wrong order and Chinese, Japanese and Korean as missing glyphs; the saved box would not show what was written.
- **Writing our own appearance streams, as for ink (ADR 0040)**: MuPDF replaces them when it synthesizes the appearance again (moving or restyling, a later task), and other readers that rebuild an appearance from `/RC` or `/DA` would differ anyway.
- **The text field in the saved box's font**: the font MuPDF chooses for a script is not one Compose can be given; the line breaks of the open box and the saved one can differ by a word, which the width's slack absorbs.
- **A box that grows only as text is typed, with no room given by the tap**: there would be nowhere for a line to wrap, and the box would run off the page's edge.

## Consequences

- The saved box's text is in Helvetica for Latin scripts and in Android's fonts for others, embedded in the file, so a box in Chinese adds the subset of a CJK font to the file.
- A box made in another editor is read with its text color from `/DA` and its fill from `/C`; its rich text formatting is kept until the box is changed (a later task), when it becomes the box's one style.
- Logs of unsaved edits from the previous format are not replayed (ADR 0037), as for every change of format.

## Tests

- JVM: `CanvasTypingTest` (where a tap and a drag open boxes for each direction, the side kept, callouts, what a draft writes), `RichTextTest` (paragraphs, escaping, direction, CJK languages, dropped characters), `AnnotationContentTest` (normalizing text boxes), `EditLogFormatTest`, `SettingsRepositoryTest`.
- `DocumentEditingContract`: boxes and callouts written and read back with their styles, fitted within their room, on the fake, MuPDF in process and the isolated engine.
- Devices: `TextBoxTest` (a box tapped, typed and finished in the shipped style, an empty box making nothing, a callout dragged and finished by Done, the hint after a tap with the callout kind, undo and redo while writing, a style chosen while writing, right-to-left text from the tap); `CorpusTextMarkupTest` writes a box in Hebrew, Arabic, Japanese, Chinese, Korean and Latin (with a callout) and checks each is drawn filled with its text, and `tools/corpus/check-marked.py` checks in Poppler and Ghostscript that each saved box is drawn with its text inside its fill and that every font is embedded.
