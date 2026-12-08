import type { CSSProperties } from "react";

/**
 * The rail's labels fade with it rather than popping (#1094): out on the fast
 * tier as it closes, and in a beat after it starts to open, once there is
 * width for them. Reduced motion collapses both to instant (index.css).
 * Shared by the rail's rows, its section labels, the wordmark and the profile
 * row in its footer.
 */
export const RAIL_LABEL_FADE = "transition-opacity duration-fast";

export const railLabelStyle = (expanded: boolean): CSSProperties => ({
  opacity: expanded ? 1 : 0,
  transitionDelay: expanded ? "var(--duration-fast)" : "0ms",
});
