/**
 * Builds the share card, public/og.png (1200×630): the wordmark, the tagline
 * and the TV's Home (docs/screenshots/home.png) fading in from the right.
 *
 *   node scripts/make-og-image.mjs
 *
 * Needs Playwright with Chromium, which is not a dependency of the website.
 */
import { createRequire } from "node:module";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const { chromium } = createRequire(import.meta.url)("playwright");
const web = join(dirname(fileURLToPath(import.meta.url)), "..");
const data = (path, type) => `data:${type};base64,${readFileSync(join(web, path)).toString("base64")}`;

// The wordmark's letters on the 5×7 grid, as in src/components/dotMatrix.ts.
const LETTERS = [
  ["#####", "#....", "#....", "####.", "#....", "#....", "#...."],
  ["#####", "#....", "#....", "####.", "#....", "#....", "#####"],
  ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."],
  [".###.", "#...#", "#....", "#....", "#....", "#...#", ".###."],
  ["#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
];
const dots = LETTERS.flatMap((rows, i) =>
  rows.flatMap((row, y) =>
    [...row].map((cell, x) => `<circle cx="${i * 7 + x + 0.5}" cy="${y + 0.5}" r=".42" opacity="${cell === "#" ? 1 : 0.08}"/>`),
  ),
).join("");

const html = `<!doctype html><style>
  @font-face { font-family: S; src: url(${data("public/fonts/schibsted-grotesk-variable.woff2", "font/woff2")}); font-weight: 400 900; }
  body { margin: 0; width: 1200px; height: 630px; position: relative; overflow: hidden; background: #0a0a0b; color: #f5f5f7; font-family: S; }
  body > * { position: absolute; }
  .home { left: 500px; top: 243px; width: 759px; -webkit-mask: linear-gradient(to right, transparent 2%, #000 50%); }
  .word { left: 64px; top: 95px; width: 560px; fill: #f5f5f7; }
  .line { left: 64px; top: 260px; font-size: 34px; color: #c7c9ce; }
  .mark { left: 64px; top: 518px; width: 56px; }
  .own { left: 136px; top: 518px; width: 300px; line-height: 28px; font-size: 22px; font-weight: 500; color: #9a9da3; }
</style>
<img class="home" src="${data("../../../docs/screenshots/home.png", "image/png")}">
<svg class="word" viewBox="0 0 33 7">${dots}</svg>
<div class="line">Movies &amp; shows, on your TV.</div>
<img class="mark" src="${data("public/logo.svg", "image/svg+xml")}">
<div class="own">Run by your household, on your own server.</div>`;

const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1200, height: 630 } });
await page.setContent(html);
await page.evaluate("document.fonts.ready");
await page.screenshot({ path: join(web, "public/og.png") });
await browser.close();
