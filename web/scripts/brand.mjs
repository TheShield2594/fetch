// Shared bits of the Fetch mark, for the two generators that rasterise it
// (generate-icons.mjs and generate-splash.mjs).
//
// The mark lives in apps/web/public/logo.svg — served as-is to browsers that
// prefer an SVG favicon, and the source every committed PNG below is rendered
// from. At ~4 kB it costs nothing to ship, unlike the 1.2 MB raster it replaced.

import { readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

export const repoRoot = join(dirname(fileURLToPath(import.meta.url)), "..");
export const LOGO_SVG = join(repoRoot, "apps/web/public/logo.svg");

/**
 * The mark as an SVG buffer, exactly as browsers get it: the dog on a rounded
 * Fetch-red tile, the same artwork as the Android TV launcher icon.
 */
export async function logoSvg() {
  return Buffer.from(await readFile(LOGO_SVG, "utf8"));
}

/**
 * The mark for a `maskable` icon: the tile runs to the square's edges, since the
 * platform supplies its own mask shape, and the dog is scaled by `glyphScale`
 * around the centre so it stays inside the 80% safe circle.
 */
export async function maskableSvg(glyphScale) {
  const svg = await readFile(LOGO_SVG, "utf8");
  const offset = 50 * (1 - glyphScale);
  return Buffer.from(
    svg
      .replace('rx="23"', 'rx="0"')
      .replace(
        /(<path fill="#fff"[^>]*\/>)/,
        `<g transform="translate(${offset} ${offset}) scale(${glyphScale})">$1</g>`
      )
  );
}

/**
 * The mark for a `monochrome` icon: the dog alone as a solid white silhouette
 * on transparent, scaled by `glyphScale` around the centre like the maskable
 * one. A themed launcher keeps only the alpha channel and paints it its own
 * colour, so the tile has to go — left in, it would be painted as a solid
 * square with no dog in it.
 */
export async function monochromeSvg(glyphScale) {
  const svg = await readFile(LOGO_SVG, "utf8");
  const glyph = svg.match(/<path fill="#fff"[^>]*\/>/);
  if (!glyph) throw new Error("logo.svg: no white glyph path to take the silhouette from");
  const offset = 50 * (1 - glyphScale);
  return Buffer.from(
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">` +
      `<g transform="translate(${offset} ${offset}) scale(${glyphScale})">${glyph[0]}</g></svg>`
  );
}

/**
 * A 24-unit Lucide glyph, as the app draws it (2px round strokes), in white on
 * the mark's own rounded Fetch-red tile — the long-press shortcuts' icons, so
 * each reads as part of the app it belongs to.
 */
export async function shortcutSvg(glyphNodes) {
  const svg = await readFile(LOGO_SVG, "utf8");
  const defs = svg.match(/<defs>[\s\S]*?<\/defs>/);
  const tile = svg.match(/<rect [^>]*fill="url\(#tile\)"\/>/);
  if (!defs || !tile) throw new Error("logo.svg: no tile to draw the shortcut icons on");
  // 24 units drawn at 2× is 48 of the tile's 100, centred: the size a glyph
  // takes on the app icon's tile without crowding its rounded corners.
  return Buffer.from(
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">${defs[0]}${tile[0]}` +
      `<g transform="translate(26 26) scale(2)" fill="none" stroke="#fff" stroke-width="2" ` +
      `stroke-linecap="round" stroke-linejoin="round">${glyphNodes}</g></svg>`
  );
}

/** Loads sharp, or explains how to install it for the length of one run. */
export async function loadSharp(script) {
  try {
    return (await import("sharp")).default;
  } catch {
    console.error(
      "sharp is not installed. Run:\n" +
        `  pnpm add -Dw sharp && node scripts/${script} && pnpm remove -w sharp`
    );
    process.exit(1);
  }
}
