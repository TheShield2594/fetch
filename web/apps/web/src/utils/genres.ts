/** The genres Search's browse filter offers, and the only ones /search/browse accepts. */
export const GENRE_OPTIONS = [
  "Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary",
  "Drama", "Family", "Fantasy", "History", "Horror", "Music",
  "Mystery", "Romance", "Sci-Fi", "Thriller", "War", "Western",
];

/**
 * One genre taxonomy across films and shows.
 *
 * TMDB files shows under their own, coarser genres ("Sci-Fi & Fantasy",
 * "Action & Adventure") and Cinemeta has its own spellings ("Sci-Fi"), so a
 * profile that watches both saw "Science Fiction" and "Sci-Fi & Fantasy" as
 * two rows of Stats, and a show never matched the film genre a link from Stats
 * opened the library on. Everything here is said in the film list's words.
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

/** The film taxonomy's names where Search's genre list spells them otherwise. */
const BROWSE_NAME: Record<string, string> = { "science fiction": "Sci-Fi" };

/**
 * The genre Search can browse for a stored one, or null when it has none:
 * a show's "Sci-Fi & Fantasy" browses as "Sci-Fi", "Soap" and "Talk" not at
 * all. Search only takes the genres in its own list (#1101).
 */
export function browseGenre(genre: string): string | null {
  for (const name of canonicalGenres(genre)) {
    const wanted = (BROWSE_NAME[name.toLowerCase()] ?? name).toLowerCase();
    const match = GENRE_OPTIONS.find((option) => option.toLowerCase() === wanted);
    if (match) return match;
  }
  return null;
}
