import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ToastProvider } from "../../hooks/useToast";
import { ProfileProvider } from "../../hooks/useProfile";
import { HomeFoldersSettings } from "./HomeFoldersSettings";
import { TvProfileContext } from "./TvProfileContext";
import type { Collection } from "../../api";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getCollections: vi.fn(),
      saveCollections: vi.fn(),
      previewCollectionSource: vi.fn(),
      searchTmdbEntities: vi.fn(),
      getRegionWatchProviders: vi.fn(),
      getLists: vi.fn(),
      // The folder Artwork asks whether an image provider is set up (#1647).
      getImageConfig: vi.fn().mockResolvedValue({ configured: false, config: null, imagesPerRequest: 2, dailyLimit: 20 }),
      // The folders assistant asks whether an AI provider is set up.
      getAiConfig: vi.fn().mockResolvedValue({ configured: false }),
    },
  };
});

vi.mock("../../api/client", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../../api/client")>()),
  request: vi.fn().mockResolvedValue({ metas: [] }),
}));
vi.mock("../../api/homeFolders", () => ({
  homeFoldersApi: { getProfileCollections: vi.fn(), saveProfileCollections: vi.fn(), readHomeFoldersUrl: vi.fn() },
}));

const { api, ApiError } = await import("../../api");
const { homeFoldersApi } = await import("../../api/homeFolders");
const { request } = await import("../../api/client");
const getCollections = vi.mocked(api.getCollections);
const saveCollections = vi.mocked(api.saveCollections);
const previewCollectionSource = vi.mocked(api.previewCollectionSource);
const searchTmdbEntities = vi.mocked(api.searchTmdbEntities);
const getRegionWatchProviders = vi.mocked(api.getRegionWatchProviders);
const SERVICES = [
  { id: 8, name: "Netflix", logo: "https://image.tmdb.org/t/p/w92/n.jpg" },
  { id: 9, name: "Amazon Prime Video", logo: null },
  { id: 337, name: "Disney Plus", logo: null },
];

const LIST_ID = "44444444-4444-4444-8444-444444444444";
// Made on the TV, with a field this version of the website doesn't know.
const FROM_TV: Collection = {
  id: "c1",
  title: "Weekend",
  viewMode: "ROWS",
  folders: [{ id: "f1", title: "Picks", sources: [], focusGifEnabled: true, tvOnlyField: 3 }],
};

/**
 * The section, loaded, with the first row's first folder open in its editor (as
 * choosing its tile does), unless `openFolder` is false.
 */
const renderSection = async ({ openFolder = true }: { openFolder?: boolean } = {}) => {
  render(
    <MemoryRouter>
      <ProfileProvider>
        <ToastProvider>
          <HomeFoldersSettings />
        </ToastProvider>
      </ProfileProvider>
    </MemoryRouter>
  );
  await waitFor(() =>
    expect(
      screen.queryByRole("list", { name: "Folder rows, as they appear on Home" }) ?? screen.queryByText("No folder rows yet")
    ).toBeInTheDocument()
  );
  if (openFolder && screen.queryByRole("list", { name: "Folder rows, as they appear on Home" })) {
    const firstRow = screen.getAllByRole("list", { name: /^Folders in / })[0]!;
    const tile = within(firstRow).queryAllByRole("button", { name: /, in / })[0];
    if (tile) fireEvent.click(tile);
  }
};

/** The names of a row's folder tiles, in order. */
const tileNames = (row: string) =>
  within(screen.getByRole("list", { name: `Folders in ${row}` }))
    .getAllByRole("button", { name: /, in / })
    .map((tile) => tile.getAttribute("aria-label")!.split(",")[0]);

beforeEach(() => {
  vi.clearAllMocks();
  getCollections.mockResolvedValue({ collections: [FROM_TV], updatedAt: "2026-10-26T10:00:00.000Z", version: 3 });
  vi.mocked(api.getLists).mockResolvedValue({
    lists: [
      { id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 },
      { id: LIST_ID, name: "Family night", kind: "custom", itemCount: 12 },
    ],
  });
  saveCollections.mockImplementation(async (collections, version) => ({ collections, updatedAt: "2026-10-26T11:00:00.000Z", version: version + 1 }));
  previewCollectionSource.mockResolvedValue({ metas: [] });
  getRegionWatchProviders.mockResolvedValue({ region: "US", providers: SERVICES });
});

describe("HomeFoldersSettings", () => {
  it("saves a kids profile's folders by its id when the TV page is setting it up, with its own lists", async () => {
    const user = userEvent.setup();
    const KID = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
    vi.mocked(homeFoldersApi.getProfileCollections).mockResolvedValue({
      collections: [
        {
          id: "k1",
          title: "Cartoons",
          folders: [{ id: "kf", title: "Picks", sources: [{ provider: "fetch", listId: "mia-list", title: "Mia's picks" }] }],
        },
      ],
      updatedAt: null,
      version: 5,
      lists: [{ id: "mia-list", name: "Mia's picks", kind: "custom", itemCount: 2 }],
    });
    vi.mocked(homeFoldersApi.saveProfileCollections).mockImplementation(async (_id, collections, version) => ({
      collections,
      updatedAt: null,
      version: version + 1,
    }));
    const mia = { id: KID, name: "Mia", hasPin: false, parental: { isKidsProfile: true, maxRating: "OLDER_KIDS" as const, allowUnrated: false } };
    render(
      <MemoryRouter>
        <ProfileProvider>
          <ToastProvider>
            <TvProfileContext.Provider value={{ profile: mia, isActive: false }}>
              <HomeFoldersSettings />
            </TvProfileContext.Provider>
          </ToastProvider>
        </ProfileProvider>
      </MemoryRouter>
    );

    expect(await screen.findByRole("list", { name: "Folders in Cartoons" })).toBeInTheDocument();
    expect(homeFoldersApi.getProfileCollections).toHaveBeenCalledWith(KID);
    expect(getCollections).not.toHaveBeenCalled();
    expect(screen.getByText(/can use Mia's own lists/)).toBeInTheDocument();
    // Her own list is only found as her, so its preview is asked as her.
    await user.click(screen.getByRole("button", { name: /^Picks, in Cartoons/ }));
    await waitFor(() =>
      expect(request).toHaveBeenCalledWith("/collections/preview", {
        method: "POST",
        body: JSON.stringify({ source: { provider: "fetch", listId: "mia-list", title: "Mia's picks" } }),
        headers: { "x-profile-id": KID },
      })
    );
    await user.click(screen.getByRole("button", { name: /^Picks, in Cartoons/ }));
    // A kids profile's setup can't be shared.
    expect(screen.queryByRole("button", { name: "Share" })).not.toBeInTheDocument();

    await user.click(screen.getAllByRole("button", { name: "New folder row" })[0]!);
    await user.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() => expect(homeFoldersApi.saveProfileCollections).toHaveBeenCalled());
    const [id, rows, version] = vi.mocked(homeFoldersApi.saveProfileCollections).mock.calls[0]!;
    expect(id).toBe(KID);
    expect(rows.map((row) => row.title)).toEqual(["Cartoons", "New folder row"]);
    expect(version).toBe(5);
    expect(saveCollections).not.toHaveBeenCalled();
  });

  it("adds one of your lists as a source and saves the TV's fields untouched", async () => {
    const user = userEvent.setup();
    await renderSection();

    expect(screen.getByRole("button", { name: "Save" })).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Add source" }));
    // Your lists are the first choice: the watchlist first, then the lists you made (#1013).
    const list = screen.getByRole("combobox", { name: "List" });
    expect(within(list).getAllByRole("option").map((option) => option.textContent)).toEqual([
      "Watchlist (3)",
      "Family night (12)",
    ]);
    await user.selectOptions(list, LIST_ID);
    await user.selectOptions(screen.getByRole("combobox", { name: "Show" }), "MOVIE");
    await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);
    await user.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() => expect(saveCollections).toHaveBeenCalled());
    const [saved, version] = saveCollections.mock.calls[0]!;
    expect(version).toBe(3);
    expect(saved[0]!.folders[0]).toEqual({
      ...FROM_TV.folders[0],
      sources: [{ provider: "fetch", listId: LIST_ID, title: "Family night", mediaType: "MOVIE" }],
    });
  });

  it("previews a source before it is added", async () => {
    const user = userEvent.setup();
    previewCollectionSource.mockResolvedValue({ metas: [{ id: "tt1", type: "movie", name: "Up" }] });
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Add source" }));
    await user.selectOptions(screen.getByRole("combobox", { name: "List" }), LIST_ID);
    await user.click(screen.getByRole("button", { name: "Preview" }));

    const preview = await screen.findByRole("list", { name: /^Preview of/ });
    expect(await within(preview).findByText("Up")).toBeInTheDocument();
    expect(previewCollectionSource).toHaveBeenCalledWith({ provider: "fetch", listId: LIST_ID, title: "Family night" });
  });

  // #1013: the watchlist is a source the TV can read.
  it("offers the watchlist as a source, previews it and saves it", async () => {
    const user = userEvent.setup();
    previewCollectionSource.mockResolvedValue({ metas: [{ id: "tt2", type: "movie", name: "Heat" }] });
    vi.mocked(api.getLists).mockResolvedValue({
      lists: [
        { id: LIST_ID, name: "Family night", kind: "custom", itemCount: 12 },
        { id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 },
        { id: "c", name: "Collection", kind: "collection", itemCount: 9 },
      ],
    });
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Add source" }));
    const list = screen.getByRole("combobox", { name: "List" });
    // First, whatever order the server gives; the collection isn't offered.
    expect(list).toHaveValue("w");
    expect(within(list).queryByText(/Collection/)).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Preview" }));

    const preview = await screen.findByRole("list", { name: /^Preview of/ });
    expect(await within(preview).findByText("Heat")).toBeInTheDocument();
    expect(previewCollectionSource).toHaveBeenCalledWith({ provider: "fetch", listId: "w", title: "Watchlist" });

    await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);
    await user.click(screen.getByRole("button", { name: "Save" }));
    await waitFor(() => expect(saveCollections).toHaveBeenCalled());
    expect(saveCollections.mock.calls[0]![0][0]!.folders[0]!.sources).toEqual([
      expect.objectContaining({ provider: "fetch", listId: "w", title: "Watchlist" }),
    ]);
  });

  it("picks a TMDB person by searching for them rather than by typing an id", async () => {
    const user = userEvent.setup();
    searchTmdbEntities.mockResolvedValue({ results: [{ id: 525, name: "Christopher Nolan", image: null, detail: "Directing" }] });
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Add source" }));
    await user.click(screen.getByRole("button", { name: "TMDB" }));
    await user.selectOptions(screen.getByRole("combobox", { name: "From" }), "DIRECTOR");
    await user.type(screen.getByLabelText("Search TMDB for a person"), "nolan");
    await user.click(await screen.findByRole("button", { name: /Christopher Nolan/ }));
    await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);

    expect(searchTmdbEntities).toHaveBeenCalledWith("person", "nolan", expect.any(AbortSignal));
    expect(screen.getByRole("list", { name: "Sources in Picks" })).toHaveTextContent("TMDB director: Christopher Nolan");
  });

  it("puts its edits on top of a newer save from the TV and saves again", async () => {
    const user = userEvent.setup();
    const ADDED_ON_TV: Collection = { id: "c2", title: "Added on the TV", folders: [] };
    saveCollections.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    await renderSection();
    getCollections.mockResolvedValue({ collections: [FROM_TV, ADDED_ON_TV], updatedAt: "2026-10-26T10:30:00.000Z", version: 4 });

    await user.click(screen.getByRole("button", { name: "Settings for Weekend" }));
    await user.clear(screen.getByLabelText("Folder row title"));
    await user.type(screen.getByLabelText("Folder row title"), "Renamed");
    await user.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() => expect(saveCollections).toHaveBeenCalledTimes(2));
    const [retried, version] = saveCollections.mock.calls[1]!;
    expect(version).toBe(4);
    expect(retried).toEqual([{ ...FROM_TV, title: "Renamed" }, ADDED_ON_TV]);
    expect(screen.queryByText(/Pick which to keep/)).not.toBeInTheDocument();
  });

  it("keeps the edits and asks when the TV changed the same folder row", async () => {
    const user = userEvent.setup();
    saveCollections.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    await renderSection();
    getCollections.mockResolvedValue({
      collections: [{ ...FROM_TV, title: "Renamed on the TV" }],
      updatedAt: "2026-10-26T10:30:00.000Z",
      version: 4,
    });

    await user.click(screen.getByRole("button", { name: "Settings for Weekend" }));
    await user.clear(screen.getByLabelText("Folder row title"));
    await user.type(screen.getByLabelText("Folder row title"), "Renamed");
    await user.click(screen.getByRole("button", { name: "Save" }));

    const alert = (await screen.findByText(/Pick which to keep/)).closest<HTMLElement>("[role=alert]")!;
    expect(alert).toHaveTextContent('The folder row "Renamed"');
    expect(screen.getByLabelText("Folder row title")).toHaveValue("Renamed");
    expect(saveCollections).toHaveBeenCalledTimes(1);

    await user.click(within(alert).getByRole("button", { name: "Keep mine" }));
    await waitFor(() => expect(saveCollections).toHaveBeenCalledTimes(2));
    expect(saveCollections.mock.calls[1]).toEqual([[{ ...FROM_TV, title: "Renamed" }], 4]);
  });

  it("starts a new folder row with a folder", async () => {
    const user = userEvent.setup();
    getCollections.mockResolvedValue({ collections: [], updatedAt: null, version: 0 });
    await renderSection();

    expect(screen.getByText("No folder rows yet")).toBeInTheDocument();
    await user.click(screen.getAllByRole("button", { name: "New folder row" })[0]!);

    // The new row opens on its settings, with one folder tile ready to fill.
    expect(screen.getByLabelText("Folder row title")).toHaveValue("New folder row");
    expect(tileNames("New folder row")).toEqual(["New folder"]);
  });

  it("goes back to a saved row when Discard drops the unsaved one that was open", async () => {
    const user = userEvent.setup();
    await renderSection();

    await user.click(screen.getByRole("button", { name: "New folder row" }));
    expect(screen.getByLabelText("Folder row title")).toHaveValue("New folder row");
    await user.click(screen.getByRole("button", { name: /discard/i }));

    expect(screen.queryByRole("list", { name: "Folders in New folder row" })).not.toBeInTheDocument();
    expect(tileNames("Weekend")).toEqual(["Picks"]);
    expect(screen.queryByText("No folder rows yet")).not.toBeInTheDocument();
  });

  it("puts a removed folder back with Undo", async () => {
    const user = userEvent.setup();
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Remove folder Picks" }));
    expect(screen.queryByLabelText("Folder title")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Picks, in Weekend/ })).not.toBeInTheDocument();
    await user.click(await screen.findByRole("button", { name: "Undo" }));

    expect(tileNames("Weekend")).toEqual(["Picks"]);
    expect(screen.getByRole("button", { name: "Save" })).toBeDisabled();
  });

  it("reorders folders without a drag, from the inspector and the keyboard", async () => {
    const user = userEvent.setup();
    getCollections.mockResolvedValue({
      collections: [{ ...FROM_TV, folders: [...FROM_TV.folders, { id: "f2", title: "Classics", sources: [] }] }],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();

    await user.click(screen.getByRole("button", { name: /^Classics, in Weekend/ }));
    await user.click(screen.getByRole("button", { name: "Move Classics left" }));
    expect(tileNames("Weekend")).toEqual(["Classics", "Picks"]);

    // Alt and an arrow on a tile moves it too.
    screen.getByRole("button", { name: /^Classics, in Weekend/ }).focus();
    await user.keyboard("{Alt>}{ArrowRight}{/Alt}");
    expect(tileNames("Weekend")).toEqual(["Picks", "Classics"]);
  });

  it("moves a folder into another row", async () => {
    const user = userEvent.setup();
    getCollections.mockResolvedValue({
      collections: [FROM_TV, { id: "c2", title: "Studios", folders: [{ id: "s1", title: "Pixar", sources: [] }] }],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();

    await user.selectOptions(screen.getByRole("combobox", { name: "In row" }), "c2");
    expect(tileNames("Studios")).toEqual(["Pixar", "Picks"]);
    expect(within(screen.getByRole("list", { name: "Folders in Weekend" })).queryAllByRole("button", { name: /, in / })).toHaveLength(0);
    // The editor follows the folder to its new row.
    expect(screen.getByLabelText("Folder title")).toHaveValue("Picks");

    // A tile dragged onto another row's tile lands before it.
    const pixar = screen.getByRole("button", { name: /^Pixar, in Studios/ });
    const dataTransfer = { setData: vi.fn(), effectAllowed: "", dropEffect: "" };
    fireEvent.dragStart(screen.getByRole("button", { name: /^Picks, in Studios/ }), { dataTransfer });
    fireEvent.dragOver(pixar.closest("li")!, { dataTransfer });
    fireEvent.drop(pixar.closest("li")!, { dataTransfer });
    expect(tileNames("Studios")).toEqual(["Picks", "Pixar"]);
  });

  it("reorders folders by dragging one onto another", async () => {
    getCollections.mockResolvedValue({
      collections: [{ ...FROM_TV, folders: [...FROM_TV.folders, { id: "f2", title: "Classics", sources: [] }] }],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();
    const tiles = within(screen.getByRole("list", { name: "Folders in Weekend" })).getAllByRole("button", { name: /, in / });
    const dataTransfer = { setData: vi.fn(), effectAllowed: "", dropEffect: "" };

    fireEvent.dragStart(tiles[1]!, { dataTransfer });
    fireEvent.dragOver(tiles[0]!.closest("li")!, { dataTransfer });
    fireEvent.drop(tiles[0]!.closest("li")!, { dataTransfer });

    expect(tileNames("Weekend")).toEqual(["Classics", "Picks"]);
    expect(screen.getByRole("button", { name: "Save" })).toBeEnabled();
  });

  it("previews each folder's first source live, through the server, from the address it carries", async () => {
    const fetchMock = vi.spyOn(globalThis, "fetch");
    previewCollectionSource.mockResolvedValue({ metas: [{ id: "tt9", type: "movie", name: "Alien" }] });
    getCollections.mockResolvedValue({
      collections: [
        {
          ...FROM_TV,
          folders: [
            {
              id: "f1",
              title: "Picks",
              sources: [
                { provider: "addon", addonId: "org.example", addonUrl: "https://addon.example", type: "movie", catalogId: "top", title: "Top" },
              ],
            },
          ],
        },
      ],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();

    const preview = await screen.findByRole("list", { name: /^Preview of Top/ });
    expect(within(preview).getByTitle("Alien")).toBeInTheDocument();
    // The site's CSP only lets the browser reach this deployment, so the server asks the addon.
    expect(previewCollectionSource).toHaveBeenCalledWith(
      expect.objectContaining({ provider: "addon", addonUrl: "https://addon.example", catalogId: "top" })
    );
    expect(fetchMock).not.toHaveBeenCalled();
    expect(screen.queryByLabelText("Addon manifest URL")).not.toBeInTheDocument();
    fetchMock.mockRestore();
  });

  describe("Discover filters", () => {
    const addedSource = async (user: ReturnType<typeof userEvent.setup>) => {
      await user.click(screen.getByRole("button", { name: "Save" }));
      await waitFor(() => expect(saveCollections).toHaveBeenCalled());
      return saveCollections.mock.calls[0]![0][0]!.folders[0]!.sources![0]!;
    };

    it("writes each new control into the source it adds", async () => {
      const user = userEvent.setup();
      searchTmdbEntities.mockImplementation(async (_kind, q) => ({
        results: q.startsWith("a24") ? [{ id: 41077, name: "A24", image: null, detail: null }] : [{ id: 2, name: "Walt Disney Pictures", image: null, detail: null }],
      }));
      await renderSection();

      await user.click(screen.getByRole("button", { name: "Add source" }));
      await user.click(screen.getByRole("button", { name: "TMDB" }));
      await user.click(screen.getByRole("button", { name: "Shows" }));
      await user.click(screen.getByRole("button", { name: "Drama" }));
      await user.click(screen.getByRole("button", { name: "Comedy" }));
      // A second press leaves the genre out.
      await user.click(screen.getByRole("button", { name: "Comedy, included" }));
      expect(screen.getByRole("button", { name: "Comedy, left out" })).toBeInTheDocument();
      await user.selectOptions(screen.getByRole("combobox", { name: "Rated at least" }), "6");

      await user.click(screen.getByText("More filters"));
      fireEvent.change(screen.getByLabelText("Released from"), { target: { value: "2015-01-01" } });
      fireEvent.change(screen.getByLabelText("Released to"), { target: { value: "2019-12-31" } });
      await user.selectOptions(screen.getByRole("combobox", { name: "Rated at most" }), "9");
      await user.type(screen.getByLabelText("At least this many votes"), "200");
      await user.selectOptions(screen.getByRole("combobox", { name: "Original language" }), "ko");
      await user.selectOptions(screen.getByRole("combobox", { name: "Country of origin" }), "KR");
      await user.type(screen.getByLabelText("Search for a studio: from studios"), "a24");
      await user.click(await screen.findByRole("button", { name: /A24/ }));
      await user.type(screen.getByLabelText("Search for a studio: not from studios"), "disney");
      await user.click(await screen.findByRole("button", { name: /Walt Disney Pictures/ }));
      await user.click(screen.getByRole("button", { name: "Netflix" }));
      await user.click(screen.getByRole("button", { name: "HBO" }));
      await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);

      expect(await addedSource(user)).toEqual({
        provider: "tmdb",
        tmdbSourceType: "DISCOVER",
        title: "Discover",
        mediaType: "TV",
        sortBy: "popularity.desc",
        filters: {
          withGenres: "18",
          withoutGenres: "35",
          releaseDateGte: "2015-01-01",
          releaseDateLte: "2019-12-31",
          voteAverageGte: 6,
          voteAverageLte: 9,
          voteCountGte: 200,
          withOriginalLanguage: "ko",
          withOriginCountry: "KR",
          withCompanies: "41077",
          withoutCompanies: "2",
          withNetworks: "213,49",
        },
      });
    });

    it("keeps a show's network through Films and another source type and back", async () => {
      const user = userEvent.setup();
      await renderSection();

      await user.click(screen.getByRole("button", { name: "Add source" }));
      await user.click(screen.getByRole("button", { name: "TMDB" }));
      await user.click(screen.getByRole("button", { name: "Shows" }));
      await user.click(screen.getByText("More filters"));
      await user.click(screen.getByRole("button", { name: "Netflix" }));
      await user.click(screen.getByRole("button", { name: "Films" }));
      await user.selectOptions(screen.getByRole("combobox", { name: "From" }), "DIRECTOR");
      await user.selectOptions(screen.getByRole("combobox", { name: "From" }), "DISCOVER");
      await user.click(screen.getByRole("button", { name: "Shows" }));
      await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);

      expect((await addedSource(user)).filters).toEqual({ withNetworks: "213" });
    });

    it("keeps the 50-vote floor under a minimum rating when no vote count is given, and offers networks for shows only", async () => {
      const user = userEvent.setup();
      await renderSection();

      await user.click(screen.getByRole("button", { name: "Add source" }));
      await user.click(screen.getByRole("button", { name: "TMDB" }));
      await user.click(screen.getByText("More filters"));
      expect(screen.queryByRole("group", { name: "Networks" })).not.toBeInTheDocument();
      await user.selectOptions(screen.getByRole("combobox", { name: "Rated at least" }), "7");
      await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);

      expect((await addedSource(user)).filters).toEqual({ voteAverageGte: 7, voteCountGte: 50 });
    });

    it("shows a TV-made source's filters when editing it, and keeps keywords and providers on save", async () => {
      const user = userEvent.setup();
      const fromTv = {
        provider: "tmdb" as const,
        tmdbSourceType: "DISCOVER" as const,
        title: "Korean thrillers",
        mediaType: "TV" as const,
        sortBy: "first_air_date.desc",
        tvOnlySourceField: "kept",
        filters: {
          withGenres: "80|9648",
          withoutGenres: "16",
          releaseDateGte: "2010-01-01",
          releaseDateLte: null,
          voteAverageGte: 6.5,
          voteAverageLte: 9,
          voteCountGte: 100,
          withOriginalLanguage: "ko",
          withOriginCountry: "KR",
          withKeywords: "9715,818",
          withoutKeywords: "210024",
          withCompanies: "420",
          withoutCompanies: "2",
          withNetworks: "213,9999",
          year: null,
          watchRegion: "US",
          withWatchProviders: "8|119",
          withoutWatchProviders: "337",
        },
      };
      getCollections.mockResolvedValue({
        collections: [{ ...FROM_TV, folders: [{ ...FROM_TV.folders[0]!, sources: [fromTv] }] }],
        updatedAt: "2026-10-26T10:00:00.000Z",
        version: 3,
      });
      await renderSection();

      await user.click(screen.getByRole("button", { name: /^Edit TMDB series/ }));
      expect(screen.getByLabelText("Row title")).toHaveValue("Korean thrillers");
      expect(screen.getByRole("button", { name: "Crime, included" })).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Mystery, included" })).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Animation, left out" })).toBeInTheDocument();
      expect(screen.getByRole("combobox", { name: "Rated at least" })).toHaveValue("6.5");
      expect(screen.getByRole("combobox", { name: "Sort" })).toHaveValue("first_air_date.desc");
      // Open already, since the TV set filters in it.
      expect(screen.getByText("More filters").closest("details")).toHaveAttribute("open");
      expect(screen.getByLabelText("Released from")).toHaveValue("2010-01-01");
      expect(screen.getByRole("combobox", { name: "Rated at most" })).toHaveValue("9");
      expect(screen.getByLabelText("At least this many votes")).toHaveValue("100");
      expect(screen.getByRole("combobox", { name: "Original language" })).toHaveValue("ko");
      expect(screen.getByRole("combobox", { name: "Country of origin" })).toHaveValue("KR");
      expect(screen.getByRole("list", { name: "From studios" })).toHaveTextContent("Studio 420");
      expect(screen.getByRole("list", { name: "Not from studios" })).toHaveTextContent("Studio 2");
      expect(screen.getByRole("button", { name: "Netflix" })).toHaveAttribute("aria-pressed", "true");
      expect(screen.getByRole("button", { name: "Network 9999" })).toHaveAttribute("aria-pressed", "true");
      // Keyword names aren't stored, so they show by id; services are named from the region's list.
      expect(screen.getByRole("list", { name: "With keywords" })).toHaveTextContent("Keyword 9715Keyword 818");
      expect(screen.getByRole("list", { name: "Without keywords" })).toHaveTextContent("Keyword 210024");
      expect(await screen.findByRole("list", { name: "Streaming on" })).toHaveTextContent("NetflixService 119");
      expect(screen.getByRole("list", { name: "Not on" })).toHaveTextContent("Disney Plus");
      expect(getRegionWatchProviders).toHaveBeenCalledWith("tv", expect.anything());

      await user.selectOptions(screen.getByRole("combobox", { name: "Original language" }), "ja");
      await user.click(screen.getByRole("button", { name: "Update source" }));

      expect(screen.getByRole("list", { name: "Sources in Picks" }).querySelectorAll("li")).toHaveLength(1);
      // Filters the TV left null are dropped, which the TV reads the same way.
      const filters: Record<string, unknown> = { ...fromTv.filters, withOriginalLanguage: "ja" };
      delete filters.releaseDateLte;
      delete filters.year;
      expect(await addedSource(user)).toEqual({ ...fromTv, filters });
    });
    it("picks keywords by name and services from the account region's list", async () => {
      const user = userEvent.setup();
      getRegionWatchProviders.mockResolvedValue({ region: "GB", providers: SERVICES });
      searchTmdbEntities.mockImplementation(async (kind, q) => ({
        results: kind !== "keyword" ? [] : q.startsWith("super") ? [{ id: 9715, name: "superhero", image: null, detail: null }] : [{ id: 210024, name: "anime", image: null, detail: null }],
      }));
      await renderSection();

      await user.click(screen.getByRole("button", { name: "Add source" }));
      await user.click(screen.getByRole("button", { name: "TMDB" }));
      await user.click(screen.getByText("More filters"));
      await user.type(screen.getByLabelText("Search for a keyword: with keywords"), "superhero");
      await user.click(await screen.findByRole("button", { name: /superhero/ }));
      await user.type(screen.getByLabelText("Search for a keyword: without keywords"), "anime");
      await user.click(await screen.findByRole("button", { name: /anime/ }));
      expect(searchTmdbEntities).toHaveBeenCalledWith("keyword", "superhero", expect.anything());

      const streamingOn = await screen.findByRole("combobox", { name: "Add a service: streaming on" });
      await waitFor(() => expect(streamingOn).toBeEnabled());
      await user.selectOptions(streamingOn, "8");
      await user.selectOptions(streamingOn, "9");
      // A service wanted isn't offered as one to leave out.
      const notOn = screen.getByRole("combobox", { name: "Add a service: not on" });
      expect(within(notOn).getAllByRole("option").map((o) => o.textContent)).toEqual(["Add a service…", "Disney Plus"]);
      await user.selectOptions(notOn, "337");
      expect(screen.getByRole("list", { name: "Streaming on" })).toHaveTextContent("NetflixAmazon Prime Video");
      expect(screen.getByText(/Region: GB/)).toBeInTheDocument();
      await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);

      expect((await addedSource(user)).filters).toEqual({
        withKeywords: "9715",
        withoutKeywords: "210024",
        watchRegion: "GB",
        withWatchProviders: "8|9",
        withoutWatchProviders: "337",
      });
      expect(getRegionWatchProviders).toHaveBeenCalledWith("movie", expect.anything());
    });

    it("keeps a saved source's region until its services are changed, then uses the account's", async () => {
      const user = userEvent.setup();
      const saved = {
        provider: "tmdb" as const,
        tmdbSourceType: "DISCOVER" as const,
        title: "Swedish streaming",
        mediaType: "MOVIE" as const,
        sortBy: "popularity.desc",
        filters: { watchRegion: "SE", withWatchProviders: "8" },
      };
      getCollections.mockResolvedValue({
        collections: [{ ...FROM_TV, folders: [{ ...FROM_TV.folders[0]!, sources: [saved] }] }],
        updatedAt: "2026-10-26T10:00:00.000Z",
        version: 3,
      });
      await renderSection();

      await user.click(screen.getByRole("button", { name: /^Edit TMDB/ }));
      expect(await screen.findByText(/Region: SE, as saved/)).toHaveTextContent("uses yours, US");
      await user.click(screen.getByRole("button", { name: "Remove Netflix from streaming on" }));
      await user.selectOptions(screen.getByRole("combobox", { name: "Add a service: streaming on" }), "337");
      expect(screen.getByText(/Region: US/)).toBeInTheDocument();
      await user.click(screen.getByRole("button", { name: "Update source" }));

      expect((await addedSource(user)).filters).toEqual({ watchRegion: "US", withWatchProviders: "337" });
    });

    it("names US for saved services with no region, as the TV reads them", async () => {
      const user = userEvent.setup();
      getRegionWatchProviders.mockResolvedValue({ region: "GB", providers: SERVICES });
      const saved = {
        provider: "tmdb" as const,
        tmdbSourceType: "DISCOVER" as const,
        title: "No region",
        mediaType: "MOVIE" as const,
        sortBy: "popularity.desc",
        filters: { withWatchProviders: "8" },
      };
      getCollections.mockResolvedValue({
        collections: [{ ...FROM_TV, folders: [{ ...FROM_TV.folders[0]!, sources: [saved] }] }],
        updatedAt: "2026-10-26T10:00:00.000Z",
        version: 3,
      });
      await renderSection();

      await user.click(screen.getByRole("button", { name: /^Edit TMDB/ }));
      expect(await screen.findByText(/Region: US, as saved/)).toHaveTextContent("uses yours, GB");
    });

    it("updates the source that was opened even when an Undo shifts it to another place", async () => {
      const user = userEvent.setup();
      const discover = (title: string) => ({ provider: "tmdb" as const, tmdbSourceType: "DISCOVER" as const, title, mediaType: "MOVIE" as const, sortBy: "popularity.desc", filters: {} });
      getCollections.mockResolvedValue({
        collections: [{ ...FROM_TV, folders: [{ ...FROM_TV.folders[0]!, sources: [discover("First"), discover("Second")] }] }],
        updatedAt: "2026-10-26T10:00:00.000Z",
        version: 3,
      });
      await renderSection();

      await user.click(screen.getAllByRole("button", { name: /^Remove TMDB/ })[0]!);
      await user.click(screen.getByRole("button", { name: /^Edit TMDB/ }));
      expect(screen.getByLabelText("Row title")).toHaveValue("Second");
      // Puts First back in front of the source being edited.
      await user.click(screen.getByRole("button", { name: "Undo" }));
      await user.clear(screen.getByLabelText("Row title"));
      await user.type(screen.getByLabelText("Row title"), "Second, edited");
      await user.click(screen.getByRole("button", { name: "Update source" }));

      await user.click(screen.getByRole("button", { name: "Save" }));
      await waitFor(() => expect(saveCollections).toHaveBeenCalled());
      const titles = (saveCollections.mock.calls[0]![0][0]!.folders[0]!.sources ?? []).map((source) => source.title);
      expect(titles).toEqual(["First", "Second, edited"]);
    });
  });

  describe("artwork", () => {
    const WITH_ART: Collection = {
      ...FROM_TV,
      backdropImageUrl: "https://img.example/row.jpg",
      folders: [
        {
          ...FROM_TV.folders[0]!,
          coverImageUrl: "https://img.example/cover.jpg",
          focusGifUrl: "https://img.example/focus.gif",
          focusGifEnabled: false,
          heroBackdropUrl: "https://img.example/hero.jpg",
          heroVideoUrl: "https://img.example/hero.mp4",
          titleLogoUrl: "https://img.example/logo.png",
          hideTitle: true,
        },
      ],
    };
    const loadWithArt = () =>
      getCollections.mockResolvedValue({ collections: [WITH_ART], updatedAt: "2026-10-26T10:00:00.000Z", version: 3 });

    const saveAndRead = async (user: ReturnType<typeof userEvent.setup>) => {
      await user.click(screen.getByRole("button", { name: "Save" }));
      await waitFor(() => expect(saveCollections).toHaveBeenCalled());
      return saveCollections.mock.calls[0]![0];
    };

    it("saves typed artwork addresses into the folder and the folder row", async () => {
      const user = userEvent.setup();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      await user.type(screen.getByLabelText("Cover image"), "https://img.example/cover.jpg");
      await user.type(screen.getByLabelText("Focus GIF"), "https://img.example/focus.gif");
      await user.click(screen.getByRole("switch", { name: "Play the GIF on focus" }));
      await user.type(screen.getByLabelText("Hero backdrop"), "https://img.example/hero.jpg");
      await user.type(screen.getByLabelText("Hero video"), "https://img.example/hero.mp4");
      await user.type(screen.getByLabelText("Title logo"), "https://img.example/logo.png");
      await user.click(screen.getByRole("switch", { name: "Hide title" }));
      await user.click(screen.getByRole("button", { name: "Settings for Weekend" }));
      await user.type(screen.getByLabelText("Backdrop image"), "https://img.example/row.jpg");

      const saved = await saveAndRead(user);
      expect(saved[0]).toEqual(WITH_ART);
    });

    it("shows a thumbnail of an image address, and drops it when it fails to load", async () => {
      loadWithArt();
      await renderSection();

      // The folder's editor: its thumbnails, apart from the tile's own cover.
      const editor = screen.getByRole("group", { name: /^Editing folder/ });
      const cover = editor.querySelector<HTMLImageElement>('img[src="https://img.example/cover.jpg"]');
      expect(cover).not.toBeNull();
      // A video gets no thumbnail.
      expect(editor.querySelector('img[src="https://img.example/hero.mp4"]')).toBeNull();
      fireEvent.error(cover!);
      expect(editor.querySelector('img[src="https://img.example/cover.jpg"]')).toBeNull();

      fireEvent.click(screen.getByRole("button", { name: "Settings for Weekend" }));
      expect(document.querySelector('img[src="https://img.example/row.jpg"]')).not.toBeNull();
    });

    it("clears a value set on the TV by saving null", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      await user.clear(screen.getByLabelText("Cover image"));
      await user.click(screen.getByRole("button", { name: "Settings for Weekend" }));
      await user.clear(screen.getByLabelText("Backdrop image"));

      const saved = await saveAndRead(user);
      expect(saved[0]).toEqual({ ...WITH_ART, backdropImageUrl: null, folders: [{ ...WITH_ART.folders[0], coverImageUrl: null }] });
    });

    it("shows an error for an address that isn't http(s) and doesn't save it", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      const field = screen.getByLabelText("Title logo");
      fireEvent.change(field, { target: { value: "ftp://img.example/other.png" } });
      expect(field).toHaveValue("ftp://img.example/other.png");
      expect(field).toHaveAttribute("aria-invalid", "true");
      expect(field).toHaveAccessibleDescription("Use an address starting with http:// or https://.");
      await user.type(screen.getByLabelText("Folder title"), "!");

      // The TV's logo stays; the edit made alongside it saves.
      const saved = await saveAndRead(user);
      expect(saved[0]!.folders[0]).toEqual({ ...WITH_ART.folders[0], title: "Picks!" });
    });

    it("takes only an address with a host", async () => {
      await renderSection();

      fireEvent.click(screen.getByText("Artwork"));
      const field = screen.getByLabelText("Cover image");
      fireEvent.change(field, { target: { value: "https://?" } });
      expect(field).toHaveAttribute("aria-invalid", "true");
      fireEvent.change(field, { target: { value: "https://img.example/a.jpg" } });
      expect(field).not.toHaveAttribute("aria-invalid");
    });

    it("drops a held-back invalid address on Discard", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      fireEvent.change(screen.getByLabelText("Title logo"), { target: { value: "ftp://img.example/other.png" } });
      await user.type(screen.getByLabelText("Folder title"), "!");
      await user.click(screen.getByRole("button", { name: "Discard" }));

      await user.click(screen.getByText("Artwork"));
      const field = screen.getByLabelText("Title logo");
      expect(field).toHaveValue("https://img.example/logo.png");
      expect(field).not.toHaveAttribute("aria-invalid");
    });

    it("carries the TV's artwork through an unrelated edit untouched", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      expect(screen.getByLabelText("Cover image")).toHaveValue("https://img.example/cover.jpg");
      expect(screen.getByRole("switch", { name: "Play the GIF on focus" })).not.toBeChecked();
      expect(screen.getByRole("switch", { name: "Hide title" })).toBeChecked();
      await user.type(screen.getByLabelText("Folder title"), "!");

      const saved = await saveAndRead(user);
      expect(saved[0]).toEqual({ ...WITH_ART, folders: [{ ...WITH_ART.folders[0], title: "Picks!" }] });
    });
  });
});
