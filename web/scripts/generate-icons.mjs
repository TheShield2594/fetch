// Generates the app icons in apps/web/public/ from the mark in
// apps/web/public/logo.svg: the PWA icons (including the monochrome one), the
// installed app's long-press shortcut icons, and the .ico the browser tab
// falls back to.
//
// The assets are committed, so this only needs re-running when the mark
// changes. sharp is deliberately not a workspace dependency (a large native
// module that would be pulled into every CI run and Docker build for a script
// nobody runs day to day) — install it just for the run:
//
//   pnpm add -Dw sharp && node scripts/generate-icons.mjs && pnpm remove -w sharp

import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { loadSharp, logoSvg, maskableSvg, monochromeSvg, repoRoot, shortcutSvg } from "./brand.mjs";

const PUBLIC_DIR = join(repoRoot, "apps/web/public");

// Every icon but the maskable one is the rounded tile itself, filling the
// canvas edge to edge with transparent corners, the way the Android TV app's
// launcher icon is drawn. icon-512 is the `maskable` entry: Android may crop it
// to anything inside a circle 80% of its width, so it is a full-bleed square
// with the dog scaled down to sit inside that circle. The manifest declares
// `any` and `maskable` separately, so icon-512-full is what is shown whole.
const MASKABLE_GLYPH_SCALE = 0.72;
const TARGETS = [
  { file: "icons/icon-512.png", size: 512, maskable: true },
  { file: "icons/icon-512-full.png", size: 512 },
  { file: "icons/icon-192.png", size: 192 },
];
const ICO_SIZES = [16, 32, 48];

// One 96px icon per long-press shortcut (apps/web/src/pwa-shortcuts.ts names
// the files; pwa-shortcuts.test.ts fails if one is missing). The glyphs are the
// Lucide icons the app's own navigation draws for the same pages — compass,
// search, list, calendar-days — copied from lucide-react's icon data so this
// script needs nothing but sharp.
const SHORTCUT_SIZE = 96;
const SHORTCUT_GLYPHS = {
  "icons/shortcut-discover.png":
    '<circle cx="12" cy="12" r="10"/>' +
    '<path d="m16.24 7.76-1.804 5.411a2 2 0 0 1-1.265 1.265L7.76 16.24l1.804-5.411a2 2 0 0 1 1.265-1.265z"/>',
  "icons/shortcut-search.png": '<path d="m21 21-4.34-4.34"/><circle cx="11" cy="11" r="8"/>',
  "icons/shortcut-lists.png":
    '<path d="M3 5h.01"/><path d="M3 12h.01"/><path d="M3 19h.01"/>' +
    '<path d="M8 5h13"/><path d="M8 12h13"/><path d="M8 19h13"/>',
  "icons/shortcut-calendar.png":
    '<path d="M8 2v3"/><path d="M16 2v3"/><rect x="3" y="3" width="18" height="18" rx="2"/><path d="M3 9h18"/>' +
    '<path d="M8 13h.01"/><path d="M12 13h.01"/><path d="M16 13h.01"/>' +
    '<path d="M8 17h.01"/><path d="M12 17h.01"/><path d="M16 17h.01"/>',
};

const sharp = await loadSharp("generate-icons.mjs");
const tile = await logoSvg();
const maskable = await maskableSvg(MASKABLE_GLYPH_SCALE);

/** An SVG rendered at its final size, as PNG bytes. */
async function render(svg, size) {
  return sharp(svg, { density: Math.max(72, (size / 100) * 72 * 4) })
    .resize(size, size)
    .png({ compressionLevel: 9, effort: 10 })
    .toBuffer();
}

/**
 * The mark rendered at its final size, as PNG bytes. Rendered from the SVG at
 * each size rather than resized from one raster, so the small icons get their
 * own correctly sampled edges.
 */
async function icon(size, isMaskable = false) {
  return render(isMaskable ? maskable : tile, size);
}

/**
 * Packs PNGs into an .ico. Every browser that still reads .ico at all accepts
 * PNG-compressed entries, and they are a third the size of the BMP form.
 */
function ico(images) {
  const header = Buffer.alloc(6);
  header.writeUInt16LE(0, 0); // reserved
  header.writeUInt16LE(1, 2); // 1 = icon
  header.writeUInt16LE(images.length, 4);

  let offset = 6 + images.length * 16;
  const entries = images.map(({ size, data }) => {
    const entry = Buffer.alloc(16);
    entry.writeUInt8(size === 256 ? 0 : size, 0); // 0 means 256
    entry.writeUInt8(size === 256 ? 0 : size, 1);
    entry.writeUInt8(0, 2); // palette size: 0 for truecolour
    entry.writeUInt8(0, 3); // reserved
    entry.writeUInt16LE(1, 4); // colour planes
    entry.writeUInt16LE(32, 6); // bits per pixel
    entry.writeUInt32LE(data.length, 8);
    entry.writeUInt32LE(offset, 12);
    offset += data.length;
    return entry;
  });

  return Buffer.concat([header, ...entries, ...images.map((image) => image.data)]);
}

await mkdir(join(PUBLIC_DIR, "icons"), { recursive: true });

for (const target of TARGETS) {
  await writeFile(join(PUBLIC_DIR, target.file), await icon(target.size, target.maskable));
  console.log(`Wrote apps/web/public/${target.file}`);
}

// The `monochrome` icon: padded like the maskable one, since a themed launcher
// crops it the same way.
await writeFile(join(PUBLIC_DIR, "icons/icon-monochrome.png"), await render(await monochromeSvg(MASKABLE_GLYPH_SCALE), 512));
console.log("Wrote apps/web/public/icons/icon-monochrome.png");

for (const [file, glyph] of Object.entries(SHORTCUT_GLYPHS)) {
  await writeFile(join(PUBLIC_DIR, file), await render(await shortcutSvg(glyph), SHORTCUT_SIZE));
  console.log(`Wrote apps/web/public/${file}`);
}

const frames = [];
for (const size of ICO_SIZES) frames.push({ size, data: await icon(size) });
await writeFile(join(PUBLIC_DIR, "favicon.ico"), ico(frames));
console.log(`Wrote apps/web/public/favicon.ico (${ICO_SIZES.join(", ")}px)`);
