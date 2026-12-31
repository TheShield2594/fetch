import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TvAddon } from "../api";
import type { HelperSession } from "../api/help";
import { HELP_POLL_MS, HelpSessionPage } from "./HelpSessionPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getTvAddons: vi.fn(),
      updateTvAddon: vi.fn(),
      replaceTvAddons: vi.fn(),
      getTvSettings: vi.fn(),
      saveTvSettings: vi.fn(),
      getProfiles: vi.fn(),
    },
  };
});

// The settings editor has its own suite; here it only matters whose settings it is handed.
vi.mock("../components/tv/TvSettingsForm", () => ({
  TvSettingsForm: ({ profile, section }: { profile?: { id: string }; section?: string }) => (
    <p>
      settings editor for {profile?.id ?? "the open profile"} ({section})
    </p>
  ),
}));

vi.mock("../api/help", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api/help")>()),
  helpApi: { getHelpSession: vi.fn(), leaveHelpSession: vi.fn() },
}));

const { api, ApiError, runtimeConfig } = await import("../api");
const { helpApi } = await import("../api/help");
const getHelpSession = vi.mocked(helpApi.getHelpSession);
const leaveHelpSession = vi.mocked(helpApi.leaveHelpSession);
const getTvAddons = vi.mocked(api.getTvAddons);
const updateTvAddon = vi.mocked(api.updateTvAddon);
const replaceTvAddons = vi.mocked(api.replaceTvAddons);
const getTvSettings = vi.mocked(api.getTvSettings);
const saveTvSettings = vi.mocked(api.saveTvSettings);
const getProfiles = vi.mocked(api.getProfiles);

const SESSION_ID = "5b0e7f43-1b9e-4a39-9f43-0a3c55c6b0a1";
const HELPED = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const MINE = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

const session = (changes: Partial<HelperSession> = {}): HelperSession => ({
  id: SESSION_ID,
  deviceName: "Mum's TV",
  profile: { id: HELPED, name: "Mum" },
  addonsProfileId: HELPED,
  expiresAt: new Date(Date.now() + 45 * 60_000).toISOString(),
  open: true,
  report: {
    rows: [
      { key: "network", tone: "good", title: "Internet", detail: "Connected" },
      { key: "addons", tone: "attention", title: "Addons", detail: "<b>Torrentio</b> isn't answering" },
      { key: "sync", tone: "checking", title: "Website", detail: "Checking…" },
    ],
    addons: [
      { name: "Cinemeta", enabled: true, status: "ok" },
      { name: "Torrentio", enabled: true, status: "failing" },
    ],
    appVersion: "2.3.0",
  },
  reportAt: new Date(Date.now() - 2 * 60_000).toISOString(),
  ...changes,
});

const addon = (id: string, name: string, manifestUrl = `https://addons.example/${id}/manifest.json`, enabled = true): TvAddon => ({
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

function renderPage() {
  return render(
    <MemoryRouter initialEntries={[`/help/${SESSION_ID}`]}>
      <Routes>
        <Route path="/help/:sessionId" element={<HelpSessionPage />} />
        <Route path="/help" element={<p>code page</p>} />
      </Routes>
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  getHelpSession.mockResolvedValue({ session: session() });
  getTvAddons.mockImplementation(async (profileId: string) =>
    profileId === HELPED
      ? { addons: [addon("cinemeta", "Cinemeta"), addon("torrentio", "Torrentio")], updatedAt: null }
      : { addons: [], updatedAt: null }
  );
  getProfiles.mockResolvedValue({ profiles: [{ id: MINE, name: "Sam", hasPin: false }] });
});

afterEach(() => {
  vi.useRealTimers();
});

describe("HelpSessionPage", () => {
  it("says whose TV it is, how long is left, and draws the report as plain text", async () => {
    renderPage();

    expect(await screen.findByRole("heading", { level: 1, name: "Helping Mum's TV · Mum" })).toBeInTheDocument();
    expect(screen.getByText(/45 minutes left/)).toBeInTheDocument();
    expect(getHelpSession).toHaveBeenCalledWith(SESSION_ID, expect.anything());

    const rows = within(screen.getByRole("list", { name: "What the TV checked" })).getAllByRole("listitem");
    expect(rows.map((row) => row.getAttribute("data-tone"))).toEqual(["good", "attention", "checking"]);
    expect(rows[0]).toHaveTextContent("Good: Internet");
    expect(rows[1]).toHaveTextContent("Needs a look: Addons");
    // Markup from the TV is text, never HTML.
    expect(rows[1]).toHaveTextContent("<b>Torrentio</b> isn't answering");
    expect(rows[1]?.querySelector("b")).toBeNull();
    expect(screen.getByText(/Last updated 2m ago · Fetch 2.3.0 on the TV/)).toBeInTheDocument();
  });

  it("says when the TV hasn't sent its report yet", async () => {
    getHelpSession.mockResolvedValue({ session: session({ report: null, reportAt: null }) });
    renderPage();

    expect(await screen.findByText("Mum's TV hasn't sent its check yet. It shows here as soon as it does.")).toBeInTheDocument();
  });

  it("lists the failing addons first, and turns one off on the helped profile", async () => {
    const user = userEvent.setup();
    updateTvAddon.mockResolvedValue({ addon: addon("torrentio", "Torrentio", undefined, false) });
    renderPage();

    const list = await screen.findByRole("list", { name: "Mum's addons" });
    const items = await within(list).findAllByRole("listitem");
    expect(items.map((item) => item.textContent)).toEqual([
      expect.stringContaining("Torrentio"),
      expect.stringContaining("Cinemeta"),
    ]);
    expect(items[0]).toHaveTextContent("Not answering — turn it off");
    expect(getTvAddons).toHaveBeenCalledWith(HELPED);

    await user.click(within(list).getByRole("button", { name: "Turn Torrentio off" }));

    await waitFor(() => expect(updateTvAddon).toHaveBeenCalledWith(HELPED, "torrentio", { enabled: false }));
    expect(await screen.findByText(/Torrentio is off\./)).toBeInTheDocument();
    expect(within(list).getByRole("switch", { name: "Torrentio on" })).not.toBeChecked();
    expect(within(list).getByText("Not answering · off")).toBeInTheDocument();
  });

  it("changes the main profile's addons when the helped profile uses them", async () => {
    const user = userEvent.setup();
    const MAIN = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
    getHelpSession.mockResolvedValue({ session: session({ addonsProfileId: MAIN }) });
    getTvAddons.mockResolvedValue({ addons: [addon("cinemeta", "Cinemeta")], updatedAt: null });
    updateTvAddon.mockResolvedValue({ addon: addon("cinemeta", "Cinemeta", undefined, false) });
    renderPage();

    await user.click(await screen.findByRole("switch", { name: "Cinemeta on" }));
    expect(getTvAddons).toHaveBeenCalledWith(MAIN);
    await waitFor(() => expect(updateTvAddon).toHaveBeenCalledWith(MAIN, "cinemeta", { enabled: false }));
  });

  it("says why the addons are out of reach when the main profile's PIN protects them", async () => {
    getHelpSession.mockResolvedValue({ session: session({ addonsProfileId: "main", addonsLocked: true }) });
    renderPage();

    expect(await screen.findByText(/the main profile has a PIN/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Copy my setup" })).not.toBeInTheDocument();
    expect(getTvAddons).not.toHaveBeenCalled();
  });

  it("tells two addons with one name apart by the id the server matched", async () => {
    getHelpSession.mockResolvedValue({
      session: session({
        report: {
          rows: [],
          addons: [
            { name: "Torrents", enabled: true, status: "ok", addonId: "torrents-a" },
            { name: "Torrents", enabled: true, status: "failing", addonId: "torrents-b" },
          ],
        },
      }),
    });
    getTvAddons.mockResolvedValue({
      addons: [addon("torrents-a", "Torrents"), addon("torrents-b", "Torrents")],
      updatedAt: null,
    });
    renderPage();

    const list = await screen.findByRole("list", { name: "Mum's addons" });
    const items = await within(list).findAllByRole("listitem");
    expect(items.map((item) => item.getAttribute("data-failing"))).toEqual(["true", null]);
    expect(within(list).getAllByRole("button", { name: "Turn Torrents off" })).toHaveLength(1);
  });

  it("reads the list again when the TV's report gets there before its upload", async () => {
    getHelpSession.mockResolvedValue({
      session: session({ report: { rows: [], addons: [{ name: "Cinemeta", enabled: false, status: "ok", addonId: "cinemeta" }] } }),
    });
    // The TV turned it off and said so; the list it uploads lands a moment later.
    getTvAddons
      .mockResolvedValueOnce({ addons: [addon("cinemeta", "Cinemeta")], updatedAt: null })
      .mockResolvedValue({ addons: [addon("cinemeta", "Cinemeta", undefined, false)], updatedAt: null });
    renderPage();

    const toggle = await screen.findByRole("switch", { name: "Cinemeta on" });
    expect(toggle).toBeChecked();
    await waitFor(() => expect(screen.getByRole("switch", { name: "Cinemeta on" })).not.toBeChecked(), { timeout: 3_000 });
    expect(getTvAddons).toHaveBeenCalledTimes(2);
  });

  it("turns any addon on or off with its switch", async () => {
    const user = userEvent.setup();
    updateTvAddon.mockResolvedValue({ addon: addon("cinemeta", "Cinemeta", undefined, false) });
    renderPage();

    await user.click(await screen.findByRole("switch", { name: "Cinemeta on" }));
    await waitFor(() => expect(updateTvAddon).toHaveBeenCalledWith(HELPED, "cinemeta", { enabled: false }));
  });

  it("hands the settings editor the helped profile", async () => {
    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByText(`settings editor for ${HELPED} (playback)`)).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText("Which settings"), "subtitles");
    expect(screen.getByText(`settings editor for ${HELPED} (subtitles)`)).toBeInTheDocument();
  });

  it("copies the helper's setup over, in order, after asking", async () => {
    const user = userEvent.setup();
    const calls: string[] = [];
    const addonBase = runtimeConfig.getAddonBase();
    getTvAddons.mockImplementation(async (profileId: string) => {
      calls.push(`GET addons ${profileId}`);
      return profileId === MINE
        ? {
            addons: [
              addon("aio", "AIOStreams", "https://aio.example/manifest.json", true),
              addon("old", "Old", "https://old.example/manifest.json", false),
              // The helper's own Fetch addon: their lists, not Mum's.
              { ...addon("mine", "Fetch", `${addonBase}/p/${MINE}/manifest.json`), ownAddon: true },
            ],
            updatedAt: null,
          }
        : {
            // As the server answers a helper: no address, on any of them.
            addons: [
              { ...addon("theirs", "Fetch"), manifestUrl: null, ownAddon: true },
              { ...addon("torrentio", "Torrentio"), manifestUrl: null },
            ],
            updatedAt: null,
          };
    });
    replaceTvAddons.mockImplementation(async (profileId) => {
      calls.push(`PUT addons ${profileId}`);
      return { addons: [] };
    });
    const mySettings = { version: 1, features: { player_settings: { x: { type: "int", value: 1 } } } };
    getTvSettings.mockImplementation(async (profileId: string) => {
      calls.push(`GET settings ${profileId}`);
      return profileId === MINE
        ? { settings: mySettings, version: 9, updatedAt: null }
        : { settings: {}, version: 4, updatedAt: null };
    });
    saveTvSettings.mockImplementation(async (profileId, settings, version) => {
      calls.push(`PUT settings ${profileId}@${version}`);
      return { settings, version: version + 1, updatedAt: new Date().toISOString() };
    });
    renderPage();

    const copySection = await screen.findByRole("region", { name: "Copy my setup" });
    await waitFor(() => expect(within(copySection).getByLabelText("Copy from")).toHaveValue(MINE));
    calls.length = 0;

    await user.click(within(copySection).getByRole("button", { name: "Copy my setup" }));
    expect(within(copySection).getByText(/This replaces every addon and TV setting Mum has on Mum's TV/)).toBeInTheDocument();
    expect(replaceTvAddons).not.toHaveBeenCalled();
    await user.click(within(copySection).getByRole("button", { name: "Replace their setup" }));

    expect(await within(copySection).findByText(/Copied\. Mum's TV picks up your addons and settings/)).toBeInTheDocument();
    expect(calls.slice(0, 6)).toEqual([
      `GET addons ${MINE}`,
      `GET addons ${HELPED}`,
      `PUT addons ${HELPED}`,
      `GET settings ${MINE}`,
      `GET settings ${HELPED}`,
      `PUT settings ${HELPED}@4`,
    ]);
    expect(replaceTvAddons).toHaveBeenCalledWith(HELPED, [
      { id: "theirs", enabled: true, name: "Fetch" },
      { manifestUrl: "https://aio.example/manifest.json", enabled: true, name: "AIOStreams" },
      { manifestUrl: "https://old.example/manifest.json", enabled: false, name: "Old" },
    ]);
    expect(saveTvSettings).toHaveBeenCalledWith(HELPED, mySettings, 4);
  });

  it("doesn't offer a PIN profile it can't read without the PIN", async () => {
    getProfiles.mockResolvedValue({
      profiles: [
        { id: MINE, name: "Sam", hasPin: true },
        { id: "cccccccc-cccc-4ccc-8ccc-cccccccccccc", name: "Kim", hasPin: false },
      ],
    });
    renderPage();

    const copySection = await screen.findByRole("region", { name: "Copy my setup" });
    expect(await within(copySection).findByRole("option", { name: "Sam (has a PIN)" })).toBeDisabled();
    expect(within(copySection).getByLabelText("Copy from")).toHaveValue("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    expect(within(copySection).getByText(/open that profile on this website first/)).toBeInTheDocument();
  });

  it("asks again every few seconds, and stops once the TV has ended it", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
    renderPage();
    expect(await screen.findByRole("heading", { level: 1, name: "Helping Mum's TV · Mum" })).toBeInTheDocument();
    expect(getHelpSession).toHaveBeenCalledTimes(1);
    // The poll starts in an effect of the same render that shows the heading; on a slow
    // runner that effect can still be pending here. Let it run before moving the clock,
    // or the clock moves before the interval exists.
    await act(async () => {});

    await act(async () => {
      vi.advanceTimersByTime(HELP_POLL_MS);
    });
    expect(getHelpSession).toHaveBeenCalledTimes(2);

    getHelpSession.mockResolvedValue({ session: { id: SESSION_ID, open: false } });
    await act(async () => {
      vi.advanceTimersByTime(HELP_POLL_MS);
    });
    expect(getHelpSession).toHaveBeenCalledTimes(3);

    expect(await screen.findByRole("status")).toHaveTextContent("Mum's TV ended help.");
    expect(screen.queryByRole("region", { name: "Addons" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Leave" })).not.toBeInTheDocument();
    // The report stays up to read.
    expect(screen.getByRole("region", { name: "Check everything" })).toBeInTheDocument();

    await act(async () => {
      vi.advanceTimersByTime(HELP_POLL_MS * 3);
    });
    expect(getHelpSession).toHaveBeenCalledTimes(3);
  });

  it("says a session opened after it ended is over", async () => {
    getHelpSession.mockResolvedValue({ session: { id: SESSION_ID, open: false } });
    renderPage();
    expect(await screen.findByRole("alert")).toHaveTextContent("This help session has ended.");
    expect(screen.getByRole("link", { name: "Type a code" })).toBeInTheDocument();
  });

  it("leaves after asking, and says so", async () => {
    const user = userEvent.setup();
    leaveHelpSession.mockResolvedValue(undefined);
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Leave" }));
    await user.click(screen.getByRole("button", { name: "Stop helping" }));

    await waitFor(() => expect(leaveHelpSession).toHaveBeenCalledWith(SESSION_ID));
    expect(await screen.findByRole("status")).toHaveTextContent("You stopped helping Mum's TV.");
    expect(screen.getByRole("link", { name: "Help with another code" })).toHaveAttribute("href", "/help");
  });

  it("ends the session when the helper goes to another page", async () => {
    leaveHelpSession.mockResolvedValue(undefined);
    const view = renderPage();
    expect(await screen.findByRole("button", { name: "Leave" })).toBeInTheDocument();
    expect(leaveHelpSession).not.toHaveBeenCalled();

    view.unmount();

    await waitFor(() => expect(leaveHelpSession).toHaveBeenCalledWith(SESSION_ID));
    expect(leaveHelpSession).toHaveBeenCalledTimes(1);
  });

  it("tries a leave that failed in passing again after the page has gone", async () => {
    leaveHelpSession.mockRejectedValueOnce(new ApiError("Service unavailable", 503)).mockResolvedValue(undefined);
    const view = renderPage();
    expect(await screen.findByRole("button", { name: "Leave" })).toBeInTheDocument();

    vi.useFakeTimers();
    try {
      view.unmount();
      await vi.advanceTimersByTimeAsync(0);
      expect(leaveHelpSession).toHaveBeenCalledTimes(1);

      await vi.advanceTimersByTimeAsync(2_000);
      expect(leaveHelpSession).toHaveBeenCalledTimes(2);
      await vi.advanceTimersByTimeAsync(60_000);
      expect(leaveHelpSession).toHaveBeenCalledTimes(2);
    } finally {
      vi.useRealTimers();
    }
  });

  it("doesn't try again once the session is no longer there to leave", async () => {
    leaveHelpSession.mockRejectedValue(new ApiError("Help session not found", 404));
    const view = renderPage();
    expect(await screen.findByRole("button", { name: "Leave" })).toBeInTheDocument();

    vi.useFakeTimers();
    try {
      view.unmount();
      await vi.advanceTimersByTimeAsync(60_000);
      expect(leaveHelpSession).toHaveBeenCalledTimes(1);
    } finally {
      vi.useRealTimers();
    }
  });

  it("keeps the session when a new page for it comes up before it has loaded", async () => {
    leaveHelpSession.mockResolvedValue(undefined);
    const first = renderPage();
    expect(await screen.findByRole("button", { name: "Leave" })).toBeInTheDocument();

    // The shell swaps the page around the session: the new one starts not
    // knowing the session is open, and is still asking when the old one goes.
    getHelpSession.mockReturnValue(new Promise(() => {}));
    first.unmount();
    renderPage();

    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(leaveHelpSession).not.toHaveBeenCalled();
  });

  it("says plainly when the session isn't this helper's", async () => {
    getHelpSession.mockRejectedValue(new ApiError("Help session not found", 404));
    renderPage();

    expect(await screen.findByRole("alert")).toHaveTextContent("This help session isn't there.");
    expect(screen.getByRole("link", { name: "Type a code" })).toHaveAttribute("href", "/help");
  });
});
