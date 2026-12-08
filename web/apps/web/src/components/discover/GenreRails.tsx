import { useCallback } from "react";
import { api, type DetailedWatchStats, type SearchResult, type TrendingMeta } from "../../api";
import { useDiscoverSection } from "../../hooks/useDiscoverSection";
import { useOnTitleClose } from "../media-detail/titlePanel";
import { browseGenre } from "../../utils/genres";
import { DiscoverRail } from "./DiscoverRail";
import { interleave } from "./interleave";
import { type RailContext, useLoadIfStale } from "./railSection";

/*
 * Genre rails (#1297): the profile's two most-watched genres, each one rail
 * of the most popular films and shows in it (Search's browse, which with no
 * text is TMDB's /discover in popularity order).
 *
 * A history under ten watches says too little to pick from, so it gets no
 * rails and no browse requests. Titles already in the trending and anime
 * rails above are left out, as are the first genre rail's in the second, so
 * a title is offered once.
 */

/** Fewer watches than this and there are no genre rails. */
export const MIN_WATCHES_FOR_GENRES = 10;
const GENRE_RAILS = 2;

/** A genre as Stats names it, and the name Search's browse takes for it. */
type GenrePick = { genre: string; browse: string };

/**
 * The first `count` genres, most watched first, that Search can browse:
 * "Science Fiction" browses as "Sci-Fi", and a genre with no browse name is
 * passed over for the next.
 */
export function pickGenres(rows: DetailedWatchStats["genreDistribution"], count = GENRE_RAILS): GenrePick[] {
  const picks: GenrePick[] = [];
  for (const { genre } of [...rows].sort((a, b) => b.count - a.count)) {
    const browse = browseGenre(genre);
    if (browse && !picks.some((p) => p.browse === browse)) picks.push({ genre, browse });
    if (picks.length === count) break;
  }
  return picks;
}

const fromSearchResult = (r: SearchResult): TrendingMeta => ({
  id: r.imdbId,
  type: r.type,
  name: r.name,
  poster: r.poster ?? undefined,
  year: r.year ?? undefined,
  description: r.description ?? undefined,
  genres: r.genres,
  rating: r.rating ?? undefined,
  background: r.background ?? undefined,
});

/** One genre's rail: its films and shows, most popular first, mixed. Asks nothing without a genre. */
function useGenreSection(pick: GenrePick | undefined) {
  const browse = pick?.browse;
  const section = useDiscoverSection<TrendingMeta[]>(
    `dash:genre:${browse ?? ""}`,
    [],
    useCallback(async () => {
      if (!browse) return [];
      // A genre with no TV id (Horror, Thriller) answers with no shows.
      const [films, shows] = await Promise.all([
        api.browseSearch("movie", { genre: browse }),
        api.browseSearch("series", { genre: browse }),
      ]);
      return interleave(films.results.map(fromSearchResult), shows.results.map(fromSearchResult));
    }, [browse]),
  );
  useLoadIfStale(section.loadIfStale, Boolean(browse));
  return section;
}

export function GenreRails({ exclude, unseen, onSelect, cardState }: RailContext & {
  /** Ids already offered above — the trending and anime rails. */
  exclude: ReadonlySet<string>;
}) {
  // Which genres, from the profile's history. The counts are only asked for
  // once the history is long enough to have any.
  const picks = useDiscoverSection<GenrePick[]>(
    "dash:genre-picks",
    [],
    useCallback(async () => {
      const stats = await api.getWatchStats();
      // Plays, not rows: same-day rewatches share one watch-event row.
      if (stats.totalPlays < MIN_WATCHES_FOR_GENRES) return [];
      const { genreDistribution } = await api.getDetailedStats();
      return pickGenres(genreDistribution ?? []);
    }, []),
  );
  useLoadIfStale(picks.loadIfStale);
  // A watch logged from the title panel can take the history past the
  // threshold, or change which genres lead: ask again.
  const loadPicks = picks.load;
  useOnTitleClose(({ wrote }) => {
    if (wrote) void loadPicks();
  });
  const [firstPick, secondPick] = picks.value;
  // Two slots rather than a rail component per genre, so the second can
  // leave out what the first is showing.
  const first = useGenreSection(firstPick);
  const second = useGenreSection(secondPick);

  const offered = new Set(exclude);
  const rail = (pick: GenrePick | undefined, section: typeof first) => {
    if (!pick) return null;
    const items = unseen(section.value).filter((m) => !offered.has(m.id));
    for (const m of items) offered.add(m.id);
    return (
      <DiscoverRail
        key={pick.browse}
        title={pick.genre}
        reason={`Because you watch a lot of ${pick.genre.toLowerCase()}`}
        items={items}
        loading={section.loading && section.value.length === 0}
        failed={section.failed}
        onRetry={() => void section.load()}
        onSelect={onSelect}
        cardState={cardState}
      />
    );
  };

  return (
    <>
      {rail(firstPick, first)}
      {rail(secondPick, second)}
    </>
  );
}
