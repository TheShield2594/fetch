/**
 * One genre taxonomy across films and shows, shared by the API and the website.
 *
 * TMDB files shows under their own, coarser genres ("Sci-Fi & Fantasy",
 * "Action & Adventure") and Cinemeta has its own spellings ("Sci-Fi"), so a
 * profile that watches both saw "Science Fiction" and "Sci-Fi & Fantasy" as
 * two rows of Stats, and a show never matched the film genre a link from Stats
 * opened the library on. Everything here is said in the film list's words.
 *
 * Imports nothing: the website's Shelf reads it on the cold-start path.
 */
const SPLIT: Record<string, readonly string[]> = {
  "action & adventure": ["Action", "Adventure"],
  "sci-fi & fantasy": ["Science Fiction", "Fantasy"],
  "war & politics": ["War"],
  "sci-fi": ["Science Fiction"],
  "science-fiction": ["Science Fiction"],
  kids: ["Family"],
};

/** A genre as the film taxonomy names it: one name, or two for a TV pair. */
export function canonicalGenres(genre: string): readonly string[] {
  const name = genre.trim();
  return SPLIT[name.toLowerCase()] ?? (name ? [name] : []);
}

/** Every genre of a title, in the one taxonomy, without repeats. */
export function canonicalGenreSet(genres: readonly string[]): string[] {
  return [...new Set(genres.flatMap(canonicalGenres))];
}

/**
 * Every stored spelling, lower-cased, that counts as `genre` in the one
 * taxonomy: "science fiction" is also "sci-fi", "science-fiction" and a show's
 * "sci-fi & fantasy". What a filter by a canonical genre has to match, so it
 * finds the same titles that genre's count in Stats was made of (#1102).
 */
export function storedGenreSpellings(genre: string): string[] {
  const wanted = genre.trim().toLowerCase();
  if (!wanted) return [];
  const spellings = new Set([wanted]);
  for (const [stored, canonical] of Object.entries(SPLIT)) {
    if (canonical.some((name) => name.toLowerCase() === wanted)) spellings.add(stored);
  }
  // A stored spelling that is folded into another is not itself a genre a
  // title is counted under: "Sci-Fi" is never its own row.
  if (SPLIT[wanted] && !SPLIT[wanted].some((name) => name.toLowerCase() === wanted)) {
    spellings.delete(wanted);
  }
  return [...spellings];
}

/**
 * Genre counts from both taxonomies, merged under the one: a show's
 * "Sci-Fi & Fantasy" counts towards "Science Fiction" and "Fantasy" both.
 * Most first, then by name.
 */
export function mergeGenreCounts(rows: readonly { genre: string; count: number }[]): { genre: string; count: number }[] {
  const totals = new Map<string, number>();
  for (const row of rows) {
    for (const genre of canonicalGenres(row.genre)) totals.set(genre, (totals.get(genre) ?? 0) + row.count);
  }
  return [...totals]
    .map(([genre, count]) => ({ genre, count }))
    .sort((a, b) => b.count - a.count || a.genre.localeCompare(b.genre));
}
