/** The genres Search's browse filter offers, and the only ones /search/browse accepts. */
export const GENRE_OPTIONS = [
  "Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary",
  "Drama", "Family", "Fantasy", "History", "Horror", "Music",
  "Mystery", "Romance", "Sci-Fi", "Thriller", "War", "Western",
];

// The one taxonomy across films and shows lives in the shared package, so the
// API's history filter (#1102) means by a genre what Stats counted under it.
import { canonicalGenres } from "@fetch/shared/genres";

export { canonicalGenres, canonicalGenreSet, mergeGenreCounts } from "@fetch/shared/genres";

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
