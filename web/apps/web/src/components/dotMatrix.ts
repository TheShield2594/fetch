/*
 * The dot-matrix face the FETCH wordmark is set in, as data.
 *
 * Same 5×7 letterforms as the Android TV app's wordmark (the Doto face,
 * scripts/brand/generate_brand.py), drawn as circles so the website doesn't
 * ship a 450 kB font for a handful of characters and the dots stay round at the
 * rail's 16px.
 *
 * The face is a display accent, an echo of the wordmark, and not a text face.
 * It covers the capitals, the digits, the space, the full stop and the
 * apostrophe, because the public landing page sets its row labels in it, the
 * way a TV's channel guide labels its rows. Labels and numerals only: a
 * sentence set in dots is a sentence nobody reads, so prose stays in
 * Schibsted Grotesk.
 */

const GLYPHS: Record<string, readonly string[]> = {
  F: ["#####", "#....", "#....", "####.", "#....", "#....", "#...."],
  E: ["#####", "#....", "#....", "####.", "#....", "#....", "#####"],
  T: ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."],
  C: [".###.", "#...#", "#....", "#....", "#....", "#...#", ".###."],
  H: ["#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
  A: [".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"],
  B: ["####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."],
  D: ["####.", "#...#", "#...#", "#...#", "#...#", "#...#", "####."],
  G: [".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####"],
  I: [".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###."],
  J: ["..###", "...#.", "...#.", "...#.", "...#.", "#..#.", ".##.."],
  K: ["#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"],
  L: ["#....", "#....", "#....", "#....", "#....", "#....", "#####"],
  M: ["#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#"],
  N: ["#...#", "#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#"],
  O: [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
  P: ["####.", "#...#", "#...#", "####.", "#....", "#....", "#...."],
  Q: [".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#"],
  R: ["####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"],
  S: [".####", "#....", "#....", ".###.", "....#", "....#", "####."],
  U: ["#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
  V: ["#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."],
  W: ["#...#", "#...#", "#...#", "#.#.#", "#.#.#", "#.#.#", ".#.#."],
  X: ["#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"],
  Y: ["#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."],
  Z: ["#####", "....#", "...#.", "..#..", ".#...", "#....", "#####"],
  " ": [".....", ".....", ".....", ".....", ".....", ".....", "....."],
  ".": [".....", ".....", ".....", ".....", ".....", "..#..", "....."],
  "'": ["..#..", "..#..", ".....", ".....", ".....", ".....", "....."],
  // Two columns, not five: a full cell would set "1,204" as "1 , 204".
  ",": ["..", "..", "..", "..", "..", ".#", "#."],
  "/": ["....#", "....#", "...#.", "..#..", ".#...", "#....", "#...."],
  // One column, like the comma: the time in a listing ("6:30 PM") isn't spaced out.
  ":": [".", ".", "#", ".", "#", ".", "."],
  "0": [".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."],
  "1": ["..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."],
  "2": [".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"],
  "3": ["#####", "...#.", "..#..", "...#.", "....#", "#...#", ".###."],
  "4": ["...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."],
  "5": ["#####", "#....", "####.", "....#", "....#", "#...#", ".###."],
  "6": ["..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."],
  "7": ["#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."],
  "8": [".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."],
  "9": [".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."],
};

/** A glyph's width in dots, and the matrix's height. */
const GLYPH_WIDTH = 5;
export const DOT_ROWS = 7;

/** Two empty columns between characters: the wordmark is tracked out, as on the TV. */
export const DOT_PITCH = GLYPH_WIDTH + 2;

/** The radius each dot is drawn at, in the one-unit cell it sits in. */
export const DOT_RADIUS = 0.42;

export type Dot = {
  cx: number;
  cy: number;
  /** The dot's column across the whole run, from 0 — what a sweep is timed off. */
  column: number;
};

export function hasDotGlyphs(text: string): boolean {
  return [...text.toUpperCase()].every((char) => char in GLYPHS);
}

/**
 * The dots for `text`, and the width of the box they sit in.
 *
 * Characters outside the set throw rather than drawing a gap: a missing glyph
 * is a bug at the call site, and a numeral that silently lost a digit is a
 * wrong number on screen.
 */
export function dotMatrix(text: string): { dots: Dot[]; width: number } {
  const chars = [...text.toUpperCase()];
  // Each glyph advances by its own width plus the two-column gap. Every glyph
  // but the comma is five wide, so this is `index * DOT_PITCH` for them.
  let left = 0;
  const dots = chars.flatMap((char) => {
    const rows = GLYPHS[char];
    if (!rows) throw new Error(`No dot-matrix glyph for "${char}"`);
    const start = left;
    left += (rows[0]?.length ?? GLYPH_WIDTH) + (DOT_PITCH - GLYPH_WIDTH);
    return rows.flatMap((row, y) =>
      [...row].flatMap((cell, x) => {
        if (cell !== "#") return [];
        const column = start + x;
        return [{ cx: column + 0.5, cy: y + 0.5, column }];
      }),
    );
  });
  return { dots, width: Math.max(0, left - (DOT_PITCH - GLYPH_WIDTH)) };
}

/** One cell of the display: where it is, and whether `text` lights it. */
export type DotCell = { cx: number; cy: number; lit: boolean };

/**
 * Every cell `text` occupies, lit and unlit, the way a real panel shows its
 * dark dots with the power on. Spaces have no cells: there is nothing there.
 * The same layout as `dotMatrix`, so the lit cells are exactly its dots.
 */
export function dotGrid(text: string): { cells: DotCell[]; width: number } {
  const chars = [...text.toUpperCase()];
  let left = 0;
  const cells = chars.flatMap((char) => {
    const rows = GLYPHS[char];
    if (!rows) throw new Error(`No dot-matrix glyph for "${char}"`);
    const start = left;
    left += (rows[0]?.length ?? GLYPH_WIDTH) + (DOT_PITCH - GLYPH_WIDTH);
    if (char === " ") return [];
    return rows.flatMap((row, y) =>
      [...row].map((cell, x) => ({ cx: start + x + 0.5, cy: y + 0.5, lit: cell === "#" })),
    );
  });
  return { cells, width: Math.max(0, left - (DOT_PITCH - GLYPH_WIDTH)) };
}

