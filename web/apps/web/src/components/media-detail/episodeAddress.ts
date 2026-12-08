/*
 * The episode a title panel is opened at (#1304): `?title=series:tt0903747&episode=2x5`.
 *
 * The parameter's name lives in `titleAddress` with the title's, since the
 * shell's provider writes it; reading it lives here, with the panel that does,
 * so the parsing stays out of the cold-start bundle.
 */
export type EpisodeTarget = { season: number; episode: number };

/** `2x5` → season 2, episode 5. Anything but two positive integers is `null`. */
export function parseEpisodeParam(value: string | null | undefined): EpisodeTarget | null {
  const match = value ? /^(\d{1,4})x(\d{1,5})$/.exec(value) : null;
  if (!match) return null;
  const season = Number(match[1]);
  const episode = Number(match[2]);
  return season > 0 && episode > 0 ? { season, episode } : null;
}
