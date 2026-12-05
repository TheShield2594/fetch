import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { TvSettingSectionId } from "@fetch/shared/tv-settings";
import { TvSettingsForm } from "./TvSettingsForm";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getTvSettings: vi.fn(), saveTvSettings: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getTvSettings = vi.mocked(api.getTvSettings);
const saveTvSettings = vi.mocked(api.saveTvSettings);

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
  const result = render(<TvSettingsForm section={section} />);
  await waitFor(() => expect(screen.queryByText("Loading TV settings…")).not.toBeInTheDocument());
  return result;
}

describe("TvSettingsForm", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTvSettings.mockResolvedValue({ settings: STORED, version: 5, updatedAt: null });
    saveTvSettings.mockImplementation(async (_id, settings) => ({ settings, version: 6, updatedAt: null }));
  });

  it("shows the stored values", async () => {
    await renderForm();
    expect(screen.getByLabelText("When you pick a title")).toHaveValue("MANUAL");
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

  it("saves the seek steps as ints and the auto-skip segments as a set", async () => {
    await renderForm();
    await userEvent.selectOptions(screen.getByLabelText("Skip forward"), "60");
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
});
