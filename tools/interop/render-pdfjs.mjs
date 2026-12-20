// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Renders pages of a PDF with pdf.js, as Firefox shows them, for the round-trip checks (tools/corpus/roundtrip.py).
//
// Usage: node render-pdfjs.mjs PDFJS_DIR PDF PAGES DPI OUT_DIR gray|color annotations|plain|forms
// With forms, form fields are drawn from their appearance streams too, as Firefox prints them; with annotations, as it
// shows them, where it lays its own fields over text fields and leaves them off the canvas.
// PDFJS_DIR is the Node project tools/interop/fetch.py installed pdf.js into. Writes OUT_DIR/p-0001.pgm (or .ppm in
// color) for pages 1..PAGES, as far as the document has them; exits 1 if pdf.js cannot open it.

import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const [pdfjsDir, path, pages, dpi, outDir, mode, annotations] = process.argv.slice(2);
const dist = join(pdfjsDir, "node_modules", "pdfjs-dist");
const pdfjs = await import(pathToFileURL(join(dist, "legacy", "build", "pdf.mjs")).href);

const loading = pdfjs.getDocument({
    data: new Uint8Array(readFileSync(path)),
    // Fonts a document does not embed, character maps and image decoders, from the package itself: nothing is fetched.
    standardFontDataUrl: join(dist, "standard_fonts") + "/",
    cMapUrl: join(dist, "cmaps") + "/",
    cMapPacked: true,
    wasmUrl: join(dist, "wasm") + "/",
    isEvalSupported: false,
    verbosity: 0,
});
let document;
try {
  document = await loading.promise;
} catch (e) {
  console.error(`pdf.js cannot open ${path}: ${e}`);
  process.exit(1);
}

const gray = mode === "gray";
const count = Math.min(Number(pages), document.numPages);
for (let number = 1; number <= count; number++) {
  const page = await document.getPage(number);
  const viewport = page.getViewport({ scale: Number(dpi) / 72 });
  const width = Math.ceil(viewport.width);
  const height = Math.ceil(viewport.height);
  const canvas = document.canvasFactory.create(width, height);
  const context = canvas.context;
  context.fillStyle = "white";
  context.fillRect(0, 0, width, height);
  await page.render({
    canvas: canvas.canvas,
    canvasContext: context,
    viewport,
    // As Firefox shows the page: every annotation's appearance, forms included, or none.
    annotationMode: {
      annotations: pdfjs.AnnotationMode.ENABLE_FORMS,
      forms: pdfjs.AnnotationMode.ENABLE,
    }[annotations] ?? pdfjs.AnnotationMode.DISABLE,
  }).promise;
  const rgba = context.getImageData(0, 0, width, height).data;
  const channels = gray ? 1 : 3;
  const pixels = Buffer.alloc(width * height * channels);
  for (let i = 0, o = 0; i < rgba.length; i += 4) {
    if (gray) {
      // As Pillow turns RGB into gray (ITU-R 601-2 luma).
      pixels[o++] = Math.round((rgba[i] * 299 + rgba[i + 1] * 587 + rgba[i + 2] * 114) / 1000);
    } else {
      pixels[o++] = rgba[i];
      pixels[o++] = rgba[i + 1];
      pixels[o++] = rgba[i + 2];
    }
  }
  const header = Buffer.from(`${gray ? "P5" : "P6"}\n${width} ${height}\n255\n`);
  const name = `p-${String(number).padStart(4, "0")}.${gray ? "pgm" : "ppm"}`;
  writeFileSync(join(outDir, name), Buffer.concat([header, pixels]));
  page.cleanup();
}
await loading.destroy();
