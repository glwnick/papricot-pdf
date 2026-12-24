// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Prints the values of a PDF's form fields as pdf.js, as Firefox, reads them, for the checks of filled forms
// (tools/corpus/roundtrip.py --filled, tools/corpus/check-filled.py).
//
// Usage: node fields-pdfjs.mjs PDFJS_DIR PDF
// PDFJS_DIR is the Node project tools/interop/fetch.py installed pdf.js into. Writes a JSON object
// to standard output: "values", each text field's full name and value, and "fields", what each widget holds by its object
// number: a text field its text, a combo or list box the values chosen, and a checkbox or radio button whether it is on.
// Exits 1 if pdf.js cannot open the file.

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

/** What the field of a widget holds; null for one that is not filled in. */
function heldBy(annotation) {
  const value = annotation.fieldValue;
  if (annotation.fieldType === "Tx") return value ?? "";
  if (annotation.fieldType === "Ch") return [value ?? []].flat();
  if (annotation.checkBox) return value === annotation.exportValue;
  if (annotation.radioButton) return value === annotation.buttonValue;
  return null;
}

// From the widgets on the pages, which Firefox shows: the document's own list of fields is empty for some forms.
const values = {};
const fields = {};
for (let number = 1; number <= document.numPages; number++) {
  const page = await document.getPage(number);
  for (const annotation of await page.getAnnotations()) {
    const held = heldBy(annotation);
    if (held === null) continue;
    if (annotation.fieldType === "Tx") values[annotation.fieldName] = held;
    fields[parseInt(annotation.id, 10)] = held;
  }
  page.cleanup();
}
process.stdout.write(JSON.stringify({ values, fields }));
await loading.destroy();
