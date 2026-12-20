// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Prints the values of a PDF's text fields as pdf.js, as Firefox, reads them, for the round-trip checks of filled forms
// (tools/corpus/roundtrip.py --filled).
//
// Usage: node fields-pdfjs.mjs PDFJS_DIR PDF
// PDFJS_DIR is the Node project tools/interop/fetch.py installed pdf.js into. Writes a JSON object of each text field's
// full name and value to standard output; exits 1 if pdf.js cannot open the file.

import { readFileSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const [pdfjsDir, path] = process.argv.slice(2);
const dist = join(pdfjsDir, "node_modules", "pdfjs-dist");
const pdfjs = await import(pathToFileURL(join(dist, "legacy", "build", "pdf.mjs")).href);

const loading = pdfjs.getDocument({
    data: new Uint8Array(readFileSync(path)),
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

// From the widgets on the pages, which Firefox shows: the document's own list of fields is empty for some forms.
const values = {};
for (let number = 1; number <= document.numPages; number++) {
  const page = await document.getPage(number);
  for (const annotation of await page.getAnnotations()) {
    if (annotation.fieldType === "Tx") values[annotation.fieldName] = annotation.fieldValue ?? "";
  }
  page.cleanup();
}
process.stdout.write(JSON.stringify(values));
await loading.destroy();
