/*
 * The front page's dot-matrix display, drawn on a canvas.
 *
 * Two things are drawn here, both on the same dot pitch and radius as
 * `dotMatrix.ts`, so they match the SVG letterforms everywhere else:
 *
 *   - text, lit and unlit dots alike, as a panel looks with the power on;
 *   - a picture as a coarse mosaic of coloured dots (the Press Play row's
 *     candidates), resolving into the picture itself.
 *
 * Every dot is one pre-drawn sprite: a solid core and a soft phosphor halo.
 * Drawing a few hundred sprites is cheap enough for 60fps on a mid-range
 * phone, and nothing is drawn at all unless something is changing: a still
 * display is one frame.
 *
 * The canvas is decoration. Callers mark it aria-hidden and put the same
 * words in the DOM as text.
 */

import { DOT_RADIUS, DOT_ROWS, dotGrid, type DotCell } from "../components/dotMatrix";

/** A dot's colour as 0–255 channels. */
export type Rgb = readonly [number, number, number];

/** White phosphor: the panel's text. */
export const PHOSPHOR_WHITE: Rgb = [245, 245, 245];

/** How bright an unlit dot sits: there, but only just. */
export const UNLIT = 0.08;

/** How long a ripple runs, in ms, and how fast its front travels, in CSS px per ms. */
export const RIPPLE_MS = 900;
const RIPPLE_SPEED = 0.6;
/** How wide the ripple's front is, and how far the glow around the ring reaches, in CSS px. */
const RIPPLE_WIDTH = 48;
const GLOW_REACH = 220;

/** Where focus landed, relative to the canvas, and when. */
export type Ripple = { x: number; y: number; start: number };

/**
 * How much brighter a dot `distance` CSS px from the focus ring is, `elapsed`
 * ms after focus arrived: a glow around the ring itself and a soft front
 * travelling outwards, both fading to nothing by `RIPPLE_MS`.
 */
export function rippleBoost(distance: number, elapsed: number): number {
  if (elapsed < 0 || elapsed >= RIPPLE_MS) return 0;
  const fade = 1 - elapsed / RIPPLE_MS;
  const front = elapsed * RIPPLE_SPEED;
  const wave = Math.exp(-((distance - front) ** 2) / (2 * RIPPLE_WIDTH ** 2));
  const glow = Math.exp(-distance / GLOW_REACH);
  return fade * (0.55 * wave + 0.3 * glow);
}

/** A dot drawn as a solid core with a phosphor halo, once per colour and size. */
function dotSprite(color: Rgb, pixels: number): HTMLCanvasElement {
  const size = Math.max(2, Math.ceil(pixels));
  const sprite = document.createElement("canvas");
  sprite.width = sprite.height = size;
  const ctx = sprite.getContext("2d");
  if (!ctx) return sprite;
  const c = size / 2;
  const [r, g, b] = color;
  // The core is DOT_RADIUS of a unit cell; the sprite is 2 cells wide, so the
  // halo has a cell's worth of room to fade over.
  const core = (DOT_RADIUS / 2) * size;
  const halo = ctx.createRadialGradient(c, c, core * 0.95, c, c, c * 0.72);
  halo.addColorStop(0, `rgba(${r},${g},${b},0.14)`);
  halo.addColorStop(1, `rgba(${r},${g},${b},0)`);
  ctx.fillStyle = halo;
  ctx.fillRect(0, 0, size, size);
  ctx.fillStyle = `rgb(${r},${g},${b})`;
  ctx.beginPath();
  ctx.arc(c, c, core, 0, Math.PI * 2);
  ctx.fill();
  return sprite;
}

/** The device pixel ratio to draw at: sharp, but never more than 2x the work. */
const pixelRatio = () => Math.min(2, Math.max(1, window.devicePixelRatio || 1));

/**
 * Sizes `canvas` to its CSS box at the device's pixel ratio and returns the
 * 2D context, or null where there is no canvas (the caller falls back to SVG).
 */
export function fitCanvas(canvas: HTMLCanvasElement, cssWidth: number, cssHeight: number) {
  const ctx = canvas.getContext("2d");
  if (!ctx) return null;
  const ratio = pixelRatio();
  const w = Math.max(1, Math.round(cssWidth * ratio));
  const h = Math.max(1, Math.round(cssHeight * ratio));
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w;
    canvas.height = h;
  }
  ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
  return ctx;
}

/**
 * Text on the panel. Built once per text; `draw` paints a frame for a given
 * ripple (or none) at the canvas's current size.
 */
export class TextDisplay {
  readonly cells: DotCell[];
  readonly columns: number;
  private sprite: HTMLCanvasElement | null = null;
  private spriteFor = 0;

  constructor(
    text: string,
    private readonly color: Rgb = PHOSPHOR_WHITE,
  ) {
    const { cells, width } = dotGrid(text);
    this.cells = cells;
    this.columns = width;
  }

  /** Height over width, for the element's aspect ratio. */
  get aspect(): number {
    return DOT_ROWS / this.columns;
  }

  draw(ctx: CanvasRenderingContext2D, cssWidth: number, ripple: Ripple | null, now: number): void {
    const unit = cssWidth / this.columns;
    const spritePx = unit * 2 * pixelRatio();
    if (!this.sprite || Math.abs(this.spriteFor - spritePx) > 0.5) {
      this.sprite = dotSprite(this.color, spritePx);
      this.spriteFor = spritePx;
    }
    ctx.clearRect(0, 0, cssWidth, unit * DOT_ROWS);
    const sprite = this.sprite;
    const elapsed = ripple ? now - ripple.start : RIPPLE_MS;
    for (const cell of this.cells) {
      const x = cell.cx * unit;
      const y = cell.cy * unit;
      const boost = ripple ? rippleBoost(Math.hypot(x - ripple.x, y - ripple.y), elapsed) : 0;
      // A lit dot can't get brighter than lit; it swells a little instead.
      const alpha = cell.lit ? 1 : Math.min(1, UNLIT + boost * 0.6);
      const scale = cell.lit ? 1 + boost * 0.35 : 1;
      const size = unit * 2 * scale;
      ctx.globalAlpha = alpha;
      ctx.drawImage(sprite, x - size / 2, y - size / 2, size, size);
    }
    ctx.globalAlpha = 1;
  }
}

/**
 * A picture's colours sampled down to `columns` × `rows` dots, for the
 * mosaic. Each dot is the average colour of its patch, lifted a little so a
 * dark frame still reads as lit phosphor rather than as holes.
 */
export function sampleMosaic(image: CanvasImageSource, columns: number, rows: number): Rgb[] {
  const sample = document.createElement("canvas");
  sample.width = columns;
  sample.height = rows;
  const ctx = sample.getContext("2d", { willReadFrequently: true });
  if (!ctx) return [];
  ctx.imageSmoothingQuality = "high";
  ctx.drawImage(image, 0, 0, columns, rows);
  const { data } = ctx.getImageData(0, 0, columns, rows);
  const out: Rgb[] = [];
  for (let i = 0; i < data.length; i += 4) {
    const lift = (v: number) => Math.round(28 + (v * (255 - 28)) / 255);
    out.push([lift(data[i] ?? 0), lift(data[i + 1] ?? 0), lift(data[i + 2] ?? 0)]);
  }
  return out;
}

/** Paints a sampled mosaic across the whole canvas. */
export function drawMosaic(
  ctx: CanvasRenderingContext2D,
  colors: Rgb[],
  columns: number,
  rows: number,
  cssWidth: number,
  cssHeight: number,
): void {
  ctx.clearRect(0, 0, cssWidth, cssHeight);
  const unitX = cssWidth / columns;
  const unitY = cssHeight / rows;
  const radius = Math.min(unitX, unitY) * DOT_RADIUS;
  for (let row = 0; row < rows; row++) {
    for (let col = 0; col < columns; col++) {
      const color = colors[row * columns + col];
      if (!color) continue;
      ctx.fillStyle = `rgb(${color[0]},${color[1]},${color[2]})`;
      ctx.beginPath();
      ctx.arc((col + 0.5) * unitX, (row + 0.5) * unitY, radius, 0, Math.PI * 2);
      ctx.fill();
    }
  }
}
