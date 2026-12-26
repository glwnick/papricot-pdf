// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Reads the text of PDFs with pdf.js, as Firefox does, for the check of protected files (tools/corpus/check-protected.py).
//
// Usage: node text-pdfjs.mjs PDFJS_DIR PAGES < [{"path": ..., "password": ...}, ...]
// Writes a JSON list with, for each, the text of its first PAGES pages, or null if pdf.js does not open it.

import { readFileSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const [pdfjsDir, pages] = process.argv.slice(2);
const dist = join(pdfjsDir, "node_modules", "pdfjs-dist");
const pdfjs = await import(pathToFileURL(join(dist, "legacy", "build", "pdf.mjs")).href);

async function textOf({ path, password }) {
  const loading = pdfjs.getDocument({
    data: new Uint8Array(readFileSync(path)),
    password: password || undefined,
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
  } catch {
    return null;
  }
  const texts = [];
  for (let number = 1; number <= Math.min(Number(pages), document.numPages); number++) {
    try {
      const content = await (await document.getPage(number)).getTextContent();
      texts.push(content.items.map((item) => item.str ?? "").join(" "));
    } catch {
      texts.push(null);
    }
  }
  await loading.destroy();
  return texts;
}

const texts = [];
for (const one of JSON.parse(readFileSync(0, "utf8"))) texts.push(await textOf(one));
process.stdout.write(JSON.stringify(texts));
