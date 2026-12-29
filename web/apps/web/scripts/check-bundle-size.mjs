#!/usr/bin/env node
// Fails the build when the code a cold start downloads grows past its budget,
// or when that code includes anything from Settings.
//
// "A cold start" is what dist/index.html asks for before the app can paint: the
// entry script and every chunk it lists as a modulepreload. Lazy chunks are not
// counted — a page nobody opens costs nothing — which is also why a Settings
// module showing up here is an error rather than a size question: it means a
// static import has dragged a lazy page's code into the entry graph, the way
// the profile sheet once rode in on `api/types.ts` (#531).
//
// Sizes are gzip, since that is what crosses the wire. The budgets sit a little
// above the measured size so routine growth passes and a regression of the
// kind above (tens of kB) does not; raise them on purpose, with the reason in
// the commit, rather than to make a red build go green.
//
// Usage: node scripts/check-bundle-size.mjs [distDir] [--report]   (run after `vite build`;
// --report also lists every chunk by gzipped size)
import { readFileSync, readdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { gzipSync } from "node:zlib";

const BUDGET_KB = {
  // The entry script alone. 36, from 135 (#1735): the Shelf's page is its own
  // chunk now, and the entry measures 34.1 kB. The old budget dated from before
  // the vendor split and would have passed anything.
  entry: 36,
  // Entry plus every modulepreload: everything fetched before the first paint.
  // 148: the shell fixes in #1058/#1062/#1064/#1066/#1067/#1068 add real UI to the
  // top bar, the rail and the update prompt, and 146.5 had no slack left — main
  // measures 146.5 to the byte, so the next honest shell change tripped it by
  // tens of bytes. Raised on purpose, with room for one more shell-sized change.
  // 150: batch nav-2 (#1070/#1076/#1080) spent that room and 248 bytes more —
  // main measured 147.99 — on the touch tablet's rail (its pin query, the touch
  // copy of the tip) and the banners' height reveal, both in the entry chunk
  // because the rail and the offline banner are shell. Raised with room for one
  // more shell-sized change, for the same reason as last time.
  // 151: batch settings-3's "Match system" theme (#1078) spent 75 bytes —
  // main measured 149.99 (153,593 B), the batch 150.07 (153,668 B) — on the
  // choice/applied split and the prefers-color-scheme listener in useTheme and
  // the extra option in ThemePicker, both on the cold-start path because the
  // theme is applied by the shell and the profile menu is eager. Higher
  // contrast (#1326) was kept out of it: its runtime lives in theme-init.js
  // (inlined HTML, not counted) and a lazy Settings hook. Raised with room
  // for one more shell-sized change.
  // Batch nav-5 (#1304), measured on top of that: it puts a series' episode
  // in the URL beside its title (`&episode=2x5`), and the provider that owns
  // that address is shell, so writing, replacing and dropping the parameter
  // adds about 73 bytes to the entry chunk. Everything else in that batch (the
  // palette, the panel, the parsing) stays in lazy chunks. It fits in the room
  // 151 left, so the budget is not raised again.
  // 171: the website's translation layer (#1175) adds the approved i18next
  // and react-i18next, and they have to be on the cold start: the shell —
  // rail, top bar, tab bar — renders its words through t() on the first
  // paint. main measured 150.73 kB (154,349 B), the batch 169.75 kB
  // (173,827 B): i18next's core is 15.5 kB on its own, and the entry grew
  // 3.5 kB for useTranslation, the English catalogue and the calls. Already
  // the lean setup — the catalogue imported statically, initReactI18next and
  // useTranslation only, no detector or backend plugin. Raised with room for
  // one more shell-sized change.
  // 172: main had spent that room, measuring 170.99 kB (175,096 B), 8 bytes under.
  // The shared `plural` helper (one copy instead of thirteen) moved into the
  // entry because the profile sheet is eager, adding 30 bytes (175,126 B,
  // 171.02 kB) for its default plural form and the module boundary. Raised
  // with room for one more shell-sized change.
  // 173: react-router 8.5.3 -> 8.5.4 (Dependabot's npm group, #1514) grows the
  // vendor chunk by 193 bytes; main measured 171.84 kB (175,966 B), the bump
  // 172.04 kB (176,166 B), 38 bytes over. The router is on the cold start by
  // design (it renders the shell), so a patch release of it is not a leak to
  // chase. Raised with room for one more change of that size.
  // 152: down on purpose (#1735). The Shelf left the entry for a chunk of its
  // own, which index.html starts early, so the other pages no longer download
  // it first: 172.3 kB in 13 files became 149.4 kB in 8. Lower it again with
  // each gain.
  initial: 152,
};

// Chunk names that must never be on the cold-start path. A chunk is named after
// one of its modules, so this only catches a leak that brings its namesake
// along; the #531 leak arrived in a chunk named `exportDownload`, which is what
// the size budgets are for (it added 29 files and ~15 kB).
const FORBIDDEN = /^(SettingsPage|ProfilePage|ProfileSheet|[A-Za-z]+Settings)-/;

const args = process.argv.slice(2);
const report = args.includes("--report");
const distDir = resolve(args.find((arg) => !arg.startsWith("--")) ?? "dist");
const html = readFileSync(join(distDir, "index.html"), "utf8");

const entryMatch = html.match(/<script[^>]+type="module"[^>]+src="\/?([^"]+)"/);
if (!entryMatch) {
  console.error("check-bundle-size: no module entry script found in index.html");
  process.exit(1);
}
const entry = entryMatch[1];
const preloads = [...html.matchAll(/<link[^>]+rel="modulepreload"[^>]+href="\/?([^"]+)"/g)].map((m) => m[1]);

const gzipKb = (file) => gzipSync(readFileSync(join(distDir, file))).length / 1024;
const fmt = (kb) => `${kb.toFixed(1)} kB`;

const entryKb = gzipKb(entry);
const files = [entry, ...preloads.filter((file) => file !== entry)];
const initialKb = files.reduce((sum, file) => sum + gzipKb(file), 0);

const problems = [];
const base = (file) => file.split("/").pop();
const forbidden = files.filter((file) => FORBIDDEN.test(base(file)));
if (forbidden.length > 0) {
  problems.push(`settings code is on the cold-start path: ${forbidden.map(base).join(", ")}`);
}
if (entryKb > BUDGET_KB.entry) {
  problems.push(`entry chunk is ${fmt(entryKb)} gzipped, over its ${BUDGET_KB.entry} kB budget`);
}
if (initialKb > BUDGET_KB.initial) {
  problems.push(`cold start is ${fmt(initialKb)} gzipped, over its ${BUDGET_KB.initial} kB budget`);
}

// What every install downloads for offline use must not include the two files
// vite.config.ts leaves out: a rename there would put them back unnoticed.
const worker = readFileSync(join(distDir, "sw.js"), "utf8");
for (const [name, pattern] of [["the share image", /["'`]\/?og\.png/], ["the Sentry SDK", /assets\/(sentry-sdk|esm)-/]]) {
  if (pattern.test(worker)) problems.push(`${name} is in the service worker's precache`);
}
if (!readdirSync(join(distDir, "assets")).some((file) => file.startsWith("sentry-sdk-"))) {
  problems.push("no sentry-sdk chunk: the Sentry SDK is in one the precache may include");
}

console.log(`entry ${base(entry)}: ${fmt(entryKb)} gzip (budget ${BUDGET_KB.entry} kB)`);
console.log(`cold start, ${files.length} files: ${fmt(initialKb)} gzip (budget ${BUDGET_KB.initial} kB)`);
for (const file of preloads) console.log(`  preload ${base(file)}: ${fmt(gzipKb(file))}`);

// Every chunk, largest first, so a CI log answers "what grew" without a rebuild.
if (report) {
  const all = readdirSync(join(distDir, "assets"))
    .filter((f) => f.endsWith(".js"))
    .map((f) => [f, gzipKb(join("assets", f))])
    .sort((a, b) => b[1] - a[1]);
  for (const [f, kb] of all) console.log(`  ${f}: ${fmt(kb)}`);
}

if (problems.length > 0) {
  for (const problem of problems) console.error(`check-bundle-size: ${problem}`);
  process.exit(1);
}
