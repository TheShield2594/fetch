import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Profile, TvAddon } from "../api";
import type { OpenedSetupShare } from "../api/setupShares";
import { applySharedSetup, ImportSetupPage } from "./ImportSetupPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getProfiles: vi.fn(),
      getTvAddons: vi.fn(),
      addTvAddon: vi.fn(),
      getTvSettings: vi.fn(),
      saveTvSettings: vi.fn(),
      getCollections: vi.fn(),
      saveCollections: vi.fn(),
    },
  };
});

vi.mock("../api/setupShares", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api/setupShares")>()),
  setupSharesApi: { openSetupShare: vi.fn() },
}));

const { api, ApiError, runtimeConfig } = await import("../api");
const { setupSharesApi } = await import("../api/setupShares");
const openSetupShare = vi.mocked(setupSharesApi.openSetupShare);
const getProfiles = vi.mocked(api.getProfiles);
const getTvAddons = vi.mocked(api.getTvAddons);
const addTvAddon = vi.mocked(api.addTvAddon);
const getTvSettings = vi.mocked(api.getTvSettings);
const saveTvSettings = vi.mocked(api.saveTvSettings);
const getCollections = vi.mocked(api.getCollections);
const saveCollections = vi.mocked(api.saveCollections);

const ROW = (id: string, title: string) => ({ id, title, folders: [{ id: `${id}-f`, title: "Picks", sources: [] }] }) as never;

const MAIN = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const SAM = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const KID = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const LOCKED = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

const LINK = `https://theirs.example/shared/setup/ABCD-EFGH-JKMN?api=${encodeURIComponent("https://theirs.example/api")}`;
const CINEMETA = "https://v3-cinemeta.strem.io/manifest.json";
const TORRENTIO = "https://torrentio.strem.fun/manifest.json";
const SUBS = "https://opensubtitles-v3.strem.io/manifest.json";

const mainProfile: Profile = { id: MAIN, name: "Jo", hasPin: false };
const sam: Profile = { id: SAM, name: "Sam", hasPin: false };
const kid: Profile = {
  id: KID,
  name: "Mia",
  hasPin: false,
  parental: { isKidsProfile: true, maxRating: null, allowUnrated: false },
};
const locked: Profile = { id: LOCKED, name: "Alex", hasPin: true };

const shared = (changes: Partial<OpenedSetupShare> = {}): OpenedSetupShare => ({
  label: "Pat",
  expiresAt: "2026-12-16T12:00:00.000Z",
  fromThisWebsite: false,
  addons: [
    { name: "Cinemeta", manifestUrl: CINEMETA },
    { name: "Torrentio", manifestUrl: TORRENTIO },
    { name: "Subtitles", manifestUrl: SUBS },
  ],
  settings: { theme: "dark" },
  ...changes,
});

const addon = (id: string, name: string, manifestUrl: string, enabled = true): TvAddon => ({
  id,
  manifestUrl,
  host: new URL(manifestUrl).host,
  ownAddon: false,
  position: 0,
  enabled,
  addonId: id,
  name,
  version: "1.0.0",
  description: null,
  logo: null,
  types: ["movie"],
  resources: ["stream"],
  catalogs: [],
  configurable: false,
  configureUrl: null,
  reachable: true,
  manifestFetchedAt: null,
});

function renderPage(entry = `/import-setup?link=${encodeURIComponent(LINK)}`) {
  return render(
    <MemoryRouter initialEntries={[entry]}>
      <ImportSetupPage />
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  runtimeConfig.setProfileId(SAM);
  openSetupShare.mockResolvedValue({ share: shared() });
  getProfiles.mockResolvedValue({ profiles: [mainProfile, sam, kid, locked] });
  // Sam has Cinemeta already, and a disabled addon of their own.
  getTvAddons.mockImplementation(async (profileId: string) => ({
    addons:
      profileId === SAM
        ? [addon("c", "Cinemeta", CINEMETA), addon("own", "Mine", "https://mine.example/manifest.json", false)]
        : [addon("m", "Main's", "https://main.example/manifest.json")],
    updatedAt: null,
  }));
  addTvAddon.mockResolvedValue({ addon: {} as TvAddon });
  getTvSettings.mockResolvedValue({ settings: {} as never, version: 4, updatedAt: null });
  saveTvSettings.mockResolvedValue({ settings: {} as never, version: 5, updatedAt: null });
});

describe("ImportSetupPage", () => {
  it("opens the link it was given and shows what's in it, with installed addons disabled", async () => {
    renderPage();

    expect(screen.getByRole("textbox", { name: "Link or code" })).toHaveValue(LINK);
    await waitFor(() => expect(openSetupShare).toHaveBeenCalledWith(LINK));
    expect(openSetupShare).toHaveBeenCalledTimes(1);
    expect(await screen.findByRole("heading", { name: "Pat's setup" })).toBeInTheDocument();

    const cinemeta = await screen.findByRole("checkbox", { name: /Cinemeta/ });
    await waitFor(() => expect(cinemeta).toBeDisabled());
    expect(cinemeta).not.toBeChecked();
    expect(cinemeta.closest("label")).toHaveTextContent("Already installed");
    expect(screen.getByRole("checkbox", { name: /Torrentio/ })).toBeChecked();
    expect(screen.getByRole("checkbox", { name: /Subtitles/ })).toBeChecked();
    expect(screen.getByRole("checkbox", { name: /Use their TV settings/ })).not.toBeChecked();
    expect(screen.getByText(/replaces Sam's TV settings/)).toBeInTheDocument();
  });

  it("offers no kids profile, and a PIN profile only when it's the open one", async () => {
    renderPage();

    const select = await screen.findByRole("combobox", { name: "Add to" });
    expect(select).toHaveValue(SAM);
    const options = within(select).getAllByRole("option");
    expect(options.map((o) => o.textContent)).toEqual(["Jo", "Sam", "Alex (has a PIN)"]);
    expect(options[2]).toBeDisabled();
  });

  it("adds the new addons after the ones there, then saves the settings", async () => {
    const user = userEvent.setup();
    renderPage();

    await waitFor(() => expect(screen.getByRole("checkbox", { name: /Cinemeta/ })).toBeDisabled());
    await user.click(screen.getByRole("checkbox", { name: /Subtitles/ }));
    await user.click(screen.getByRole("checkbox", { name: /Use their TV settings/ }));
    await user.click(screen.getByRole("button", { name: "Add" }));

    expect(await screen.findByText("Added 1 addon and their settings to Sam. Your TVs pick it up in a few seconds.")).toBeInTheDocument();
    // Added one by one after what's there, never by replacing the whole list.
    expect(addTvAddon).toHaveBeenCalledTimes(1);
    expect(addTvAddon).toHaveBeenCalledWith(SAM, TORRENTIO);
    expect(getTvSettings).toHaveBeenCalledWith(SAM);
    expect(saveTvSettings).toHaveBeenCalledWith(SAM, { theme: "dark" }, 4);

    // Added, then the settings: in that order.
    const order = [
      ...getTvAddons.mock.invocationCallOrder.map((n) => [n, "getAddons"] as const),
      ...addTvAddon.mock.invocationCallOrder.map((n) => [n, "add"] as const),
      ...getTvSettings.mock.invocationCallOrder.map((n) => [n, "getSettings"] as const),
      ...saveTvSettings.mock.invocationCallOrder.map((n) => [n, "save"] as const),
    ]
      .sort((a, b) => a[0] - b[0])
      .map(([, name]) => name);
    // The first read is the page's own (which are installed); the last, its refresh after adding.
    expect(order).toEqual(["getAddons", "add", "getSettings", "save", "getAddons"]);
  });

  it("saves the settings over a TV's save once more on a 412", async () => {
    const user = userEvent.setup();
    saveTvSettings
      .mockRejectedValueOnce(new ApiError("Changed elsewhere", 412))
      .mockResolvedValueOnce({ settings: {} as never, version: 7, updatedAt: null });
    getTvSettings
      .mockResolvedValueOnce({ settings: {} as never, version: 4, updatedAt: null })
      .mockResolvedValueOnce({ settings: {} as never, version: 6, updatedAt: null });
    renderPage();

    await waitFor(() => expect(screen.getByRole("checkbox", { name: /Cinemeta/ })).toBeDisabled());
    await user.click(screen.getByRole("checkbox", { name: /Use their TV settings/ }));
    await user.click(screen.getByRole("button", { name: "Add" }));

    expect(await screen.findByText(/Added 2 addons and their settings to Sam/)).toBeInTheDocument();
    expect(saveTvSettings).toHaveBeenCalledTimes(2);
    expect(saveTvSettings).toHaveBeenLastCalledWith(SAM, { theme: "dark" }, 6);
  });

  it("puts addons on the main profile's list for a profile that uses it", async () => {
    const user = userEvent.setup();
    getProfiles.mockResolvedValue({ profiles: [mainProfile, { ...sam, usesPrimaryAddons: true }, kid] });
    renderPage();

    expect(await screen.findByText("These go on Jo's addons, which Sam uses.")).toBeInTheDocument();
    await waitFor(() => expect(getTvAddons).toHaveBeenCalledWith(MAIN));
    await user.click(screen.getByRole("button", { name: "Add" }));

    expect(await screen.findByText(/Added 3 addons to Jo, which Sam uses\./)).toBeInTheDocument();
    expect(addTvAddon.mock.calls).toEqual([
      [MAIN, CINEMETA],
      [MAIN, TORRENTIO],
      [MAIN, SUBS],
    ]);
    expect(getTvAddons).not.toHaveBeenCalledWith(SAM);
    expect(saveTvSettings).not.toHaveBeenCalled();
  });

  it("adds only settings to a profile whose main profile's addons are behind a PIN", async () => {
    const user = userEvent.setup();
    getProfiles.mockResolvedValue({
      profiles: [{ ...mainProfile, hasPin: true }, { ...sam, usesPrimaryAddons: true }, { id: "e", name: "Kim", hasPin: false }],
    });
    renderPage();

    const select = await screen.findByRole("combobox", { name: "Add to" });
    const options = within(select).getAllByRole("option");
    expect(options.map((o) => o.textContent)).toEqual(["Jo (has a PIN)", "Sam", "Kim"]);
    expect(select).toHaveValue(SAM);
    expect(await screen.findByText(/Sam uses Jo's addons, which has a PIN/)).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: /Torrentio/ })).toBeDisabled();

    await user.click(screen.getByRole("checkbox", { name: /Use their TV settings/ }));
    await user.click(screen.getByRole("button", { name: "Add" }));

    expect(await screen.findByText(/Added their settings to Sam/)).toBeInTheDocument();
    expect(addTvAddon).not.toHaveBeenCalled();
    expect(getTvAddons).not.toHaveBeenCalled();
    expect(saveTvSettings).toHaveBeenCalledWith(SAM, { theme: "dark" }, 4);
  });

  it("names an addon that couldn't be added and keeps the rest", async () => {
    const user = userEvent.setup();
    addTvAddon.mockImplementation(async (_profileId: string, url: string) => {
      if (url === TORRENTIO) throw new ApiError("Couldn't reach it", 400);
      return { addon: {} as TvAddon };
    });
    renderPage();

    await waitFor(() => expect(screen.getByRole("checkbox", { name: /Cinemeta/ })).toBeDisabled());
    await user.click(screen.getByRole("button", { name: "Add" }));

    expect(await screen.findByText(/Added 1 addon to Sam\..*Torrentio couldn't be added/)).toBeInTheDocument();
  });

  it("waits out the server's limit on additions and goes on, rather than calling the addon down", async () => {
    addTvAddon
      .mockResolvedValueOnce({ addon: {} as TvAddon })
      .mockRejectedValueOnce(new ApiError("Slow down", 429, undefined, 20))
      .mockResolvedValue({ addon: {} as TvAddon });
    const wait = vi.fn(async () => {});

    const result = await applySharedSetup({
      share: shared(),
      addonUrls: new Set([CINEMETA, TORRENTIO, SUBS]),
      useSettings: false,
      profileId: SAM,
      addonsProfileId: SAM,
      wait,
    });

    expect(wait).toHaveBeenCalledWith(20_000);
    expect(addTvAddon.mock.calls.map(([, url]) => url)).toEqual([CINEMETA, TORRENTIO, TORRENTIO, SUBS]);
    expect(result).toEqual({ addons: 3, failed: [], limited: [], settings: false, homeFolderRows: 0 });
  });

  it("says an addon the limit still turns away can be added by importing again", async () => {
    const user = userEvent.setup();
    addTvAddon.mockImplementation(async (_profileId: string, url: string) => {
      if (url === TORRENTIO) throw new ApiError("Slow down", 429, undefined, 0.001);
      return { addon: {} as TvAddon };
    });
    renderPage();

    await waitFor(() => expect(screen.getByRole("checkbox", { name: /Cinemeta/ })).toBeDisabled());
    await user.click(screen.getByRole("button", { name: "Add" }));

    expect(
      await screen.findByText(/Added 1 addon to Sam\..*Torrentio wasn't added yet.*Import again in a minute to add it\./)
    ).toBeInTheDocument();
    expect(screen.queryByText(/may be down/)).not.toBeInTheDocument();
  });

  it("shows the server's words for a link it won't open, and the wait after too many", async () => {
    const user = userEvent.setup();
    openSetupShare.mockRejectedValueOnce(new ApiError("That link isn't one, or it was turned off or has run out.", 404));
    renderPage();

    expect(await screen.findByRole("alert")).toHaveTextContent("That link isn't one, or it was turned off or has run out.");

    openSetupShare.mockRejectedValueOnce(new ApiError("Slow down", 429, undefined, 300));
    await user.click(screen.getByRole("button", { name: "Open" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Too many wrong links. Wait 5 minutes and try again.");
  });

  it("asks for a link before opening nothing", async () => {
    const user = userEvent.setup();
    renderPage("/import-setup");

    await user.click(screen.getByRole("button", { name: "Open" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Paste the link they sent you");
    expect(openSetupShare).not.toHaveBeenCalled();
  });
});

describe("Home folders in a shared setup", () => {
  it("adds the ticked rows beside the open profile's own, and retries once over a TV's save", async () => {
    getCollections
      .mockResolvedValueOnce({ collections: [ROW("mine", "Mine")], updatedAt: null, version: 2 })
      .mockResolvedValueOnce({ collections: [ROW("mine", "Mine"), ROW("tv", "From TV")], updatedAt: null, version: 3 });
    saveCollections
      .mockRejectedValueOnce(new ApiError("Changed", 412))
      .mockResolvedValueOnce({ collections: [], updatedAt: null, version: 4 });

    const result = await applySharedSetup({
      share: shared({ addons: [], settings: null, homeFolders: [ROW("r1", "Studios"), ROW("r2", "Moods")] }),
      addonUrls: new Set(),
      useSettings: false,
      homeFolderIds: new Set(["r2"]),
      profileId: SAM,
      addonsProfileId: SAM,
    });

    expect(result.homeFolderRows).toBe(1);
    const [rows, version] = saveCollections.mock.calls[1]!;
    expect(rows.map((row) => row.id)).toEqual(["mine", "tv", "r2"]);
    expect(version).toBe(3);
  });

  it("offers the rows for the open profile only", async () => {
    const user = userEvent.setup();
    openSetupShare.mockResolvedValue({ share: shared({ addons: [], settings: null, homeFolders: [ROW("r1", "Studios")] }) });
    getCollections.mockResolvedValue({ collections: [], updatedAt: null, version: 1 });
    saveCollections.mockResolvedValue({ collections: [], updatedAt: null, version: 2 });
    render(
      <MemoryRouter initialEntries={[`/import-setup?link=${encodeURIComponent(LINK)}`]}>
        <ImportSetupPage />
      </MemoryRouter>
    );

    await waitFor(() => expect(screen.getByRole("checkbox", { name: /Studios/ })).toBeChecked());
    await user.selectOptions(screen.getByRole("combobox", { name: "Add to" }), MAIN);
    expect(screen.getByRole("checkbox", { name: /Studios/ })).toBeDisabled();
    expect(screen.getByText(/switch to Jo first/)).toBeInTheDocument();

    await user.selectOptions(screen.getByRole("combobox", { name: "Add to" }), SAM);
    await user.click(screen.getByRole("button", { name: "Add" }));
    expect(await screen.findByText(/Added 1 Home folder row to Sam/)).toBeInTheDocument();
    expect(saveCollections.mock.calls[0]![0].map((r) => r.id)).toEqual(["r1"]);
  });
});
