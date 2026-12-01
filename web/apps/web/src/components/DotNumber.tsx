import { DOT_RADIUS, DOT_ROWS, dotMatrix, hasDotGlyphs } from "./dotMatrix";

/**
 * A figure set in the dot matrix the wordmark is drawn in: a screen's headline
 * numbers, not every number on it.
 *
 * The figure itself is real text, visually hidden, so a screen reader, find
 * in page and a copy all get "1,204"; the dots are drawn over it and hidden
 * from assistive technology. A value with a character the matrix has no glyph
 * for is set as plain text instead of throwing: these come from data.
 *
 * Sized in ems: the dots are one em tall, so the caller sets the size with
 * font-size, as for any other text.
 *
 * `spoken={false}` is for a figure a neighbour already says, such as a
 * progress bar's label: the text stays in the page but out of the
 * accessibility tree, so it isn't read twice.
 */
export function DotNumber({
  value,
  className = "",
  spoken = true,
}: {
  value: string;
  className?: string | undefined;
  spoken?: boolean | undefined;
}) {
  const hidden = spoken ? undefined : true;
  if (!hasDotGlyphs(value))
    return (
      <span className={className} aria-hidden={hidden}>
        {value}
      </span>
    );
  const { dots, width } = dotMatrix(value);
  return (
    <span
      className={`inline-flex min-w-0 max-w-full items-center ${className}`.trimEnd()}
      aria-hidden={hidden}
    >
      <span className="sr-only">{value}</span>
      <svg
        viewBox={`0 0 ${width} ${DOT_ROWS}`}
        aria-hidden="true"
        focusable="false"
        fill="currentColor"
        // One em tall, unless that is wider than the room it has: then it
        // scales down to fit, keeping its shape (a 5-digit count on a phone).
        style={{ width: `${width / DOT_ROWS}em`, maxWidth: "100%", height: "auto", aspectRatio: `${width} / ${DOT_ROWS}` }}
      >
        {dots.map(({ cx, cy }) => (
          <circle key={`${cx}-${cy}`} cx={cx} cy={cy} r={DOT_RADIUS} />
        ))}
      </svg>
    </span>
  );
}
