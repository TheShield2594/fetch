import type { MediaType } from "../../api";

/*
 * The address of a title.
 *
 * The detail panel is the central surface of the app and it used to have no
 * URL: its state was a `useState` inside whichever page had opened it, mounted
 * once per page. Back did not close it, a recommendation hop left no trail, and
 * a title could not be bookmarked, reloaded, or linked from a notification.
 *
 * It is a search parameter rather than a route of its own because the panel is
 * an overlay: the page underneath is still the page, and `/calendar?title=…`
 * says both things — where you are and what is open on top of it. A path such
 * as `/title/series/tt123` would have to pick a page to draw behind a cold
 * load, and would unmount the one that was there on every open.
 */
export const TITLE_PARAM = "title";
/** `2x5`, beside a series' title: open it at that episode (#1304). Read by `episodeAddress`. */
export const EPISODE_PARAM = "episode";

export type TitleRef = { type: MediaType; imdbId: string };

/** `series:tt0903747` — the type leads so an id containing a colon still parses. */
export const titleParamValue = (ref: TitleRef): string => `${ref.type}:${ref.imdbId}`;

export function parseTitleParam(value: string | null): TitleRef | null {
  if (!value) return null;
  const at = value.indexOf(":");
  if (at < 0) return null;
  const type = value.slice(0, at);
  const imdbId = value.slice(at + 1).trim();
  if ((type !== "movie" && type !== "series") || !imdbId) return null;
  return { type, imdbId };
}

/** A link to `pathname` with a title open over it — for anything that isn't a click handler. */
export function titleHref(pathname: string, ref: TitleRef): string {
  return `${pathname}?${new URLSearchParams({ [TITLE_PARAM]: titleParamValue(ref) })}`;
}
