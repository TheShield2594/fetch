import { api, type WatchEvent } from "../../api";
import { PANEL_HISTORY_PAGE_SIZE } from "./useDetailPanel";
// `GET /watch/history` answers at most this many rows to one request.
const HISTORY_LIMIT_MAX = 200;

/**
 * A title's history from the newest play, enough whole pages to cover the
 * `shown` rows already on screen — so a reload after logging or deleting does
 * not fold a list the user paged through back to its first page — and whether
 * there is more past them. Past the API's cap it starts over from what one
 * request can hold, and "Show more" picks up from there.
 */
export async function fetchPanelHistory(
  imdbId: string,
  shown = 0,
  signal?: AbortSignal
): Promise<{ events: WatchEvent[]; hasMore: boolean }> {
  const pages = Math.max(1, Math.ceil(shown / PANEL_HISTORY_PAGE_SIZE));
  const limit = Math.min(HISTORY_LIMIT_MAX, pages * PANEL_HISTORY_PAGE_SIZE);
  const events = await api.getWatchHistory(limit, 0, { imdbId, signal });
  return { events, hasMore: events.length >= limit };
}
