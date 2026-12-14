# ADR 0039: Text markup

Status: accepted, 2026-12-14 (Phase 2 task 5).

## Context

Readers mark what they read: they highlight a passage, underline a phrase, strike out a word.
PDF has annotations for this, highlight, underline, strikeout and squiggly, each lying over the characters it marks through quad points, one quadrilateral for each piece of a line, so the mark follows text written at any angle.
Every viewer draws them, from their appearance streams or from the quad points.
The app already selects text with the corners of each character in reading order (ADR 0023), makes annotations through the engine with undo and redo (ADR 0035), and has an annotate mode with tools whose styles the settings keep (ADR 0038).
`PLAN.md` asks for the four marks from a text selection, in the chosen color, and for a tool that marks text as the finger moves over it.
Text in other directions must be marked as well as text from left to right: Hebrew and Arabic from right to left, Japanese and Chinese in vertical lines.

## Decision

- **Marks are markup annotations** made by the engine through `DocumentEdit.AddAnnotation`, with `AnnotationKind.Highlight`, `Underline`, `StrikeOut` or `Squiggly`, a color and opacity, the author name of the settings, and quad points (`markContent` in `TextMarkup.kt`).
  MuPDF writes their appearance streams as Acrobat draws them (`pdf-appearance.c`): a highlight fills each quad, multiplying the page's colors, with rounded ends; an underline and a strikeout are lines a seventh and three sevenths of the way up from the quad's lower edge; a squiggly line zigzags along the lower edge; lines are a sixteenth of the quad's height wide.
  So marks have a color and an opacity but no width of their own.
- **Quads come from the text** (`PageText.areas`, ADR 0023): one for each piece of a line, as high as its line, from where the first character starts to where the last ends, along the line.
  An area's upper and lower edges are where its characters have theirs, so a mark lies where its kind belongs in any direction: in a line from right to left, the quad starts on the right; in a vertical line it runs down.
  Vertical writing puts lines beside the text on its right; MuPDF reports vertical characters with their lower edge on the left, as if turned a quarter clockwise, so the engine mirrors them across their line (`TextLayoutReader`), and their lower edge, where an underline or a squiggly line goes, is on the right.
  Latin text turned on its side reads the same way to MuPDF; its rare marks also go on the right.
  One annotation holds at most 12,500 quads (`AnnotationContent.MAX_POINTS`), far more than a page has lines.
- **From a selection**: the menu of selected text (`SelectionMenu`, ADR 0023) offers Highlight after Copy, and Underline, Strikethrough and Squiggly underline after "Select all", where Android puts them in its overflow when they do not fit.
  A mark goes through `SignatureConsent.startEditing` (ADR 0036) like every way into editing, makes one annotation on each page of the selection, each its own step to undo, and gives the selection up once the pages show the mark.
  The marks are offered for PDF documents only, and for selections of at most 20 pages: a passage, not a document; "Select all" in a long document offers none.
- **The text tool** (`AnnotateTool.Text`, "Mark text") in annotate mode marks the text a pointer passes over, from where it went down to where it is, on that page, with the same pointers that draw (ADR 0038), and shows the mark while it moves, drawn as MuPDF will draw it (`markShape`, `drawMark`).
  A tap marks nothing; a second finger gives the mark up, as it gives a stroke up.
  It marks character by character, as a pen follows the finger, rather than word by word as a long press selects.
- **Styles**: each mark has its own tool in the settings (`AnnotatingTool.TextHighlight`, `Underline`, `StrikeOut`, `Squiggly`), whose color and opacity the selection menu and the text tool use: a highlight yellow, an underline blue, a strikeout red and a squiggly line green, all opaque, as other apps ship them.
  The text tool's sheet chooses which mark it makes (`text_mark` in `settings.proto`, a highlight when empty or unknown), each shown on a sample word on white paper in its own style, then its color and opacity; it has no widths.

## Alternatives considered

- **One annotation over a selection of several pages**: an annotation belongs to one page; one edit for several pages would need a new kind of edit in the engine, its journal and the unsaved-edits log, for selections that rarely leave a page.
  Kept as separate edits, each undone alone.
- **Marking word by word with the text tool**: faster for whole words, but a reader who starts in the middle of a word means it; a long press already selects by words.
- **Drawing marks ourselves (ink or our own appearance streams)**: marks would not be markup annotations that other apps list and export, and MuPDF's appearance streams are what other viewers expect.
- **Deciding the side of vertical lines from the characters (Japanese and Chinese letters upright, others turned)**: MuPDF's writing mode already says a line is vertical; a heuristic over scripts would misjudge mixed lines.

## Consequences

- `TextLayout`'s lower edge means where lines beside the text go, below a line written across and on the right of a vertical one; anything else using the corners' sides must follow that.
- Marks from the menu take the style of their own tool; changing a mark's color in the text tool's sheet changes it for the menu too, as one setting.
- A new kind of mark is an entry of `TextMark` with its tool in `AnnotatingTool`; Phase 2 task 13 adds PDFium and pdf.js to the renderers that must draw marks alike.

## Verification

- `DocumentEditingContract.markedTextKeepsItsQuadsInTheDirectionOfItsText`: each mark keeps its quads from left to right, from right to left, downwards and on a slant, on the fake, MuPDF in process and the isolated engine.
- `CorpusTextMarkupTest` (`:core:engine-ipc`): each mark over a Hebrew word (`pdfium/hebrew_mirrored.pdf`) and a vertical Japanese one (`verapdf/TWG test files/TWG test suite A008-pdfa1-pass-a.pdf`), through the corners of their characters, keeps its quads and changes only the pixels of its quad, a line only on its lower half, a highlight all the paper between the letters; each marked file is saved as the app saves.
- `tools/corpus/check-marked.py` (in `scripts/check-all.sh --device`): each saved file passes `roundtrip.py --annotated` and draws its mark alike in Poppler and Ghostscript, the same pixels but for one at its edges and nearly the same colors inside it.
- `PageTextTest.anAreaHasItsEdgesWhereItsLettersHaveThem` and `CorpusTextLayoutTest.japaneseInVerticalLinesReadsFromTheTop`: the edges of areas and of vertical characters.
- `MarkTextTest` (device): each mark from the selection menu in its own style and in a right-to-left line, no marks for a selection of too many pages, and the text tool marking across lines and backwards in the mark its sheet chose.
- `TextMarksTest` and `TextMarkupTest` (JVM): the shapes drawn for each mark and direction, and the annotation each mark makes.
