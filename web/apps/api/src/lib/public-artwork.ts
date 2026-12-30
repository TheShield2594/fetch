/**
 * Where posters and backgrounds are published for anyone to load: the
 * databases the TV, its addons and this server take artwork from.
 */
const PUBLIC_ARTWORK_HOSTS = new Set([
  "image.tmdb.org",
  "images.metahub.space",
  "episodes.metahub.space",
  "m.media-amazon.com",
  "ia.media-imdb.com",
  "artworks.thetvdb.com",
  "www.thetvdb.com",
  "thetvdb.com",
  "assets.fanart.tv",
  "static.tvmaze.com",
  "media.kitsu.app",
  "media.kitsu.io",
  "cdn.myanimelist.net",
  "myanimelist.cdn-dena.com",
  "s1.anilist.co",
  "s2.anilist.co",
  "s3.anilist.co",
  "s4.anilist.co",
  "walter.trakt.tv",
  "walter-r2.trakt.tv",
  "media.trakt.tv",
  "simkl.in",
]);

/**
 * `raw` when it is a picture on one of those hosts, else null.
 *
 * A TV sends the poster it is showing, and with custom posters on that address
 * is one the profile set up, often with its poster service's key in it. Such an
 * address is no use to anyone else and must not be stored where they can read
 * it, so only a plain address on a known host is kept: no login, no query, no
 * port of its own.
 */
export const publicArtworkUrl = (raw: string | null | undefined): string | null => {
  const text = raw?.trim();
  if (!text || text.length > 2_048) return null;
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return null;
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") return null;
  if (url.username || url.password || url.port || url.search || url.hash) return null;
  return PUBLIC_ARTWORK_HOSTS.has(url.hostname) ? text : null;
};
