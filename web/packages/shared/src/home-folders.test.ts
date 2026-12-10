import { describe, expect, it } from "vitest";
import {
  addonUrlLooksPersonal,
  mergeImportedHomeFolders,
  prepareHomeFoldersForSharing,
  readHomeFolders,
  readHomeFoldersText,
} from "./home-folders";

const LIST_ID = "6f1c2c1e-9b1a-4c55-8f6a-2d7d1c0b9a11";

/** A Nuvio collections export, as its CollectionsDataStore writes one. */
const nuvioExport = [
  {
    id: "studios",
    title: "Studios",
    backdropImageUrl: null,
    pinToTop: false,
    focusGlowEnabled: true,
    viewMode: "TABBED_GRID",
    showAllTab: true,
    folders: [
      {
        id: "marvel",
        title: "Marvel",
        coverImageUrl: "https://example.com/marvel.png",
        tileShape: "LANDSCAPE",
        hideTitle: true,
        sources: [{ provider: "tmdb", tmdbSourceType: "COMPANY", title: "Marvel Studios", tmdbId: 420, mediaType: "MOVIE", sortBy: "popularity.desc", filters: {} }],
      },
      {
        id: "legacy",
        title: "Old addon folder",
        tileShape: "wide",
        catalogSources: [{ addonId: "org.cinemeta", type: "movie", catalogId: "top" }],
      },
    ],
  },
];

describe("readHomeFolders", () => {
  it("reads a Nuvio export and keeps fields Fetch doesn't use", () => {
    const read = readHomeFolders(nuvioExport);
    expect(read.ok).toBe(true);
    if (!read.ok) return;
    const [row] = read.rows;
    expect(row!.focusGlowEnabled).toBe(true);
    expect(row!.folders[0]!.sources[0]).toMatchObject({ provider: "tmdb", tmdbSourceType: "COMPANY", tmdbId: 420 });
    // The older addon-only form and a lowercase tile shape, as the TV reads them.
    expect(row!.folders[1]!.tileShape).toBe("LANDSCAPE");
    expect(row!.folders[1]!.sources).toEqual([{ addonId: "org.cinemeta", type: "movie", catalogId: "top", provider: "addon" }]);
    expect(row!.folders[1]).not.toHaveProperty("catalogSources");
  });

  it("takes the website's export and a share's wrapper too", () => {
    expect(readHomeFolders({ version: 3, collections: nuvioExport }).ok).toBe(true);
    expect(readHomeFolders({ homeFolders: nuvioExport }).ok).toBe(true);
    expect(readHomeFolders({ lists: [] }).ok).toBe(false);
  });

  it("skips sources a TV couldn't read instead of refusing the file", () => {
    const read = readHomeFolders([
      { id: "r", title: "R", folders: [{ id: "f", title: "F", sources: [{ provider: "tmdb", tmdbSourceType: "PERSON" }, { provider: "magic" }, { provider: "trakt", traktListId: "42" }] }] },
    ]);
    expect(read.ok && read.notes.skippedSources).toBe(2);
    expect(read.ok && read.rows[0]!.folders[0]!.sources).toEqual([{ provider: "trakt", traktListId: 42 }]);
  });

  it("drops another account's lists when it knows this one's", () => {
    const rows = [{ id: "r", title: "R", folders: [{ id: "f", title: "F", sources: [{ provider: "fetch", listId: LIST_ID }] }] }];
    const foreign = readHomeFolders(rows, { knownListIds: new Set() });
    expect(foreign.ok && foreign.notes.foreignListSources).toBe(1);
    const own = readHomeFolders(rows, { knownListIds: new Set([LIST_ID]) });
    expect(own.ok && own.rows[0]!.folders[0]!.sources).toHaveLength(1);
  });

  it("gives a missing or repeated id a new one", () => {
    const read = readHomeFolders([{ title: "A", folders: [] }, { id: "x", title: "B", folders: [] }, { id: "x", title: "C", folders: [] }]);
    expect(read.ok).toBe(true);
    if (!read.ok) return;
    const ids = read.rows.map((row) => row.id);
    expect(new Set(ids).size).toBe(3);
    expect(ids[1]).toBe("x");
  });

  it("explains bad JSON", () => {
    const read = readHomeFoldersText("[{");
    expect(read.ok).toBe(false);
  });
});

describe("prepareHomeFoldersForSharing", () => {
  const rows = [
    {
      id: "r",
      title: "Mine",
      folders: [
        { id: "a", title: "Watchlist", sources: [{ provider: "fetch", listId: LIST_ID }] },
        { id: "b", title: "Anime", sources: [{ provider: "addon", addonId: "x", type: "anime", catalogId: "top", addonUrl: "https://addon.example/realdebrid=SECRET/" }] },
        { id: "c", title: "Empty on purpose", sources: [] },
      ],
    },
    { id: "only-lists", title: "Lists", folders: [{ id: "d", title: "TV list", sources: [{ provider: "local", listId: "tv-1" }] }] },
  ];

  it("leaves out the sharer's lists and addon addresses", () => {
    const { rows: shared, notes } = prepareHomeFoldersForSharing(rows);
    expect(shared.map((row) => row.id)).toEqual(["r"]);
    expect(shared[0]!.folders.map((folder) => folder.id)).toEqual(["b", "c"]);
    expect(shared[0]!.folders[0]!.sources[0]).not.toHaveProperty("addonUrl");
    expect(notes).toEqual({ removedListSources: 2, removedAddonUrls: 1, removedEmpty: 3 });
  });

  it("keeps addon addresses when asked", () => {
    const { rows: shared } = prepareHomeFoldersForSharing(rows, { keepAddonUrls: true });
    expect(shared[0]!.folders[0]!.sources[0]!.addonUrl).toBe("https://addon.example/realdebrid=SECRET/");
  });
});

describe("addonUrlLooksPersonal", () => {
  it("spots configured addons", () => {
    expect(addonUrlLooksPersonal("https://torrentio.strem.fun/realdebrid=abc/manifest.json")).toBe(true);
    expect(addonUrlLooksPersonal("https://addon.example/eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9/manifest.json")).toBe(true);
    expect(addonUrlLooksPersonal("https://v3-cinemeta.strem.io/manifest.json")).toBe(false);
  });
});

describe("mergeImportedHomeFolders", () => {
  const mine = [{ id: "a", title: "A" }, { id: "b", title: "B" }];
  it("updates a row it already has and adds the rest after", () => {
    expect(mergeImportedHomeFolders(mine, [{ id: "b", title: "B2" }, { id: "c", title: "C" }], "add")).toEqual([
      { id: "a", title: "A" },
      { id: "b", title: "B2" },
      { id: "c", title: "C" },
    ]);
  });
  it("replaces everything", () => {
    expect(mergeImportedHomeFolders(mine, [{ id: "c", title: "C" }], "replace")).toEqual([{ id: "c", title: "C" }]);
  });
});
