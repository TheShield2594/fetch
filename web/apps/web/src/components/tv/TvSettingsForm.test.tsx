import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { TvSettingSectionId } from "@fetch/shared/tv-settings";
import { MemoryRouter } from "react-router";
import { TvSettingsForm } from "./TvSettingsForm";
import { APPLY_POLL_MS } from "./DeviceApplyStatus";
import type { Device } from "../../api";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: {
      getTvSettings: vi.fn(),
      saveTvSettings: vi.fn(),
      getTvAddons: vi.fn(),
      getHomeLayout: vi.fn(),
      getDevices: vi.fn(),
      getAiConfig: vi.fn(),
      suggestTvSettings: vi.fn(),
    },
  };
});

const { api, ApiError } = await import("../../api");
const getTvSettings = vi.mocked(api.getTvSettings);
const saveTvSettings = vi.mocked(api.saveTvSettings);
const getTvAddons = vi.mocked(api.getTvAddons);
const getHomeLayout = vi.mocked(api.getHomeLayout);
const getDevices = vi.mocked(api.getDevices);
const getAiConfig = vi.mocked(api.getAiConfig);
const suggestTvSettings = vi.mocked(api.suggestTvSettings);

const tvAddon = (id: string, name: string, enabled = true, position = 0) => ({
  id,
  manifestUrl: `https://addons.example/${id}/manifest.json`,
  host: "addons.example",
  ownAddon: false,
  position,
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

const STORED = {
  version: 1,
  features: {
    player_settings: {
      stream_auto_play_mode: { type: "string", value: "MANUAL" },
      a_setting_from_a_newer_tv: { type: "int", value: 7 },
      stream_ranking_rules: { type: "string", value: JSON.stringify({ maxPerSource: 2 }) },
    },
  },
};

// #1048: what the TV's HiddenTitlesStore syncs — one `title:<kind>:<id>` key per
// hidden title. The damaged key is skipped, not shown; the two that parse are
// newest first.
const HIDDEN_TITLES = {
  ...STORED,
  features: {
    ...STORED.features,
    hidden_titles: {
      "title:movie:tt0111161": {
        type: "string",
        value: JSON.stringify({
          ids: ["tt0111161"],
          type: "movie",
          name: "The Shawshank Redemption",
          hiddenAt: Date.UTC(2026, 10, 20, 12),
        }),
      },
      "title:show:tt2560140": {
        type: "string",
        value: JSON.stringify({
          ids: ["tt2560140"],
          type: "show",
          name: "Abbott Elementary",
          poster: "https://example.test/abbott.jpg",
          hiddenAt: Date.UTC(2026, 9, 1, 12),
        }),
      },
      "title:movie:damaged": { type: "string", value: "{not json" },
    },
  },
};

async function renderForm(section: TvSettingSectionId = "playback") {
  // The AI assistant's "set up a provider" note links to Settings.
  const result = render(
    <MemoryRouter>
      <TvSettingsForm section={section} />
    </MemoryRouter>
  );
  await waitFor(() => expect(screen.queryByText("Loading TV settings…")).not.toBeInTheDocument());
  return result;
}

describe("TvSettingsForm", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTvSettings.mockResolvedValue({ settings: STORED, version: 5, updatedAt: null });
    saveTvSettings.mockImplementation(async (_id, settings) => ({ settings, version: 6, updatedAt: null }));
    getTvAddons.mockResolvedValue({ addons: [], updatedAt: null });
    getHomeLayout.mockResolvedValue({ rows: [], version: 0, updatedAt: null });
    getDevices.mockResolvedValue({ devices: [] });
    getAiConfig.mockResolvedValue({ configured: false, config: null, lastGeneratedAt: null });
  });

  it("shows the stored values", async () => {
    await renderForm();
    expect(screen.getByLabelText("When you pick a title")).toHaveValue("MANUAL");
  });

  it("edits the profile it is handed instead of the open one (Ask a helper)", async () => {
    const helped = { id: "22222222-2222-4222-8222-222222222222", name: "Mum" };
    render(<TvSettingsForm section="playback" profile={helped} />);
    await waitFor(() => expect(screen.queryByText("Loading TV settings…")).not.toBeInTheDocument());
    expect(getTvSettings).toHaveBeenCalledWith(helped.id);
    expect(getTvSettings).not.toHaveBeenCalledWith(PROFILE.id);
    expect(screen.getByText(/These follow Mum to every TV/)).toBeInTheDocument();

    await userEvent.selectOptions(screen.getByLabelText("When you pick a title"), "BEST_MATCH");
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
    expect(saveTvSettings).toHaveBeenCalledWith(helped.id, expect.anything(), 5);
  });

  it("saves the edited keys and carries everything else through", async () => {
    await renderForm();
    await userEvent.selectOptions(screen.getByLabelText("When you pick a title"), "BEST_MATCH");
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));

    expect(saveTvSettings).toHaveBeenCalledTimes(1);
    const [profileId, settings, version] = saveTvSettings.mock.calls[0]!;
    expect(profileId).toBe(PROFILE.id);
    expect(version).toBe(5);
    const player = settings.features?.player_settings as Record<string, { value: unknown }>;
    expect(player.stream_auto_play_mode?.value).toBe("BEST_MATCH");
    expect(player.a_setting_from_a_newer_tv).toEqual({ type: "int", value: 7 });
    expect(player.stream_ranking_rules).toEqual(STORED.features.player_settings.stream_ranking_rules);
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
  });

  it("edits the ranking rules on the Streams page, keeping fields it doesn't show", async () => {
    await renderForm("streams");
    await userEvent.click(screen.getByRole("switch", { name: "Prefer HDR" }));
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
    const player = saveTvSettings.mock.calls[0]![1].features?.player_settings as Record<string, { value: unknown }>;
    const rules = JSON.parse(player.stream_ranking_rules?.value as string) as Record<string, unknown>;
    expect(rules.preferHdr).toBe(false);
    expect(rules.maxPerSource).toBe(2);
  });

  // #1022: the form stays usable while a save is out, so what is done then
  // has to outlive the save's answer.
  it("keeps edits made while a save is in flight, half-typed words included", async () => {
    let finish: () => void = () => {};
    saveTvSettings.mockImplementation(
      (_id, settings) => new Promise((resolve) => (finish = () => resolve({ settings, version: 6, updatedAt: null })))
    );
    await renderForm("streams");
    await userEvent.click(screen.getByRole("switch", { name: "Prefer HDR" }));
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));

    // One word added (the comma adds it), and the next one still being typed.
    await userEvent.type(screen.getByLabelText("Words to prefer"), "remux,dol");
    await act(async () => finish());

    await waitFor(() => expect(screen.getByRole("button", { name: /Save settings/ })).toBeEnabled());
    expect(screen.getByRole("switch", { name: "Prefer HDR" })).not.toBeChecked();
    expect(screen.getByRole("button", { name: "Remove remux from Words to prefer" })).toBeInTheDocument();
    expect(screen.getByLabelText("Words to prefer")).toHaveValue("dol");
    // The word added meanwhile isn't saved yet, so neither is the form.
    expect(screen.queryByText(/Saved\./)).not.toBeInTheDocument();

    saveTvSettings.mockImplementation(async (_id, settings) => ({ settings, version: 7, updatedAt: null }));
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
    const player = saveTvSettings.mock.calls[1]![1].features?.player_settings as Record<string, { value: unknown }>;
    expect(JSON.parse(player.stream_ranking_rules?.value as string)).toMatchObject({ preferHdr: false, maxPerSource: 2 });
    expect(player.stream_ranking_rules?.value).toContain("remux");
    expect(saveTvSettings.mock.calls[1]![2]).toBe(6);
  });

  it("changes the theme, and shows pure-black surfaces only with AMOLED on", async () => {
    await renderForm("appearance");
    expect(screen.getByLabelText("Theme")).toHaveValue("FETCH");
    expect(screen.queryByRole("switch", { name: /Pure black surfaces/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("group", { name: "Custom colours" })).not.toBeInTheDocument();

    await userEvent.selectOptions(screen.getByLabelText("Theme"), "CUSTOM");
    expect(screen.getByRole("group", { name: "Custom colours" })).toBeInTheDocument();
    await userEvent.selectOptions(screen.getByLabelText("App font"), "INTER");
    await userEvent.click(screen.getByRole("switch", { name: /AMOLED mode/ }));
    await userEvent.click(screen.getByRole("switch", { name: /Pure black surfaces/ }));
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));

    const theme = saveTvSettings.mock.calls[0]![1].features?.theme_settings as Record<string, { value: unknown }>;
    expect(theme.selected_theme).toEqual({ type: "string", value: "CUSTOM" });
    expect(theme.selected_font).toEqual({ type: "string", value: "INTER" });
    expect(theme.amoled_mode).toEqual({ type: "boolean", value: true });
    expect(theme.amoled_surfaces_mode).toEqual({ type: "boolean", value: true });
  });

  it("previews Home on the Layout page as the fields change, with the profile's rows (#1289)", async () => {
    getHomeLayout.mockResolvedValue({
      rows: [
        {
          key: "addon:a:movie:top",
          title: "Trending films",
          defaultTitle: "Trending films",
          hidden: false,
          source: "addon",
          addonName: "Addon",
          type: "movie",
          available: true,
        },
      ],
      version: 1,
      updatedAt: null,
    });
    await renderForm("layout");
    expect(await screen.findByText("Trending films")).toBeInTheDocument();
    expect(screen.getByTestId("home-preview-hero")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("switch", { name: /Show the hero/ }));
    expect(screen.queryByTestId("home-preview-hero")).not.toBeInTheDocument();

    const cardWidth = () => screen.getAllByTestId("home-preview-card").at(-1)!.style.width;
    const before = cardWidth();
    await userEvent.selectOptions(screen.getByLabelText("Card size"), "104");
    expect(cardWidth()).not.toBe(before);
    expect(saveTvSettings).not.toHaveBeenCalled();
  });

  it("previews the theme and AMOLED as they change, before saving (#1288)", async () => {
    await renderForm("appearance");
    const play = () => screen.getByTestId("appearance-preview-play");
    expect(play().style.background).toBe("rgb(220, 43, 51)");
    await userEvent.selectOptions(screen.getByLabelText("Theme"), "AMBER");
    expect(play().style.background).toBe("rgb(245, 165, 36)");
    await userEvent.click(screen.getByRole("switch", { name: /AMOLED mode/ }));
    expect(screen.getByTestId("appearance-preview").style.background).toBe("rgb(0, 0, 0)");
    expect(saveTvSettings).not.toHaveBeenCalled();
  });

  it("hides Advanced-mode settings until asked, and opens with them when the TV is in Advanced mode", async () => {
    await renderForm("subtitles");
    expect(screen.queryByRole("switch", { name: /Strip SDH/ })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("switch", { name: /Show advanced settings/ }));
    expect(screen.getByRole("switch", { name: /Strip SDH/ })).toBeInTheDocument();
  });

  it("shows advanced settings from the start for a TV in Advanced mode", async () => {
    getTvSettings.mockResolvedValue({
      settings: { version: 1, features: { experience_settings: { mode: { type: "string", value: "ADVANCED" } } } },
      version: 2,
      updatedAt: null,
    });
    await renderForm("subtitles");
    expect(screen.getByRole("switch", { name: /Strip SDH/ })).toBeInTheDocument();
  });

  it("shows advanced settings for a TV with no mode stored that has set up Home, which reads as Advanced", async () => {
    getTvSettings.mockResolvedValue({
      settings: { version: 1, features: { layout_settings: { has_chosen_layout: { type: "boolean", value: true } } } },
      version: 2,
      updatedAt: null,
    });
    await renderForm("subtitles");
    expect(screen.getByRole("switch", { name: /Strip SDH/ })).toBeInTheDocument();
  });

  it("saves the seek steps as ints and the auto-skip segments as a set", async () => {
    await renderForm();
    await userEvent.selectOptions(screen.getByLabelText(/^Skip forward/), "60");
    await userEvent.click(screen.getByRole("checkbox", { name: "Recap" }));
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
    const player = saveTvSettings.mock.calls[0]![1].features?.player_settings as Record<string, { value: unknown }>;
    expect(player.seek_forward_seconds).toEqual({ type: "int", value: 60 });
    expect(player.auto_skip_segment_types).toEqual({ type: "string_set", value: ["recap"] });
  });

  it("starts from the TV's defaults when nothing has synced", async () => {
    getTvSettings.mockResolvedValue({ settings: {}, version: 0, updatedAt: null });
    await renderForm();
    expect(screen.getByText(/Nothing has been synced from a TV yet/)).toBeInTheDocument();
    expect(screen.getByLabelText("When you pick a title")).toHaveValue("BEST_MATCH");
  });

  it("lets a number be typed digit by digit and applies it on blur", async () => {
    await renderForm("subtitles");
    const size = screen.getByLabelText("Size (%)");
    await userEvent.clear(size);
    await userEvent.type(size, "120");
    expect(size).toHaveValue(120);
    await userEvent.tab();
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
    const player = saveTvSettings.mock.calls[0]![1].features?.player_settings as Record<string, { value: unknown }>;
    expect(player.subtitle_size).toEqual({ type: "int", value: 120 });
  });

  it("updates the subtitle sample as size, text colour and bold change, before saving (#1290)", async () => {
    await renderForm("subtitles");
    const sample = screen.getByTestId("subtitle-sample");
    expect(sample.style.fontSize).toBe("12px");

    const size = screen.getByLabelText("Size (%)");
    await userEvent.clear(size);
    await userEvent.type(size, "150");
    await userEvent.tab();
    expect(screen.getByTestId("subtitle-sample").style.fontSize).toBe("18px");

    fireEvent.change(screen.getByLabelText("Text colour"), { target: { value: "#ffff00" } });
    expect(screen.getByTestId("subtitle-sample").style.color).toBe("rgb(255, 255, 0)");

    await userEvent.click(screen.getByRole("switch", { name: /^Bold/ }));
    expect(screen.getByTestId("subtitle-sample").style.fontWeight).toBe("700");
    expect(saveTvSettings).not.toHaveBeenCalled();
  });

  it("takes a file-size limit below 1 GB, and empty as no limit", async () => {
    await renderForm("streams");
    const limit = screen.getByLabelText("Largest file (GB)");
    await userEvent.type(limit, "0.5");
    expect(limit).toHaveValue(0.5);
    await userEvent.tab();
    await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
    const rules = (saveTvSettings.mock.calls[0]![1].features?.player_settings as Record<string, { value: string }>)
      .stream_ranking_rules!;
    expect(JSON.parse(rules.value).maxSizeGb).toBe(0.5);
  });

  describe("addons auto-play may pick from (#1284)", () => {
    const withAddons = (selected?: string[]) => ({
      ...STORED,
      features: {
        ...STORED.features,
        player_settings: {
          ...STORED.features.player_settings,
          stream_auto_play_mode: { type: "string", value: "BEST_MATCH" },
          ...(selected ? { stream_auto_play_selected_addons: { type: "string_set", value: selected } } : {}),
        },
      },
    });

    beforeEach(() => {
      getTvAddons.mockResolvedValue({
        addons: [tvAddon("a2", "Torrentio", true, 1), tvAddon("a1", "Comet", true, 0), tvAddon("a3", "Switched off", false, 2)],
        updatedAt: null,
      });
    });

    const player = (call = 0) => saveTvSettings.mock.calls[call]![1].features?.player_settings as Record<string, unknown>;

    it("lists the profile's enabled addons by name, and is hidden with auto-play off", async () => {
      await renderForm();
      expect(screen.queryByRole("group", { name: "Only auto-play from" })).not.toBeInTheDocument();
      await userEvent.selectOptions(screen.getByLabelText("When you pick a title"), "FIRST_STREAM");
      const group = await screen.findByRole("group", { name: "Only auto-play from" });
      expect(getTvAddons).toHaveBeenCalledWith(PROFILE.id);
      await waitFor(() => expect(screen.getAllByRole("checkbox", { name: /Comet|Torrentio/ })).toHaveLength(2));
      expect(group).toHaveTextContent(/Comet.*Torrentio/);
      expect(screen.queryByRole("checkbox", { name: "Switched off" })).not.toBeInTheDocument();
    });

    it("writes the ticked names as a string set", async () => {
      getTvSettings.mockResolvedValue({ settings: withAddons(), version: 5, updatedAt: null });
      await renderForm();
      await userEvent.click(await screen.findByRole("checkbox", { name: "Torrentio" }));
      await userEvent.click(screen.getByRole("checkbox", { name: "Comet" }));
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      expect(player().stream_auto_play_selected_addons).toEqual({ type: "string_set", value: ["Comet", "Torrentio"] });
    });

    it("removes the key when nothing is ticked, back to every addon", async () => {
      getTvSettings.mockResolvedValue({ settings: withAddons(["Comet"]), version: 5, updatedAt: null });
      await renderForm();
      const comet = await screen.findByRole("checkbox", { name: "Comet" });
      expect(comet).toBeChecked();
      await userEvent.click(comet);
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      expect(player()).not.toHaveProperty("stream_auto_play_selected_addons");
    });

    it("keeps a ticked addon that is no longer installed, so it can be unticked", async () => {
      getTvSettings.mockResolvedValue({ settings: withAddons(["Comet", "Gone"]), version: 5, updatedAt: null });
      await renderForm();
      const gone = await screen.findByRole("checkbox", { name: "Gone (not installed)" });
      expect(gone).toBeChecked();
      await userEvent.click(gone);
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      expect(player().stream_auto_play_selected_addons).toEqual({ type: "string_set", value: ["Comet"] });
    });
  });

  describe("Not interested titles (#1048)", () => {
    beforeEach(() => {
      getTvSettings.mockResolvedValue({ settings: HIDDEN_TITLES, version: 5, updatedAt: null });
    });

    it("lists them under Content, newest first, with their type, date and poster — a damaged entry is skipped", async () => {
      const { container } = await renderForm("content");
      const restores = await screen.findAllByRole("button", { name: /^Restore / });
      expect(restores.map((button) => button.getAttribute("aria-label"))).toEqual([
        "Restore The Shawshank Redemption",
        "Restore Abbott Elementary",
      ]);
      expect(container.querySelector('img[src="https://example.test/abbott.jpg"]')).not.toBeNull();
      expect(container.querySelectorAll("img").length).toBe(1);
      expect(screen.getByText("movie · hidden 11/20/2026")).toBeInTheDocument();
      expect(screen.getByText("show · hidden 10/1/2026")).toBeInTheDocument();
    });

    it("restores one: the entry leaves the draft at once, and after Save the stored document no longer has its key", async () => {
      await renderForm("content");
      await userEvent.click(screen.getByRole("button", { name: "Restore The Shawshank Redemption" }));
      expect(screen.queryByRole("button", { name: "Restore The Shawshank Redemption" })).not.toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Restore Abbott Elementary" })).toBeInTheDocument();
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      const hidden = saveTvSettings.mock.calls[0]![1].features?.hidden_titles as Record<string, unknown>;
      expect(hidden["title:movie:tt0111161"]).toBeUndefined();
      expect(hidden["title:show:tt2560140"]).toBeDefined();

      // Restoring the last one leaves the empty state.
      await userEvent.click(screen.getByRole("button", { name: "Restore Abbott Elementary" }));
      expect(screen.getByText("Nothing is marked Not interested on the TV.")).toBeInTheDocument();
    });

    it("shows the empty state when the profile has none", async () => {
      getTvSettings.mockResolvedValue({ settings: STORED, version: 5, updatedAt: null });
      await renderForm("content");
      expect(screen.getByText("Nothing is marked Not interested on the TV.")).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: /^Restore / })).not.toBeInTheDocument();
    });
  });

  it("tags settings only one app applies, and leaves the rest untagged (#1043)", async () => {
    await renderForm();
    expect(screen.getByLabelText("Skip forward TV only")).toBeInTheDocument();
    expect(screen.getByLabelText("When you pick a title")).toBeInTheDocument();
  });

  describe("whether each device has the saved settings (#1028)", () => {
    const SAVED_AT = "2026-12-01T10:00:00.000Z";
    const device = (over: Partial<Device>): Device => ({
      id: "d1",
      name: "Living Room TV",
      createdAt: "2026-10-01T00:00:00Z",
      lastSeenAt: "2026-12-01T10:01:00Z",
      lastSyncAt: "2026-12-01T10:01:00Z",
      lastSyncOk: true,
      currentProfile: { id: PROFILE.id, name: PROFILE.name },
      profiles: [{ id: PROFILE.id, name: PROFILE.name, slot: 1 }],
      ...over,
    });

    beforeEach(() => {
      getTvSettings.mockResolvedValue({ settings: STORED, version: 5, updatedAt: SAVED_AT });
    });

    it("shows Applied on a device open on this profile that synced after the save", async () => {
      getDevices.mockResolvedValue({ devices: [device({})] });
      await renderForm();
      expect(await screen.findByText(/Applied on Living Room TV/)).toBeInTheDocument();
    });

    it("waits again after a newer save, until a poll brings a newer sync", async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
        getDevices.mockResolvedValue({ devices: [device({})] });
        saveTvSettings.mockImplementation(async (_id, settings) => ({ settings, version: 6, updatedAt: "2026-12-01T10:05:00.000Z" }));
        await renderForm();
        expect(await screen.findByText(/Applied on Living Room TV/)).toBeInTheDocument();

        await user.selectOptions(screen.getByLabelText("When you pick a title"), "BEST_MATCH");
        await user.click(screen.getByRole("button", { name: /Save settings/ }));
        expect(
          await screen.findByText(/Waiting on Living Room TV: picks this up within a minute while this profile is open on it/)
        ).toBeInTheDocument();

        getDevices.mockResolvedValue({ devices: [device({ lastSyncAt: "2026-12-01T10:05:30Z" })] });
        await act(async () => {
          await vi.advanceTimersByTimeAsync(APPLY_POLL_MS);
        });
        expect(await screen.findByText(/Applied on Living Room TV/)).toBeInTheDocument();
      } finally {
        vi.useRealTimers();
      }
    });

    it("says when another profile is open, and when the last sync failed", async () => {
      getDevices.mockResolvedValue({
        devices: [
          device({ id: "d1", name: "Bedroom", currentProfile: { id: "p2", name: "Kids" } }),
          device({ id: "d2", name: "Den", lastSyncOk: false, lastSyncError: "Timed out" }),
          // A device without this profile isn't listed.
          device({ id: "d3", name: "Office", currentProfile: { id: "p2", name: "Kids" }, profiles: [] }),
        ],
      });
      await renderForm();
      expect(await screen.findByText(/Waiting on Bedroom: picks this up next time this profile is opened on it/)).toBeInTheDocument();
      expect(screen.getByText(/Last sync failed on Den.*Timed out/)).toBeInTheDocument();
      expect(screen.queryByText(/Office/)).not.toBeInTheDocument();
    });

    it("shows no device rows without paired devices, or before anything was saved", async () => {
      await renderForm();
      await waitFor(() => expect(getDevices).toHaveBeenCalled());
      expect(screen.queryByRole("list", { name: "On your devices" })).not.toBeInTheDocument();

      getTvSettings.mockResolvedValue({ settings: STORED, version: 0, updatedAt: null });
      getDevices.mockClear();
      cleanup();
      await renderForm();
      expect(getDevices).not.toHaveBeenCalled();
      expect(screen.queryByRole("list", { name: "On your devices" })).not.toBeInTheDocument();
    });
  });

  describe("reset to default (#1047)", () => {
    it("marks a changed field and puts its default back", async () => {
      await renderForm("appearance");
      expect(screen.queryByRole("button", { name: "Reset App font to default" })).not.toBeInTheDocument();
      await userEvent.selectOptions(screen.getByLabelText("App font"), "INTER");
      expect(screen.getByText(/Changed from the TV.s default/)).toBeInTheDocument();
      await userEvent.click(screen.getByRole("button", { name: "Reset App font to default" }));
      expect(screen.getByLabelText("App font")).not.toHaveValue("INTER");
      expect(screen.queryByRole("button", { name: "Reset App font to default" })).not.toBeInTheDocument();
    });

    it("keeps linked keys in step when a field is reset", async () => {
      await renderForm("layout");
      await userEvent.selectOptions(screen.getByLabelText("Card size"), "140");
      await userEvent.click(screen.getByRole("button", { name: "Reset Card size to default" }));
      expect(screen.getByLabelText("Card size")).toHaveValue("126");
      await userEvent.click(screen.getByRole("switch", { name: /Titles under posters/ }));
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      const layout = saveTvSettings.mock.calls[0]![1].features?.layout_settings as Record<string, { value: unknown }>;
      expect(layout.poster_card_width_dp).toEqual({ type: "int", value: 126 });
      expect(layout.poster_card_height_dp).toEqual({ type: "int", value: 189 });
    });

    it("resets a whole page after confirming, leaves other pages alone, and saves nothing by itself", async () => {
      getTvSettings.mockResolvedValue({
        settings: { ...STORED, features: { ...STORED.features, theme_settings: { selected_font: { type: "string", value: "INTER" } } } },
        version: 5,
        updatedAt: null,
      });
      await renderForm("playback");
      expect(screen.getByLabelText("When you pick a title")).toHaveValue("MANUAL");
      await userEvent.click(screen.getByRole("button", { name: /Reset this page to defaults/ }));
      const dialog = screen.getByRole("alertdialog", { name: "Reset this page to defaults?" });
      await userEvent.click(within(dialog).getByRole("button", { name: /Reset to defaults/ }));
      expect(screen.getByLabelText("When you pick a title")).toHaveValue("BEST_MATCH");
      expect(screen.getByRole("button", { name: /Reset this page to defaults/ })).toBeDisabled();
      expect(saveTvSettings).not.toHaveBeenCalled();

      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      const saved = saveTvSettings.mock.calls[0]![1].features as Record<string, Record<string, { value: unknown }>>;
      expect(saved.player_settings?.stream_auto_play_mode?.value).toBe("BEST_MATCH");
      expect(saved.player_settings?.a_setting_from_a_newer_tv).toEqual({ type: "int", value: 7 });
      expect(saved.theme_settings?.selected_font).toEqual({ type: "string", value: "INTER" });
    });
  });

  describe("when the TV saved in between", () => {
    const withPlayer = (player: Record<string, unknown>) => ({
      ...STORED,
      features: { ...STORED.features, player_settings: { ...STORED.features.player_settings, ...player } },
    });

    beforeEach(() => {
      saveTvSettings.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    });

    it("puts the edited keys back onto the TV's document and saves again", async () => {
      await renderForm();
      // The TV pushed its episode queue and a key of its own.
      getTvSettings.mockResolvedValue({
        settings: { ...withPlayer({ a_setting_from_a_newer_tv: { type: "int", value: 9 } }), episode_queue: [1] },
        version: 7,
        updatedAt: null,
      });

      await userEvent.selectOptions(screen.getByLabelText("When you pick a title"), "BEST_MATCH");
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));

      await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(2));
      const [, settings, version] = saveTvSettings.mock.calls[1]!;
      expect(version).toBe(7);
      expect(settings.episode_queue).toEqual([1]);
      const player = settings.features?.player_settings as Record<string, { value: unknown }>;
      expect(player.stream_auto_play_mode?.value).toBe("BEST_MATCH");
      expect(player.a_setting_from_a_newer_tv?.value).toBe(9);
      expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
    });

    it("asks about a key changed on both sides, without losing the edit", async () => {
      await renderForm();
      getTvSettings.mockResolvedValue({
        settings: withPlayer({ stream_auto_play_mode: { type: "string", value: "FIRST_STREAM" } }),
        version: 7,
        updatedAt: null,
      });

      await userEvent.selectOptions(screen.getByLabelText("When you pick a title"), "BEST_MATCH");
      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));

      const alert = await screen.findByRole("alert");
      expect(alert).toHaveTextContent("When you pick a title");
      expect(screen.getByLabelText("When you pick a title")).toHaveValue("BEST_MATCH");
      expect(saveTvSettings).toHaveBeenCalledTimes(1);

      await userEvent.click(screen.getByRole("button", { name: "Keep mine" }));
      await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(2));
      const [, settings, version] = saveTvSettings.mock.calls[1]!;
      expect(version).toBe(7);
      expect((settings.features?.player_settings as Record<string, { value: unknown }>).stream_auto_play_mode?.value).toBe(
        "BEST_MATCH"
      );
    });
  });

  describe("asking AI for display settings (#1648)", () => {
    beforeEach(() => {
      getAiConfig.mockResolvedValue({ configured: true, config: null, lastGeneratedAt: null });
    });

    it("applies the suggestion as an unsaved edit, which Save keeps", async () => {
      suggestTvSettings.mockResolvedValue({
        summary: "Bigger cards.",
        changes: [{ id: "layout_settings.poster_card_width_dp", value: 140 }],
      });
      await renderForm("layout");
      await userEvent.type(await screen.findByLabelText(/Describe how the TV should look/), "bigger cards");
      await userEvent.click(screen.getByRole("button", { name: "Suggest" }));

      expect(await screen.findByText(/Bigger cards\. Changed: Card size\./)).toBeInTheDocument();
      expect(screen.getByLabelText("Card size")).toHaveValue("140");
      const [profileId, instruction, values] = suggestTvSettings.mock.calls[0]!;
      expect(profileId).toBe(PROFILE.id);
      expect(instruction).toBe("bigger cards");
      expect(values["layout_settings.poster_card_width_dp"]).toBe(126);
      expect(values).not.toHaveProperty("player_settings.stream_auto_play_mode");
      expect(saveTvSettings).not.toHaveBeenCalled();

      await userEvent.click(screen.getByRole("button", { name: /Save settings/ }));
      await waitFor(() => expect(saveTvSettings).toHaveBeenCalled());
      const saved = saveTvSettings.mock.calls[0]![1] as typeof STORED & { features: Record<string, Record<string, { value: unknown }>> };
      expect(saved.features.layout_settings!.poster_card_width_dp!.value).toBe(140);
      // Everything else is carried through as it was.
      expect(saved.features.player_settings!.a_setting_from_a_newer_tv!.value).toBe(7);
    });

    it("undoes the suggestion while its settings still hold what it set", async () => {
      suggestTvSettings.mockResolvedValue({
        summary: "Bigger cards.",
        changes: [{ id: "layout_settings.poster_card_width_dp", value: 140 }],
      });
      await renderForm("layout");
      await userEvent.type(await screen.findByLabelText(/Describe how the TV should look/), "bigger cards");
      await userEvent.click(screen.getByRole("button", { name: "Suggest" }));
      await userEvent.click(await screen.findByRole("button", { name: /Undo suggestion/ }));
      expect(screen.getByLabelText("Card size")).toHaveValue("126");

      await userEvent.click(screen.getByRole("button", { name: "Suggest" }));
      await screen.findByRole("button", { name: /Undo suggestion/ });
      // Changed by hand since: Undo would throw that away too, so it goes.
      await userEvent.selectOptions(screen.getByLabelText("Card size"), "104");
      expect(screen.queryByRole("button", { name: /Undo suggestion/ })).not.toBeInTheDocument();
    });

    it("isn't offered on Ask a helper's page, whose AI calls the server refuses", async () => {
      render(
        <MemoryRouter>
          <TvSettingsForm section="layout" profile={{ id: PROFILE.id, name: "Sam" }} />
        </MemoryRouter>
      );
      await waitFor(() => expect(screen.queryByText("Loading TV settings…")).not.toBeInTheDocument());
      expect(screen.getByLabelText("Card size")).toBeInTheDocument();
      expect(screen.queryByLabelText(/Describe how the TV should look/)).not.toBeInTheDocument();
    });

    it("isn't offered on the playback page, and says where to set a provider up", async () => {
      await renderForm("playback");
      expect(screen.queryByLabelText(/Describe how the TV should look/)).not.toBeInTheDocument();
      cleanup();
      getAiConfig.mockResolvedValue({ configured: false, config: null, lastGeneratedAt: null });
      await renderForm("appearance");
      expect(await screen.findByRole("link", { name: /AI recommendations/ })).toBeInTheDocument();
    });
  });
});
