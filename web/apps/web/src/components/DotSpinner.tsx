import type { CSSProperties } from "react";
import { DOT_RADIUS } from "./dotMatrix";

/*
 * "Working on it", in the wordmark's dots: a 3×3 patch of the matrix with one
 * lit dot walking the ring around its centre, the way a panel shows it is
 * busy. It stands in for the generic spinning arc everywhere a control or a
 * section is waiting, at the size the arc was.
 *
 * In the current text colour, so it sits in a button's label colour; red stays
 * for the full-page FetchLoader, the one wait that is the whole screen.
 * Decorative: whatever is busy says so in words (a label, `aria-busy`).
 * Under reduced motion the ring is drawn still, every dot half lit.
 */

/** The ring of eight around the centre, clockwise from the top left. */
const RING: readonly [number, number][] = [
  [0.5, 0.5],
  [1.5, 0.5],
  [2.5, 0.5],
  [2.5, 1.5],
  [2.5, 2.5],
  [1.5, 2.5],
  [0.5, 2.5],
  [0.5, 1.5],
];

export function DotSpinner({
  size = 16,
  className = "",
  style,
}: {
  /** Width and height in CSS px, as the icon it replaces took. */
  size?: number | undefined;
  className?: string | undefined;
  style?: CSSProperties | undefined;
}) {
  return (
    <svg
      viewBox="0 0 3 3"
      width={size}
      height={size}
      className={`dot-spinner flex-none ${className}`.trim()}
      style={style}
      aria-hidden="true"
      focusable="false"
    >
      {RING.map(([cx, cy], i) => (
        <circle key={i} cx={cx} cy={cy} r={DOT_RADIUS} style={{ "--dot-step": i } as CSSProperties} />
      ))}
      <circle cx={1.5} cy={1.5} r={DOT_RADIUS} className="dot-spinner-hub" />
    </svg>
  );
}
