import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { HomeLayoutSettings } from "./HomeLayoutSettings";
import type { HomeRow } from "../../api";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getHomeLayout: vi.fn(), saveHomeLayout: vi.fn(), getTvSettings: vi.fn(), saveTvSettings: vi.fn(), getDevices: vi.fn(), getAiConfig: vi.fn(), suggestHomeLayout: vi.fn(), createSuggestedRows: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getHomeLayout = vi.mocked(api.getHomeLayout);
const saveHomeLayout = vi.mocked(api.saveHomeLayout);
const getTvSettings = vi.mocked(api.getTvSettings);
const saveTvSettings = vi.mocked(api.saveTvSettings);
const getDevices = vi.mocked(api.getDevices);
const getAiConfig = vi.mocked(api.getAiConfig);
const suggestHomeLayout = vi.mocked(api.suggestHomeLayout);
const createSuggestedRows = vi.mocked(api.createSuggestedRows);

const row = (over: Partial<HomeRow>): HomeRow => ({
  key: "builtin:continue_watching",
  title: "Continue Watching",
  defaultTitle: over.title ?? "Continue Watching",
  hidden: false,
  source: "builtin",
  addonName: null,
  type: null,
  available: true,
  ...over,
});

const ROWS = [
  row({}),
  row({ key: "addon:com.cinemeta:movie:top", title: "Popular", source: "addon", addonName: "Cinemeta", type: "movie" }),
  row({ key: "list:l1", title: "Watchlist", source: "list" }),
];

async function renderLayout() {
  render(
    <MemoryRouter>
      <HomeLayoutSettings />
    </MemoryRouter>
  );
  await waitFor(() => expect(screen.queryByText("Loading Home rows…")).not.toBeInTheDocument());
}

describe("HomeLayoutSettings", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getHomeLayout.mockResolvedValue({ rows: ROWS, version: 3, updatedAt: null });
    getTvSettings.mockResolvedValue({ settings: {}, version: 0, updatedAt: null });
    saveTvSettings.mockImplementation(async (_id, settings, version) => ({ settings, version: version + 1, updatedAt: null }));
    getDevices.mockResolvedValue({ devices: [] });
    getAiConfig.mockResolvedValue({ configured: false, config: null, lastGeneratedAt: null });
  });

  // #1028: after a save, whether the TV has it yet, in the same words as the settings form.
  it("says what makes the TV pick a save up, and whether it has", async () => {
    getHomeLayout.mockResolvedValue({ rows: ROWS, version: 3, updatedAt: "2026-10-26T12:00:00Z" });
    getDevices.mockResolvedValue({
      devices: [
        {
          id: "d1",
          name: "Living Room TV",
          createdAt: "2026-10-01T00:00:00Z",
          lastSeenAt: "2026-10-26T12:01:00Z",
          lastSyncAt: "2026-10-26T12:01:00Z",
          lastSyncOk: true,
          currentProfile: { id: PROFILE.id, name: PROFILE.name },
        },
      ],
    });
    await renderLayout();
    expect(await screen.findByText(/Applied on Living Room TV/)).toBeInTheDocument();
    expect(screen.queryByText(/next sync/)).not.toBeInTheDocument();
  });

  it("saves a new order and hidden rows against the version it loaded", async () => {
    saveHomeLayout.mockImplementation(async (_profileId, rows) => ({
      rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
      version: 4,
      updatedAt: "2026-10-26T12:00:00Z",
    }));
    await renderLayout();

    expect(screen.getByRole("button", { name: /Save layout/ })).toBeDisabled();
    await userEvent.click(screen.getByRole("button", { name: "Move Watchlist up" }));
    await userEvent.click(screen.getByRole("switch", { name: "Show Popular on Home" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    expect(saveHomeLayout).toHaveBeenCalledWith(
      PROFILE.id,
      [
        { key: "builtin:continue_watching", hidden: false },
        { key: "list:l1", hidden: false },
        { key: "addon:com.cinemeta:movie:top", hidden: true },
      ],
      3
    );
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
  });

  // #1022: rows dragged while the save is out could be lost when it lands.
  it("doesn't let rows be dragged while the layout is saving, as the other controls aren't", async () => {
    let finish: () => void = () => {};
    saveHomeLayout.mockImplementation(
      (_profileId, rows, version) =>
        new Promise((resolve) => {
          finish = () =>
            resolve({
              rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
              version: version + 1,
              updatedAt: null,
            });
        })
    );
    await renderLayout();
    await userEvent.click(screen.getByRole("button", { name: "Move Watchlist up" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    const items = () => screen.getAllByRole("listitem");
    expect(items()[0]).toHaveAttribute("draggable", "false");
    fireEvent.dragStart(items()[2]!, { dataTransfer: { setData: () => {}, effectAllowed: "" } });
    fireEvent.drop(items()[0]!);
    expect(screen.getByRole("switch", { name: "Show Popular on Home" })).toBeDisabled();

    await act(async () => finish());
    await waitFor(() => expect(items()[0]).toHaveAttribute("draggable", "true"));
    // The drop made while saving moved nothing: the order is the one saved.
    expect(items().map((item) => item.textContent ?? "")).toEqual([
      expect.stringContaining("Continue Watching"),
      expect.stringContaining("Watchlist"),
      expect.stringContaining("Popular"),
    ]);
    expect(screen.getByRole("button", { name: /Save layout/ })).toBeDisabled();
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
  });

  it("merges its edits onto a layout the TV saved in between", async () => {
    saveHomeLayout.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    saveHomeLayout.mockImplementationOnce(async (_profileId, rows) => ({
      rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
      version: 5,
      updatedAt: null,
    }));
    await renderLayout();
    // Meanwhile the TV hid Popular.
    getHomeLayout.mockResolvedValue({ rows: [ROWS[0]!, { ...ROWS[1]!, hidden: true }, ROWS[2]!], version: 4, updatedAt: null });

    await userEvent.click(screen.getByRole("button", { name: "Move Watchlist up" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    await waitFor(() => expect(saveHomeLayout).toHaveBeenCalledTimes(2));
    expect(saveHomeLayout.mock.calls[1]).toEqual([
      PROFILE.id,
      [
        { key: "builtin:continue_watching", hidden: false },
        { key: "list:l1", hidden: false },
        { key: "addon:com.cinemeta:movie:top", hidden: true },
      ],
      4,
    ]);
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
  });

  it("asks when the same row changed on both sides, keeping the edits until then", async () => {
    saveHomeLayout.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    saveHomeLayout.mockImplementationOnce(async (_profileId, rows) => ({
      rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
      version: 5,
      updatedAt: null,
    }));
    await renderLayout();
    // Meanwhile the TV moved Watchlist to the top.
    getHomeLayout.mockResolvedValue({ rows: [ROWS[2]!, ROWS[0]!, ROWS[1]!], version: 4, updatedAt: null });

    await userEvent.click(screen.getByRole("button", { name: "Move Popular up" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("The order of the rows");
    expect(saveHomeLayout).toHaveBeenCalledTimes(1);
    expect(within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem").map((li) => li.textContent)).toEqual([
      expect.stringContaining("Popular"),
      expect.stringContaining("Continue Watching"),
      expect.stringContaining("Watchlist"),
    ]);

    await userEvent.click(screen.getByRole("button", { name: "Take theirs" }));
    await waitFor(() => expect(saveHomeLayout).toHaveBeenCalledTimes(2));
    expect(saveHomeLayout.mock.calls[1]![1].map((r) => r.key)).toEqual(["list:l1", "builtin:continue_watching", "addon:com.cinemeta:movie:top"]);
    expect(saveHomeLayout.mock.calls[1]![2]).toBe(4);
  });

  it("renames a catalog row, saves the new name and gives it back its own", async () => {
    saveHomeLayout.mockImplementation(async (_profileId, rows) => ({
      rows: rows.map((r) => {
        const source = ROWS.find((x) => x.key === r.key)!;
        return { ...source, hidden: r.hidden, title: r.title ?? source.defaultTitle! };
      }),
      version: 4,
      updatedAt: null,
    }));
    await renderLayout();

    // Lists and built-in rows keep their own names.
    expect(screen.queryByRole("button", { name: "Rename Watchlist" })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Rename Popular" }));
    const input = screen.getByRole("textbox", { name: "New name for Popular" });
    await userEvent.clear(input);
    await userEvent.type(input, "Films{Enter}");
    expect(screen.getByText(/Was “Popular”/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    expect(saveHomeLayout).toHaveBeenCalledWith(
      PROFILE.id,
      [
        { key: "builtin:continue_watching", hidden: false },
        { key: "addon:com.cinemeta:movie:top", hidden: false, title: "Films" },
        { key: "list:l1", hidden: false },
      ],
      3
    );

    await userEvent.click(await screen.findByRole("button", { name: "Give Films back its own name" }));
    expect(screen.getByText("Popular")).toBeInTheDocument();
    expect(screen.queryByText(/Was “Popular”/)).not.toBeInTheDocument();
  });

  it("marks a row it can't reach but keeps it", async () => {
    getHomeLayout.mockResolvedValue({
      rows: [row({ key: "addon:gone:movie:x", title: "Old row", defaultTitle: null, source: "addon", available: false })],
      version: 1,
      updatedAt: null,
    });
    await renderLayout();
    expect(screen.getByText("Old row")).toBeInTheDocument();
    expect(screen.getByText("Not reachable from here")).toBeInTheDocument();
  });

  describe("pinned rows and hero catalogs (#1286)", () => {
    const PIN_ROWS = [
      ...ROWS,
      row({ key: "addon:org.anime_hub:anime:top%3Aweek", title: "Top anime", source: "addon", addonName: "Anime Hub", type: "anime" }),
      row({ key: "collection:c%201", title: "Weekend", source: "collection" }),
    ];
    const layoutOf = (call = 0) => saveTvSettings.mock.calls[call]![1].features?.layout_settings as Record<string, unknown>;
    const stored = (layout: Record<string, unknown>) => ({
      settings: { version: 1, features: { layout_settings: layout, player_settings: { subtitle_size: { type: "int", value: 120 } } } },
      version: 8,
      updatedAt: null,
    });

    beforeEach(() => {
      getHomeLayout.mockResolvedValue({ rows: PIN_ROWS, version: 3, updatedAt: null });
    });

    it("offers a pin for addon and folder rows and a hero box for addon rows only", async () => {
      await renderLayout();
      expect(screen.getByRole("switch", { name: "Pin Popular to the top" })).not.toBeChecked();
      expect(screen.getByRole("switch", { name: "Pin Weekend to the top" })).toBeInTheDocument();
      expect(screen.getByRole("checkbox", { name: "Use Popular in the hero" })).toBeInTheDocument();
      expect(screen.queryByRole("checkbox", { name: "Use Weekend in the hero" })).not.toBeInTheDocument();
      expect(screen.queryByRole("switch", { name: "Pin Watchlist to the top" })).not.toBeInTheDocument();
      expect(screen.queryByRole("switch", { name: "Pin Continue Watching to the top" })).not.toBeInTheDocument();
    });

    it("pins in the order chosen, keeps keys it can't map, and saves them to the TV settings", async () => {
      getTvSettings.mockResolvedValue(stored({ pinned_home_catalog_keys: { type: "string", value: '["some_tv_only_row"]' } }));
      await renderLayout();
      await userEvent.click(screen.getByRole("switch", { name: "Pin Weekend to the top" }));
      await userEvent.click(screen.getByRole("switch", { name: "Pin Top anime to the top" }));
      expect(screen.getByText(/Pinned 3 of 3/)).toBeInTheDocument();
      await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

      expect(saveHomeLayout).not.toHaveBeenCalled();
      expect(saveTvSettings).toHaveBeenCalledTimes(1);
      expect(saveTvSettings.mock.calls[0]![0]).toBe(PROFILE.id);
      expect(saveTvSettings.mock.calls[0]![2]).toBe(8);
      expect(layoutOf().pinned_home_catalog_keys).toEqual({
        type: "string",
        value: JSON.stringify(["some_tv_only_row", "collection_c 1", "org.anime_hub_anime_top:week"]),
      });
      expect(saveTvSettings.mock.calls[0]![1].features?.player_settings).toEqual({ subtitle_size: { type: "int", value: 120 } });
      expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
    });

    it("unpins one row, keeping the others in order, and removes the key with none left", async () => {
      getTvSettings.mockResolvedValue(
        stored({ pinned_home_catalog_keys: { type: "string", value: '["com.cinemeta_movie_top","collection_c 1"]' } })
      );
      await renderLayout();
      expect(screen.getByRole("switch", { name: "Pin Popular to the top" })).toBeChecked();
      await userEvent.click(screen.getByRole("switch", { name: "Pin Popular to the top" }));
      await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));
      expect(layoutOf(0).pinned_home_catalog_keys).toEqual({ type: "string", value: '["collection_c 1"]' });

      await userEvent.click(await screen.findByRole("switch", { name: "Pin Weekend to the top" }));
      await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));
      await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(2));
      expect(layoutOf(1)).not.toHaveProperty("pinned_home_catalog_keys");
    });

    it("reads the hero from the older single key, and writes only the list", async () => {
      getTvSettings.mockResolvedValue(stored({ hero_catalog_key: { type: "string", value: "com.cinemeta_movie_top" } }));
      await renderLayout();
      expect(screen.getByRole("checkbox", { name: "Use Popular in the hero" })).toBeChecked();
      await userEvent.click(screen.getByRole("checkbox", { name: "Use Top anime in the hero" }));
      await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));
      expect(layoutOf().hero_catalog_keys).toEqual({
        type: "string",
        value: JSON.stringify(["com.cinemeta_movie_top", "org.anime_hub_anime_top:week"]),
      });
      expect(layoutOf().hero_catalog_key).toEqual({ type: "string", value: "com.cinemeta_movie_top" });
    });

    it("removes the hero list when nothing is ticked", async () => {
      getTvSettings.mockResolvedValue(stored({ hero_catalog_keys: { type: "string", value: '["com.cinemeta_movie_top"]' } }));
      await renderLayout();
      await userEvent.click(screen.getByRole("checkbox", { name: "Use Popular in the hero" }));
      await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));
      expect(layoutOf()).not.toHaveProperty("hero_catalog_keys");
    });

    it("still arranges rows when the TV settings can't be read, without pins", async () => {
      getTvSettings.mockRejectedValue(new Error("down"));
      await renderLayout();
      expect(screen.getByText(/Pins and hero catalogs can't be changed here. down/)).toBeInTheDocument();
      expect(screen.queryByRole("switch", { name: "Pin Popular to the top" })).not.toBeInTheDocument();
      expect(screen.getByRole("switch", { name: "Show Popular on Home" })).toBeInTheDocument();
    });
  });
  it("puts an AI suggestion in as an unsaved edit, which Save keeps", async () => {
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    suggestHomeLayout.mockResolvedValue({
      rows: [ROWS[2]!, { ...ROWS[1]!, title: "Trending" }, { ...ROWS[0]!, hidden: true }],
      summary: "Watchlist first.",
    });
    saveHomeLayout.mockImplementation(async () => ({ rows: ROWS, version: 4, updatedAt: null }));
    await renderLayout();
    const user = userEvent.setup();
    await user.type(await screen.findByLabelText(/Describe the Home screen you want/), "Watchlist first");
    await user.click(screen.getByRole("button", { name: /Arrange/ }));

    expect(await screen.findByText(/Watchlist first\. Nothing is saved until you press Save layout\./)).toBeInTheDocument();
    expect(suggestHomeLayout).toHaveBeenCalledWith(PROFILE.id, "Watchlist first", [
      { key: "builtin:continue_watching", hidden: false },
      { key: "addon:com.cinemeta:movie:top", hidden: false },
      { key: "list:l1", hidden: false },
    ], { pinned: [], hero: [] });
    expect(saveHomeLayout).not.toHaveBeenCalled();
    const names = within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem").map((li) => li.textContent);
    expect(names[0]).toContain("Watchlist");
    expect(names[1]).toContain("Trending");

    await user.click(screen.getByRole("button", { name: /Save layout/ }));
    await waitFor(() => expect(saveHomeLayout).toHaveBeenCalledTimes(1));
    expect(saveHomeLayout.mock.calls[0]![1]).toEqual([
      { key: "list:l1", hidden: false },
      { key: "addon:com.cinemeta:movie:top", hidden: false, title: "Trending" },
      { key: "builtin:continue_watching", hidden: true },
    ]);
  });

  it("pins rows and picks hero rows from a request, saved with the TV settings, and Undo puts them back", async () => {
    const FOLDER = row({ key: "collection:c1", title: "Streaming", source: "collection" });
    const rows = [...ROWS, FOLDER];
    getHomeLayout.mockResolvedValue({ rows, version: 3, updatedAt: null });
    // A pin for a row this page doesn't show stays where it is.
    getTvSettings.mockResolvedValue({
      settings: {
        features: { layout_settings: { pinned_home_catalog_keys: { type: "string", value: JSON.stringify(["com.cinemeta_movie_top", "tv_only_row"]) } } },
      },
      version: 2,
      updatedAt: null,
    });
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    suggestHomeLayout.mockResolvedValue({
      rows,
      summary: "Pinned Streaming first.",
      pinned: ["collection:c1", "addon:com.cinemeta:movie:top"],
      hero: ["addon:com.cinemeta:movie:top"],
    });
    await renderLayout();
    const user = userEvent.setup();
    await user.type(await screen.findByLabelText(/Describe the Home screen you want/), "pin my streaming row");
    await user.click(screen.getByRole("button", { name: /Arrange/ }));

    expect(suggestHomeLayout.mock.calls[0]![3]).toEqual({ pinned: ["addon:com.cinemeta:movie:top"], hero: [] });
    await screen.findByText(/Pinned Streaming first\./);
    expect(screen.getByRole("switch", { name: "Pin Streaming to the top" })).toBeChecked();
    expect(screen.getByRole("checkbox", { name: "Use Popular in the hero" })).toBeChecked();
    expect(screen.getByText(/Pinned 1 of 3/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /Undo suggestion/ }));
    expect(screen.getByRole("switch", { name: "Pin Streaming to the top" })).not.toBeChecked();
    expect(screen.getByRole("checkbox", { name: "Use Popular in the hero" })).not.toBeChecked();

    await user.click(screen.getByRole("button", { name: /Arrange/ }));
    await screen.findByText(/Pinned Streaming first\./);
    await user.click(screen.getByRole("button", { name: /Save layout/ }));
    await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(1));
    const saved = (saveTvSettings.mock.calls[0]![1] as { features: { layout_settings: Record<string, { value: string }> } }).features;
    expect(JSON.parse(saved.layout_settings.pinned_home_catalog_keys!.value)).toEqual([
      "collection_c1",
      "com.cinemeta_movie_top",
      "tv_only_row",
    ]);
    expect(JSON.parse(saved.layout_settings.hero_catalog_keys!.value)).toEqual(["com.cinemeta_movie_top"]);
  });

  describe("new rows (#1649)", () => {
    const proposal = (ref: string, title: string, afterKey: string | null) => ({
      ref,
      title,
      description: "Films · Sci-Fi · 1990–1999 · most popular first",
      rules: { mediaType: "MOVIE" as const, sortBy: "popularity.desc", filters: { withGenres: "878" } },
      afterKey,
    });

    it("lists proposed rows as Will create, makes only the ticked ones when confirmed, and places them", async () => {
      getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
      suggestHomeLayout.mockResolvedValue({
        rows: ROWS,
        summary: "Added a 90s sci-fi row.",
        newRows: [proposal("a", "90s Sci-Fi", "builtin:continue_watching"), proposal("b", "Space Operas", null)],
      });
      createSuggestedRows.mockResolvedValue({ rows: [row({ key: "list:new1", title: "90s Sci-Fi", source: "list" })] });
      saveHomeLayout.mockImplementation(async () => ({ rows: ROWS, version: 4, updatedAt: null }));
      await renderLayout();
      const user = userEvent.setup();
      await user.type(await screen.findByLabelText(/Describe the Home screen you want/), "a 90s sci-fi row");
      await user.click(screen.getByRole("button", { name: /Arrange/ }));

      const box = await screen.findByRole("group", { name: "Will create" });
      expect(within(box).getByText("90s Sci-Fi")).toBeInTheDocument();
      expect(within(box).getByText(/1990–1999 · most popular first · after “Continue Watching”/)).toBeInTheDocument();
      expect(within(box).getByText(/at the top/)).toBeInTheDocument();
      // Nothing is made just by asking.
      expect(createSuggestedRows).not.toHaveBeenCalled();

      await user.click(within(box).getByRole("checkbox", { name: /Space Operas/ }));
      await user.click(within(box).getByRole("button", { name: "Create 1 row" }));
      await waitFor(() => expect(createSuggestedRows).toHaveBeenCalledTimes(1));
      expect(createSuggestedRows).toHaveBeenCalledWith(
        PROFILE.id,
        [{ title: "90s Sci-Fi", description: proposal("a", "", null).description, rules: proposal("a", "", null).rules }],
        expect.any(String)
      );
      expect(await screen.findByText(/Made “90s Sci-Fi” in Lists/)).toBeInTheDocument();
      expect(screen.queryByRole("group", { name: "Will create" })).not.toBeInTheDocument();

      await user.click(screen.getByRole("button", { name: /Save layout/ }));
      await waitFor(() => expect(saveHomeLayout).toHaveBeenCalledTimes(1));
      expect(saveHomeLayout.mock.calls[0]![1].map((r) => r.key)).toEqual([
        "builtin:continue_watching",
        "list:new1",
        "addon:com.cinemeta:movie:top",
        "list:l1",
      ]);
    });

    it("holds Save layout while the rows are being made, so its answer can't drop them", async () => {
      getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
      // A new order too, so there is an edit Save could send.
      suggestHomeLayout.mockResolvedValue({ rows: [...ROWS].reverse(), summary: "", newRows: [proposal("a", "90s Sci-Fi", null)] });
      let finish: (value: { rows: HomeRow[] }) => void = () => {};
      createSuggestedRows.mockImplementation(() => new Promise((resolve) => (finish = resolve)));
      await renderLayout();
      const user = userEvent.setup();
      await user.click(await screen.findByRole("button", { name: /Improve it for me/ }));
      expect(await screen.findByRole("button", { name: /Save layout/ })).toBeEnabled();
      await user.click(await screen.findByRole("button", { name: "Create 1 row" }));
      await waitFor(() => expect(screen.getByRole("button", { name: /Save layout/ })).toBeDisabled());
      finish({ rows: [row({ key: "list:new1", title: "90s Sci-Fi", source: "list" })] });
      expect(await screen.findByText(/Made “90s Sci-Fi” in Lists/)).toBeInTheDocument();
      // The assistant reports it's done from an effect, so Save comes back a render after the notice.
      await waitFor(() => expect(screen.getByRole("button", { name: /Save layout/ })).toBeEnabled());
    });

    it("makes nothing when told not to", async () => {
      getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
      suggestHomeLayout.mockResolvedValue({ rows: ROWS, summary: "", newRows: [proposal("a", "90s Sci-Fi", null)] });
      await renderLayout();
      const user = userEvent.setup();
      await user.click(await screen.findByRole("button", { name: /Improve it for me/ }));
      const box = await screen.findByRole("group", { name: "Will create" });
      await user.click(within(box).getByRole("button", { name: "Don't create" }));
      expect(screen.queryByRole("group", { name: "Will create" })).not.toBeInTheDocument();
      expect(createSuggestedRows).not.toHaveBeenCalled();
    });

    it("says why the rows couldn't be made, and keeps the proposal", async () => {
      getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
      suggestHomeLayout.mockResolvedValue({ rows: ROWS, summary: "", newRows: [proposal("a", "90s Sci-Fi", null)] });
      createSuggestedRows.mockRejectedValue(new ApiError("New rows are filled from TMDB, which needs a TMDB key.", 409, "tmdb_not_configured"));
      await renderLayout();
      const user = userEvent.setup();
      await user.click(await screen.findByRole("button", { name: /Improve it for me/ }));
      await user.click(await screen.findByRole("button", { name: "Create 1 row" }));
      expect(await screen.findByRole("alert")).toHaveTextContent(/TMDB key/);
      expect(screen.getByRole("group", { name: "Will create" })).toBeInTheDocument();
    });

    // #1652: the first answer may be lost after the server made the lists.
    it("confirms the same rows again under the same id, and other rows under a new one", async () => {
      getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
      suggestHomeLayout.mockResolvedValue({ rows: ROWS, summary: "", newRows: [proposal("a", "90s Sci-Fi", null), proposal("b", "Space Operas", null)] });
      createSuggestedRows.mockRejectedValue(new ApiError("Network error", 0));
      await renderLayout();
      const user = userEvent.setup();
      await user.click(await screen.findByRole("button", { name: /Improve it for me/ }));
      const box = await screen.findByRole("group", { name: "Will create" });
      await user.click(within(box).getByRole("button", { name: "Create 2 rows" }));
      await screen.findByRole("alert");
      await user.click(within(box).getByRole("button", { name: "Create 2 rows" }));
      await waitFor(() => expect(createSuggestedRows).toHaveBeenCalledTimes(2));
      const first = createSuggestedRows.mock.calls[0]![2];
      expect(first).toEqual(expect.any(String));
      expect(createSuggestedRows.mock.calls[1]![2]).toBe(first);

      // Fewer rows ticked is another confirmation.
      await user.click(within(box).getByRole("checkbox", { name: /Space Operas/ }));
      await user.click(within(box).getByRole("button", { name: "Create 1 row" }));
      await waitFor(() => expect(createSuggestedRows).toHaveBeenCalledTimes(3));
      expect(createSuggestedRows.mock.calls[2]![2]).not.toBe(first);
    });
  });

  it("undoes a suggestion", async () => {
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    suggestHomeLayout.mockResolvedValue({ rows: [ROWS[2]!, ROWS[0]!, ROWS[1]!], summary: "" });
    await renderLayout();
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Improve it for me" }));
    await user.click(await screen.findByRole("button", { name: /Undo suggestion/ }));
    const names = within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem").map((li) => li.textContent);
    expect(names[0]).toContain("Continue Watching");
    expect(screen.getByRole("button", { name: /Save layout/ })).toBeDisabled();
  });

  it("stops offering Undo once the rows are edited after a suggestion", async () => {
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    suggestHomeLayout.mockResolvedValue({ rows: [ROWS[2]!, ROWS[0]!, ROWS[1]!], summary: "" });
    await renderLayout();
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Improve it for me" }));
    expect(await screen.findByRole("button", { name: /Undo suggestion/ })).toBeInTheDocument();
    await user.click(screen.getByRole("switch", { name: "Show Popular on Home" }));

    expect(screen.queryByRole("button", { name: /Undo suggestion/ })).not.toBeInTheDocument();
    expect(screen.getByRole("switch", { name: "Show Popular on Home" })).not.toBeChecked();
    const names = within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem").map((li) => li.textContent);
    expect(names[0]).toContain("Watchlist");
  });

  it("keeps a row being dragged rather than a suggestion that arrives meanwhile", async () => {
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    let answer!: (value: { rows: HomeRow[]; summary: string }) => void;
    suggestHomeLayout.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    await renderLayout();
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Improve it for me" }));
    const items = () => within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem");
    fireEvent.dragStart(items()[2]!, { dataTransfer: { setData: () => {}, effectAllowed: "" } });
    await act(async () => answer({ rows: [ROWS[2]!, ROWS[0]!, ROWS[1]!], summary: "" }));
    expect(await screen.findByText(/suggestion wasn't applied/)).toBeInTheDocument();

    fireEvent.drop(items()[0]!);
    const names = items().map((li) => li.textContent);
    expect(names[0]).toContain("Watchlist");
    expect(names[1]).toContain("Continue Watching");
    expect(names[2]).toContain("Popular");
  });

  it("keeps a name being typed rather than a suggestion that arrives meanwhile", async () => {
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    let answer!: (value: { rows: HomeRow[]; summary: string }) => void;
    suggestHomeLayout.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    await renderLayout();
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Improve it for me" }));
    await user.click(screen.getByRole("button", { name: "Rename Popular" }));
    await user.type(screen.getByLabelText("New name for Popular"), " now");
    await act(async () => answer({ rows: [ROWS[2]!, ROWS[0]!, ROWS[1]!], summary: "" }));

    expect(await screen.findByText(/suggestion wasn't applied/)).toBeInTheDocument();
    expect(screen.getByLabelText("New name for Popular")).toHaveValue("Popular now");
    const names = within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem").map((li) => li.textContent);
    expect(names[0]).toContain("Continue Watching");
  });

  it("drops a suggestion that arrives after the changes were discarded", async () => {
    getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    let answer!: (value: { rows: HomeRow[]; summary: string }) => void;
    suggestHomeLayout.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    await renderLayout();
    const user = userEvent.setup();
    await user.click(screen.getByRole("switch", { name: "Show Watchlist on Home" }));
    await user.click(await screen.findByRole("button", { name: "Improve it for me" }));
    await user.click(screen.getByRole("button", { name: /Discard changes/ }));
    await waitFor(() => expect(screen.queryByText("Loading Home rows…")).not.toBeInTheDocument());
    await act(async () => answer({ rows: [{ ...ROWS[2]!, hidden: true }, ROWS[0]!, ROWS[1]!], summary: "" }));

    expect(screen.getByRole("switch", { name: "Show Watchlist on Home" })).toBeChecked();
    expect(screen.getByRole("button", { name: /Save layout/ })).toBeDisabled();
  });

  it("points to the AI settings when no provider is set up", async () => {
    await renderLayout();
    expect(await screen.findByRole("link", { name: /AI recommendations/ })).toHaveAttribute("href", "/settings?section=ai");
    expect(screen.queryByLabelText(/Describe the Home screen you want/)).not.toBeInTheDocument();
  });
});
