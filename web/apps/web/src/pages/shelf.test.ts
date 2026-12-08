import { describe, expect, it } from "vitest";
import type { CheckIn, ListItemWithMeta, PlaybackProgress, SeriesProgress } from "../api";
import {
  applyShelfFilter,
  buildShelf,
  checkinMinutesLeft,
  checkinProgress,
  checkinTitleId,
  countByKind,
  isResumedNextEpisode,
  metaLine,
  metaWithoutKind,
  playbackMinutesLeft,
  shelfEntryFromListItem,
  shelfEntryFromPlayback,
  shelfEntryFromSeriesProgress,
  sortShelf,
  planUpNext,
  UP_NEXT_LIMIT,
  withLibraryFacts,
} from "./shelf";
import { first } from "../test/present";

const listItem = (over: Partial<ListItemWithMeta> = {}): ListItemWithMeta => ({
  listId: "list-1",
  type: "movie",
  imdbId: "tt1",
  addedAt: "2026-03-01T00:00:00.000Z",
  metadata: { name: "Understudy", poster: "p.jpg", year: 2019, genres: [], rating: null },
  ...over,
});

const series = (over: Partial<SeriesProgress> = {}): SeriesProgress => ({
  imdbId: "tt9",
  name: "The Long Shore",
  lastSeason: 3,
  lastEpisode: 3,
  nextSeason: 3,
  nextEpisode: 4,
  ...over,
});

describe("metaLine", () => {
  it("drops the parts that aren't there rather than leaving a dangling separator", () => {
    expect(metaLine("Show", null, "S3 E4", undefined, "")).toBe("Show · S3 E4");
  });
});

describe("metaWithoutKind", () => {
  it("drops the kind that leads every run, for the hero", () => {
    expect(metaWithoutKind({ meta: "Show · S3 E4 · 42 min left" })).toBe("S3 E4 · 42 min left");
    expect(metaWithoutKind({ meta: "S3 E4 · 42 min left" })).toBe("S3 E4 · 42 min left");
    expect(metaWithoutKind({ meta: "Film · 72 min left" })).toBe("72 min left");
  });
});

describe("shelfEntryFromListItem", () => {
  it("names the kind in the row's own words, not in the API's", () => {
    expect(shelfEntryFromListItem(listItem()).meta).toBe("Film · 2019");
    expect(shelfEntryFromListItem(listItem({ type: "series" })).meta).toBe("Show · 2019");
  });

  it("falls back to the title captured on add before showing a bare IMDb id", () => {
    expect(shelfEntryFromListItem(listItem({ metadata: null, title: "Understudy" })).title).toBe("Understudy");
    expect(shelfEntryFromListItem(listItem({ metadata: null, title: null })).title).toBe("tt1");
  });

  it("draws no ruler — a list row knows nothing about how far in you are", () => {
    expect(shelfEntryFromListItem(listItem({ type: "series" })).ruler).toBeNull();
  });
});

describe("check-in maths", () => {
  const checkin: CheckIn = {
    type: "episode",
    imdbId: "tt9-s3e4",
    seriesImdbId: "tt9",
    name: "The Weight of Water",
    season: 3,
    episode: 4,
    startedAt: "2026-09-09T20:00:00.000Z",
    expiresAt: "2026-09-09T21:00:00.000Z",
  };
  const at = (iso: string) => new Date(iso).getTime();

  it("reads the elapsed fraction between the start and the runtime's expiry", () => {
    expect(checkinProgress(checkin, at("2026-09-09T20:15:00.000Z"))).toBe(0.25);
  });

  it("clamps rather than running past 1 on a check-in left open", () => {
    expect(checkinProgress(checkin, at("2026-09-09T23:00:00.000Z"))).toBe(1);
  });

  it("has nothing to say without an expiry, which is where the runtime comes from", () => {
    expect(checkinProgress({ ...checkin, expiresAt: undefined })).toBeNull();
    expect(checkinMinutesLeft({ ...checkin, expiresAt: undefined })).toBeNull();
    expect(checkinProgress(null)).toBeNull();
  });

  it("counts the minutes left, and stops at zero rather than going negative", () => {
    expect(checkinMinutesLeft(checkin, at("2026-09-09T20:18:00.000Z"))).toBe(42);
    expect(checkinMinutesLeft(checkin, at("2026-09-09T22:00:00.000Z"))).toBe(0);
  });

  it("attributes an episode check-in to its series, which is what the shelf holds", () => {
    expect(checkinTitleId(checkin)).toBe("tt9");
    expect(checkinTitleId({ ...checkin, type: "movie", imdbId: "tt5", seriesImdbId: undefined })).toBe("tt5");
  });
});

describe("shelfEntryFromSeriesProgress", () => {
  it("ticks the season the viewer is in, not the series they are somewhere inside", () => {
    const entry = shelfEntryFromSeriesProgress(
      series({ seasonWatchedEpisodes: 3, seasonTotalEpisodes: 8, watchedEpisodes: 19, totalEpisodes: 24 }),
      null
    );

    expect(entry.ruler).toMatchObject({ value: 3, total: 8, discrete: true });
    expect(entry.meta).toBe("S3 E4 of 8");
  });

  it("falls back to the series total, and says so, when the season's length is unknown", () => {
    const entry = shelfEntryFromSeriesProgress(series({ watchedEpisodes: 19, totalEpisodes: 24 }), null);

    expect(entry.ruler).toMatchObject({ value: 19, total: 24 });
    expect(entry.ruler?.label).toBe("19 of 24 episodes watched");
    expect(entry.meta).toBe("S3 E4");
  });

  /*
   * `seasonTotalEpisodes` / `seasonWatchedEpisodes` are both about `lastSeason`,
   * and the API moves `nextSeason` on once a season is finished. Pairing the two
   * across that boundary read "S4 E1 of 8" — where the 8 was season three — under
   * a ruler showing a complete 8 of 8.
   */
  it("stops borrowing the finished season's length once the next episode is in a new one", () => {
    const entry = shelfEntryFromSeriesProgress(
      series({
        lastSeason: 3,
        lastEpisode: 8,
        nextSeason: 4,
        nextEpisode: 1,
        seasonWatchedEpisodes: 8,
        seasonTotalEpisodes: 8,
        watchedEpisodes: 19,
        totalEpisodes: 24,
      }),
      null
    );

    expect(entry.meta).toBe("S4 E1");
    // The series-wide numbers take over, because they are the ones that still
    // describe where the viewer is.
    expect(entry.ruler).toMatchObject({ value: 19, total: 24 });
  });

  it("keeps the season's length while the next episode is still in that season", () => {
    const entry = shelfEntryFromSeriesProgress(
      series({ lastSeason: 3, lastEpisode: 3, nextSeason: 3, nextEpisode: 4, seasonWatchedEpisodes: 3, seasonTotalEpisodes: 8 }),
      null
    );

    expect(entry.meta).toBe("S3 E4 of 8");
  });

  it("draws no ruler at all when TMDB knows neither total", () => {
    expect(shelfEntryFromSeriesProgress(series(), null).ruler).toBeNull();
  });

  it("part-fills the tick in flight and adds the time left to the run, on the checked-in show", () => {
    const checkin: CheckIn = {
      type: "episode",
      imdbId: "tt9-s3e4",
      seriesImdbId: "tt9",
      name: "The Weight of Water",
      startedAt: "2026-09-09T20:00:00.000Z",
      expiresAt: "2026-09-09T21:00:00.000Z",
    };
    const entry = shelfEntryFromSeriesProgress(
      series({ seasonWatchedEpisodes: 3, seasonTotalEpisodes: 8 }),
      checkin,
      new Date("2026-09-09T20:18:00.000Z").getTime()
    );

    expect(entry.ruler?.partial).toBeCloseTo(0.3, 5);
    expect(entry.meta).toBe("S3 E4 of 8 · 42 min left");
  });

  it("leaves every other show's tick unfilled — one check-in is about one title", () => {
    const checkin: CheckIn = {
      type: "episode",
      imdbId: "tt-other",
      seriesImdbId: "tt-other",
      name: "Something else",
      startedAt: "2026-09-09T20:00:00.000Z",
      expiresAt: "2026-09-09T21:00:00.000Z",
    };
    const entry = shelfEntryFromSeriesProgress(
      series({ seasonWatchedEpisodes: 3, seasonTotalEpisodes: 8 }),
      checkin,
      new Date("2026-09-09T20:18:00.000Z").getTime()
    );

    expect(entry.ruler?.partial).toBe(0);
    expect(entry.meta).toBe("S3 E4 of 8");
  });
});

describe("buildShelf", () => {
  it("collapses a title that is in three lists into one thing on the shelf", () => {
    const shelf = buildShelf([
      listItem({ listId: "a", addedAt: "2026-03-05T00:00:00.000Z" }),
      listItem({ listId: "b", addedAt: "2026-03-01T00:00:00.000Z" }),
      listItem({ listId: "c", addedAt: "2026-03-09T00:00:00.000Z" }),
    ]);

    expect(shelf).toHaveLength(1);
    // The earliest add is when it actually arrived, whatever a later list says.
    expect(first(shelf, "shelf entry").addedAt).toBe(new Date("2026-03-01T00:00:00.000Z").getTime());
    // And it remembers every list it was in, for the Library's list filter.
    expect(first(shelf, "shelf entry").lists.sort()).toEqual(["a", "b", "c"]);
  });

  it("keeps a film and a series with the same id apart", () => {
    const shelf = buildShelf([listItem(), listItem({ type: "series" })]);

    expect(shelf.map((entry) => entry.kind).sort()).toEqual(["film", "show"]);
  });

  it("puts everything in one order, newest first, across kinds", () => {
    const shelf = buildShelf([
      listItem({ imdbId: "tt1", addedAt: "2026-01-01T00:00:00.000Z" }),
      listItem({ imdbId: "tt2", type: "series", addedAt: "2026-05-01T00:00:00.000Z" }),
    ]);

    expect(shelf.map((entry) => entry.kind)).toEqual(["show", "film"]);
  });

  it("files a row with no usable timestamp last, rather than at the epoch", () => {
    const shelf = buildShelf([
      listItem({ imdbId: "tt-broken", addedAt: "not a date" }),
      listItem({ imdbId: "tt-real", addedAt: "2020-01-01T00:00:00.000Z" }),
    ]);

    expect(shelf.map((entry) => entry.key)).toEqual(["movie:tt-real", "movie:tt-broken"]);
  });
});

describe("countByKind and applyShelfFilter", () => {
  const shelf = buildShelf([listItem({ imdbId: "tt1" }), listItem({ imdbId: "tt2", type: "series" })]);

  it("counts what each filter would show, including the one that shows everything", () => {
    expect(countByKind(shelf)).toEqual({ all: 2, show: 1, film: 1 });
  });

  it("narrows to one kind, and `all` narrows to nothing", () => {
    expect(applyShelfFilter(shelf, "show").map((entry) => entry.key)).toEqual(["series:tt2"]);
    expect(applyShelfFilter(shelf, "all")).toHaveLength(2);
  });
});

describe("Continue Watching rows", () => {
  const point = (over: Partial<PlaybackProgress> = {}): PlaybackProgress => ({
    id: "p1",
    type: "movie",
    imdbId: "tt1",
    season: null,
    episode: null,
    progress: 40,
    positionSeconds: 2_880,
    durationSeconds: 7_200,
    pausedAt: "2026-10-20T20:15:00.000Z",
    name: "Understudy",
    poster: "p.jpg",
    ...over,
  });

  it("counts minutes left from the reported position, not the rounded percentage", () => {
    expect(playbackMinutesLeft(point({ progress: 50, positionSeconds: 2_880, durationSeconds: 7_200 }))).toBe(72);
  });

  it("falls back to the percentage of the runtime when there is no position", () => {
    expect(playbackMinutesLeft(point({ progress: 75, positionSeconds: null, durationSeconds: 3_600 }))).toBe(15);
  });

  it("knows no time left without a runtime, and never says zero", () => {
    expect(playbackMinutesLeft(point({ durationSeconds: null }))).toBeNull();
    expect(playbackMinutesLeft(point({ positionSeconds: 7_190, durationSeconds: 7_200 }))).toBe(1);
  });

  it("draws a film as a continuous bar within the one title, keyed like its list row", () => {
    const entry = shelfEntryFromPlayback(point());

    expect(entry).toMatchObject({
      key: "movie:tt1",
      kind: "film",
      title: "Understudy",
      meta: "Film · 72 min left",
      ruler: { value: 40, total: 100, discrete: false, label: "Understudy: 72 min left" },
    });
    expect(entry.playback?.id).toBe("p1");
  });

  it("names the episode on a show, keyed like its series row", () => {
    const entry = shelfEntryFromPlayback(
      point({ type: "episode", imdbId: "tt9", season: 2, episode: 7, name: "The Long Shore" })
    );

    expect(entry).toMatchObject({ key: "series:tt9", kind: "show", meta: "S2 E7 · 72 min left" });
    expect(entry.item).toMatchObject({ imdbId: "tt9", type: "series" });
  });

  it("says how far in as a percentage when the player sent nothing else", () => {
    const entry = shelfEntryFromPlayback(point({ progress: 38.6, positionSeconds: null, durationSeconds: null }));
    expect(entry.meta).toBe("Film · 39% watched");
  });

  it("treats a show's Up Next as resumed only when the paused episode is the next one", () => {
    const s = { imdbId: "tt9", nextSeason: 2, nextEpisode: 7 } as SeriesProgress;
    const paused = point({ type: "episode", imdbId: "tt9", season: 2, episode: 7 });

    expect(isResumedNextEpisode(s, [paused])).toBe(true);
    expect(isResumedNextEpisode(s, [{ ...paused, episode: 3 }])).toBe(false);
    expect(isResumedNextEpisode(s, [{ ...paused, imdbId: "tt8" }])).toBe(false);
  });
});

describe("sortShelf", () => {
  const shelf = buildShelf([
    listItem({ imdbId: "tt1", addedAt: "2026-03-01T00:00:00.000Z", metadata: { name: "Bravo", poster: null, year: 1999, genres: [], rating: null } }),
    listItem({ imdbId: "tt2", addedAt: "2026-05-01T00:00:00.000Z", metadata: { name: "Alpha", poster: null, year: null, genres: [], rating: null } }),
    listItem({ imdbId: "tt3", addedAt: "2026-01-01T00:00:00.000Z", metadata: { name: "Charlie", poster: null, year: 2021, genres: [], rating: null } }),
  ]);
  const titles = (entries: ReturnType<typeof buildShelf>) => entries.map((entry) => entry.title);

  it("leaves recently added as buildShelf ordered it", () => {
    expect(sortShelf(shelf, "added")).toBe(shelf);
  });

  it("sorts by title", () => {
    expect(titles(sortShelf(shelf, "title"))).toEqual(["Alpha", "Bravo", "Charlie"]);
  });

  it("sorts newest year first, with an unknown year last rather than as year zero", () => {
    expect(titles(sortShelf(shelf, "year"))).toEqual(["Charlie", "Bravo", "Alpha"]);
  });

  it("sorts by the profile's own rating, unrated last", () => {
    const ratings = new Map([
      ["movie:tt1", 6],
      ["movie:tt3", 9],
    ]);
    expect(titles(sortShelf(shelf, "rating", ratings))).toEqual(["Charlie", "Bravo", "Alpha"]);
  });
});

describe("planUpNext", () => {
  const DAY = 24 * 60 * 60 * 1000;
  const now = Date.UTC(2026, 11, 2);
  const card = (key: string, daysAgo: number | null, id = key) => ({
    key: id,
    entry: { key },
    touchedAt: daysAgo === null ? null : now - daysAgo * DAY,
  });

  it("keeps one card per title, the one touched last", () => {
    const { shown } = planUpNext([card("series:a", 5, "old"), card("series:a", 1, "new"), card("movie:b", 2)], now);
    expect(shown.map((c) => c.key)).toEqual(["new", "movie:b"]);
  });

  it("puts what nobody has touched in two months under Paused, newest first", () => {
    const { shown, paused } = planUpNext([card("a", 61), card("b", 1), card("c", 90), card("d", 60)], now);
    expect(shown.map((c) => c.key)).toEqual(["b", "d"]);
    expect(paused.map((c) => c.key)).toEqual(["a", "c"]);
  });

  // An API from before `lastWatchedAt` says nothing about when; the card stays
  // where it always was rather than being filed as paused.
  it("keeps a card with no time in tonight's", () => {
    const { shown, paused } = planUpNext([card("a", null), card("b", 3)], now);
    expect(shown.map((c) => c.key)).toEqual(["b", "a"]);
    expect(paused).toEqual([]);
  });

  it("shows a dozen and leaves the rest to See all", () => {
    const many = Array.from({ length: 15 }, (_, i) => card(`k${i}`, i));
    const { shown, more } = planUpNext(many, now);
    expect(shown).toHaveLength(UP_NEXT_LIMIT);
    expect(more.map((c) => c.key)).toEqual(["k12", "k13", "k14"]);
  });
});

describe("withLibraryFacts", () => {
  const fromFeed = shelfEntryFromSeriesProgress(series({ background: "b.jpg" }), null).item!;
  const fromLibrary = {
    ...fromFeed,
    year: 2021,
    genres: ["Drama"],
    rating: 7.9,
    poster: "p.jpg",
    background: "lib.jpg",
  };

  it("fills what the feed left empty from the library row", () => {
    const merged = withLibraryFacts(fromFeed, fromLibrary);
    expect(merged).toMatchObject({ year: 2021, genres: ["Drama"], rating: 7.9, poster: "p.jpg" });
  });

  it("keeps what the feed has", () => {
    expect(withLibraryFacts(fromFeed, fromLibrary).background).toBe("b.jpg");
  });

  it("is the item itself when the library has no row for it", () => {
    expect(withLibraryFacts(fromFeed, undefined)).toBe(fromFeed);
  });
});
