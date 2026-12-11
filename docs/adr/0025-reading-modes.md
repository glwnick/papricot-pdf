# ADR 0025: Reading modes

Status: accepted, 2026-12-07 (Phase 1 item 19).

## Context

Phase 1 item 19 asks for reading modes: night, which turns text and backgrounds over but keeps images natural, sepia, and colors of the reader's own choice.
The colors are applied while drawing, so switching modes renders no page again, and the app theme stays a separate setting (docs/design.md section 3.3).
Images on a mixed page must look unchanged in night mode, with pixel tests in each mode on Android 9 and on API 37.
`PLAN.md` planned a `RuntimeShader` from Android 13 with a color matrix before it, and images kept natural "through engine render options".

## Decision

### Colors

- **One color matrix on all Android versions** (`PageColors.matrix`), applied as a `ColorFilter` when a page image is drawn.
  Each channel goes from the mode's ink at 0 to its paper at 1: `out = ink + (paper - ink) * in`, so white becomes paper, black becomes ink, and grays fall between.
  On paper darker than ink this turns brightness over, and with it every hue to its opposite, so the page is first turned half way round the color wheel (the hue-rotate(180) matrix), which keeps brightness: blue links stay blue and red notes stay red.
  This is everything a shader would do for these modes, so no `RuntimeShader` was written (a deviation from `PLAN.md`): one path is simpler, the same on Android 9 and 17, and costs the GPU nothing a shader would not.
- **The modes**: original colors (no filter at all), night (light gray ink on near-black paper, 12.2 to 1), sepia (dark brown on warm paper, 11.0 to 1), and custom, with 8 papers and 8 inks to choose from and amber on navy until the reader picks.
- **Settings**: `reading_mode`, `custom_paper` and `custom_ink` in `settings.proto`, where zero means the shipped default (original colors, and the default custom colors).
  The mode is one setting for all documents, as the reader's surroundings decide it, not the document.
  The viewer waits for the settings before it draws the first page, so a document opened at night never flashes white.

### Pictures

- **The engine reports where a page shows pictures**: `DocumentSession.areas(page, PageAreaKind.Pictures)`.
  `textBlocks(page)` (ADR 0016) became `areas(page, PageAreaKind.TextBlocks)`, so one call with one reply type serves both, and later kinds, across the isolated engine's binder (`BoxesReply`).
  Each kind has its own bound (`max`): 8,192 text blocks, 512 pictures; a page with more pictures is a pattern of tiny images, not pictures to read.
- **MuPDF finds them in the page's cached display list** (structured text with `preserve-images,clip`), outside the document lock like a render, so a page that was just rendered costs no second interpretation of its content.
  Each picture is the part of its image the clipping shows.
  Image masks and one-bit images are left out, as they are drawn like text (stencilled logos, scanned line art) and must take the mode's ink; MuPDF itself leaves out images less than half opaque (watermarks, effects).
- **Not engine render options**: rendering images separately would cost a second render of every page in every mode and would make switching modes render again; drawing the same image twice, once filtered and once clipped to the pictures without the filter, costs neither.
- **A scan takes the colors**: a picture covering at least 80% of its page (`PageColors.SCAN_SHARE`) is a scanned page, whose paper and text are read in the mode's colors like any other page.
- **Pictures cover whole pixels outward** (`coverAt`): MuPDF grid-fits upright images outward, so a clip rounded to the nearest pixel left a half-filtered line at a photo's edge.
  A slack of 0.01 pixels keeps a rounding error in points from adding a pixel the image does not reach.
- **A page waits for its pictures**: in a reading mode it shows paper until they are known, so a photo never shows turned over for a moment.
  Pictures stay known while the reader changes from one mode to another, and are forgotten in original colors.
- **Thumbnails and the page scroller's previews are colored the same way**, and ask for a page's pictures only once its small image has arrived, so the question finds the page's display list already made.
  The pictures of the last 64 pages are kept (`SessionPictures`).

### On the page

- Selection, its handles and the keyboard focus frame of links take the lighter of the theme's two primary colors (`primary` and `inversePrimary`) on dark paper and the darker on light paper (`onPaperColor`), so they stand out in every mode.
- Search marks keep their yellow and orange, drawn over the filtered page.

### The sheet

- "Reading mode…" in the viewer's menu opens a bottom sheet: four rows with a radio button and a sample ("Aa" in the mode's ink on its paper), and below them, for custom, the paper and text swatches.
- Every choice applies at once, so the reader sees it on the page behind the sheet.
- Swatches are 48 dp circles, 4 dp apart, in balanced rows that fill the sheet's width; the chosen one has a 2 dp ring 2 dp outside it, and each has the color's name for TalkBack.
- Custom colors with less than 4.5 to 1 contrast show "Text may be hard to read in these colors.", but stay allowed: some readers want low contrast on purpose.
- The sheet ends with "Pictures keep their own colors.", so a reader who sees a natural photo on a dark page knows it is meant.

### Tests

- The app's instrumented tests start with default settings as well as an empty history (`FreshInstallRule`, formerly `EmptyHistoryRule`), through a debug-only Hilt entry point; a mode left on by hand on an emulator had failed `:app`'s pixel tests.
- Found on the way: on Android 9, `CorpusEngineTest` sometimes sent a file to an engine that had just crashed, as `IBinder.isBinderAlive` turns false only when the death notice is handled.
  `EngineConnection.isAlive` asks the engine with `pingBinder` instead, which costs one binder round trip; `fileTheEngineMayNotReceiveOpensRightAfterACrash` reproduces it.

## Alternatives considered

- **`RuntimeShader` from Android 13**: the same result as the matrix for paper and ink colors, with a second path to test and a shader to compile on the first frame (ADR 0010).
  It would be needed for something a matrix cannot do, such as keeping pictures natural inside the shader from a mask; the clip does that without one.
- **Inverting lightness in another color space (for example OKLab)**: keeps hues a little more faithfully, but needs a shader and costs per pixel; the hue-rotated matrix keeps links, highlights and colored text readable, which is what reading needs.
- **Rendering pages with images left out, then the images alone**: two renders per page and a render on every mode change, against the acceptance criteria.
- **A mode per document**: night or day is about the room, not the file; a per-document mode would surprise more often than it helps.
- **Treating every image as a picture**: scans would stay white at night, and logos drawn as image masks would vanish into dark paper.

## Consequences

- Switching modes draws the same images again with another filter; no page is rendered again, and the pixel tests check it.
- In a reading mode, a page's first frame waits for one more engine call after its image: 2.9 ms through the isolated engine on the phone emulator and 4.4 ms on Android 9 for a rendered text page, 0.4 and 1.1 ms for a dense drawing, and the engine's display list cache is used by pictures as well as renders.
- An image that is a picture only in part (a photo with a large white frame inside the same image) keeps its frame white at night.
- A scanned page with a photo on it takes the mode's colors as a whole, photo included.
- Drawing a page in a reading mode costs a filtered draw plus one unfiltered draw per picture, clipped to it.

## Verification

- JVM tests: `PageColorsTest` (white to paper, black to ink, grays between, hues kept at night, contrast of the shipped modes, the scan rule), `PageGeometryTest` (outward covers), `ReadingColorsViewModelTest`, `SettingsRepositoryTest`.
- Engine contract, on the fake, MuPDF in process and the isolated engine: `picturesAreImagesInTheirOwnColorsAsClipped`, `aScanIsOnePictureOverTheWholePage`, `aPageWithoutImagesHasNoPictures` on `pictures.pdf` (written by `tools/fixtures/make_pictures.py`: text, a clipped photo, an image mask, a faint watermark and a scan).
- Pixel tests (`ReadingModesTest`, on Android 9 and API 37): each mode colors paper and ink while the photo keeps its colors; a document opens in the stored mode on its first frame; changing the mode renders no page again; a scan takes the colors; thumbnails keep pictures in their own colors.
- Benchmarks (`EngineBenchmark.picturesText` and `picturesVector`, in process and remote, baselines on both emulators): the pictures of a rendered text page and of a dense drawing.
- Screenshots reviewed: every mode, the sheet with its low-contrast warning, light and dark theme, thumbnails, the scroller's preview, search marks and selection, right to left, 200% font, tablet and Android 9.
