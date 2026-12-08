/**
 * A title's place in a ranked list (#1268), for a poster's top-left corner:
 * the list view's card `marker`, and the shared page's poster. A dark disc
 * whatever the theme, as the AI marker is, since it sits on artwork.
 */
export function RankBadge({ rank }: { rank: number }) {
  return (
    <span
      data-testid="rank-badge"
      role="img"
      aria-label={`Number ${rank}`}
      className="inline-flex h-6 min-w-6 items-center justify-center rounded-full px-1.5 text-xs font-bold tabular-nums text-white"
      style={{ background: "rgba(0,0,0,0.7)" }}
    >
      <span aria-hidden="true">{rank}</span>
    </span>
  );
}
