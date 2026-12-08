/**
 * Up Next dismissals made on the TV ("Remove from Up Next", #648), read from
 * the profile's synced TV settings (`trakt_settings.dismissed_next_up_keys`)
 * so the website hides the same shows. Mirrors the TV's NextUpDismissal: a
 * dismissal records the last episode watched (the seed) and the episode Up
 * Next offered, and the show comes back by itself once newer history moves
 * the seed or Up Next offers a later episode. An entry stored without a
 * position (the TV's legacy keys) hides the show by id alone.
 */

/** ASCII unit separator, the TV's field separator. */
const SEPARATOR = "\u001f";

export type NextUpDismissal = {
  contentId: string;
  seedSeason: number | null;
  seedEpisode: number | null;
  season: number | null;
  episode: number | null;
  /** Whether the offered episode had aired when dismissed; null when not recorded. */
  hadAired: boolean | null;
  dismissedAtMs: number;
};

const toInt = (value: string | undefined): number | null => {
  if (value === undefined || !/^\d+$/.test(value.trim())) return null;
  return Number(value.trim());
};

/** One stored entry: the current encoding, or the legacy "id" / "id|s|e" keys. */
export const decodeNextUpDismissal = (raw: string): NextUpDismissal | null => {
  const value = raw.trim();
  if (!value) return null;
  if (!value.includes(SEPARATOR)) {
    const id = value.split("|")[0]!.trim();
    return id
      ? { contentId: id, seedSeason: null, seedEpisode: null, season: null, episode: null, hadAired: null, dismissedAtMs: 0 }
      : null;
  }
  const parts = value.split(SEPARATOR);
  const id = parts[0]?.trim();
  if (!id) return null;
  return {
    contentId: id,
    seedSeason: toInt(parts[1]),
    seedEpisode: toInt(parts[2]),
    season: toInt(parts[3]),
    episode: toInt(parts[4]),
    hadAired: parts[5] === "1" ? true : parts[5] === "0" ? false : null,
    dismissedAtMs: toInt(parts[6]) ?? 0,
  };
};

export const awaitingAirCheck = (dismissal: NextUpDismissal, season: number, episode: number): boolean =>
  dismissal.hadAired === false &&
  (order(dismissal.season, dismissal.episode) === null || order(dismissal.season, dismissal.episode) === order(season, episode));

const order = (season: number | null, episode: number | null): number | null =>
  season === null || episode === null ? null : season * 100_000 + episode;

/**
 * Whether a dismissal still hides the show, given where Up Next stands now:
 * the seed it continues from and the episode it offers. Unknowns don't bring
 * the show back. As on the TV, a dismissed episode that hadn't aired comes
 * back once that same episode has (`hasAired`; unknown keeps it hidden).
 */
export const dismissalHides = (
  dismissal: NextUpDismissal,
  current: { seedSeason: number; seedEpisode: number; season: number; episode: number; hasAired?: boolean | null }
): boolean => {
  const storedSeed = order(dismissal.seedSeason, dismissal.seedEpisode);
  const storedOffer = order(dismissal.season, dismissal.episode);
  if (storedSeed === null && storedOffer === null) return true;
  const seedMoved = storedSeed !== null && order(current.seedSeason, current.seedEpisode)! > storedSeed;
  const laterOffer = storedOffer !== null && order(current.season, current.episode)! > storedOffer;
  const dismissedEpisodeAired =
    dismissal.hadAired === false &&
    current.hasAired === true &&
    (storedOffer === null || order(current.season, current.episode) === storedOffer);
  return !(seedMoved || laterOffer || dismissedEpisodeAired);
};

/** The profile's dismissals by content id, from its TV settings document (newest entry per show wins). */
export const nextUpDismissalsFromTvSettings = (settings: unknown): Map<string, NextUpDismissal> => {
  const features = (settings as { features?: Record<string, Record<string, { value?: unknown }>> } | null)
    ?.features;
  const raw = features?.trakt_settings?.dismissed_next_up_keys?.value;
  const byId = new Map<string, NextUpDismissal>();
  if (!Array.isArray(raw)) return byId;
  for (const entry of raw) {
    if (typeof entry !== "string") continue;
    const dismissal = decodeNextUpDismissal(entry);
    if (!dismissal) continue;
    const seen = byId.get(dismissal.contentId);
    if (!seen || seen.dismissedAtMs <= dismissal.dismissedAtMs) byId.set(dismissal.contentId, dismissal);
  }
  return byId;
};
