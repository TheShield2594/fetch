import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MdbListRatingsSettings } from "./MdbListRatingsSettings";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getTvSettings: vi.fn(),
      saveTvSettings: vi.fn(),
      getMdbListKeyStatus: vi.fn(),
      setMdbListKey: vi.fn(),
      removeMdbListKey: vi.fn(),
    },
  };
});

const { api, ApiError } = await import("../../api");
const getTvSettings = vi.mocked(api.getTvSettings);
const saveTvSettings = vi.mocked(api.saveTvSettings);

// What a TV synced: ratings on, Trakt hidden, and a setting this form doesn't edit.
const STORED = {
  version: 1,
  features: {
    mdblist_settings: {
      mdblist_enabled: { type: "boolean", value: true },
      mdblist_show_trakt: { type: "boolean", value: false },
      mdblist_show_on_hero: { type: "boolean", value: true },
    },
  },
};

async function renderSettings() {
  render(<MdbListRatingsSettings />);
  await waitFor(() => expect(screen.queryByText("Loading rating settings…")).not.toBeInTheDocument());
  await waitFor(() => expect(screen.queryByText("Checking the MDBList key…")).not.toBeInTheDocument());
}

describe("MdbListRatingsSettings", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTvSettings.mockResolvedValue({ settings: STORED, version: 4, updatedAt: null });
    saveTvSettings.mockImplementation(async (_id, settings) => ({ settings, version: 5, updatedAt: null }));
    vi.mocked(api.getMdbListKeyStatus).mockResolvedValue({ hasKey: false, signedIn: false });
  });

  it("shows the TV's choices: ratings on, Trakt hidden", async () => {
    await renderSettings();

    expect(screen.getByRole("switch", { name: "Show MDBList ratings on detail pages" })).toBeChecked();
    expect(screen.getByRole("switch", { name: "Trakt" })).not.toBeChecked();
    expect(screen.getByRole("switch", { name: "IMDb" })).toBeChecked();
  });

  it("saves a new order into the TV's keys, keeping the settings it doesn't edit", async () => {
    await renderSettings();

    await userEvent.click(screen.getByRole("button", { name: "Move Trakt up" }));
    await userEvent.click(screen.getByRole("button", { name: /save rating settings/i }));

    await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(1));
    const [profileId, document, version] = saveTvSettings.mock.calls[0]!;
    expect(profileId).toBe(PROFILE.id);
    expect(version).toBe(4);
    const feature = document.features?.mdblist_settings;
    expect(feature?.mdblist_rating_order).toEqual({
      type: "string",
      value: "trakt,imdb,tmdb,tomatoes,audience,letterboxd,metacritic,mal",
    });
    expect(feature?.mdblist_show_on_hero).toEqual({ type: "boolean", value: true });
    expect(await screen.findByText(/The TV picks this up/)).toBeInTheDocument();
  });

  describe("when the TV saved first (412)", () => {
    const withMdbList = (keys: Record<string, unknown>) => ({
      ...STORED,
      features: { mdblist_settings: { ...STORED.features.mdblist_settings, ...keys } },
    });

    beforeEach(() => {
      saveTvSettings.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    });

    it("puts the edit back onto the TV's document and saves again, keeping the TV's keys", async () => {
      await renderSettings();
      // The TV pushed its episode queue and hid MyAnimeList.
      getTvSettings.mockResolvedValue({
        settings: { ...withMdbList({ mdblist_show_mal: { type: "boolean", value: false } }), episode_queue: [1] },
        version: 7,
        updatedAt: null,
      });

      await userEvent.click(screen.getByRole("switch", { name: "IMDb" }));
      await userEvent.click(screen.getByRole("button", { name: /save rating settings/i }));

      await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(2));
      const [, document, version] = saveTvSettings.mock.calls[1]!;
      expect(version).toBe(7);
      expect(document.episode_queue).toEqual([1]);
      const feature = document.features?.mdblist_settings as Record<string, { value: unknown }>;
      expect(feature.mdblist_show_imdb?.value).toBe(false);
      expect(feature.mdblist_show_mal?.value).toBe(false);
      expect(await screen.findByText(/The TV picks this up/)).toBeInTheDocument();
    });

    it("asks about the order when both sides reordered, then keeps mine", async () => {
      await renderSettings();
      // The TV put MyAnimeList first meanwhile.
      getTvSettings.mockResolvedValue({
        settings: withMdbList({
          mdblist_rating_order: { type: "string", value: "mal,imdb,trakt,tmdb,tomatoes,audience,letterboxd,metacritic" },
        }),
        version: 7,
        updatedAt: null,
      });

      await userEvent.click(screen.getByRole("button", { name: "Move Trakt up" }));
      await userEvent.click(screen.getByRole("button", { name: /save rating settings/i }));

      const alert = await screen.findByRole("alert");
      expect(alert).toHaveTextContent("The order of the ratings");
      expect(saveTvSettings).toHaveBeenCalledTimes(1);

      await userEvent.click(screen.getByRole("button", { name: "Keep mine" }));
      await waitFor(() => expect(saveTvSettings).toHaveBeenCalledTimes(2));
      const [, document, version] = saveTvSettings.mock.calls[1]!;
      expect(version).toBe(7);
      expect((document.features?.mdblist_settings as Record<string, { value: unknown }>).mdblist_rating_order?.value).toBe(
        "trakt,imdb,tmdb,tomatoes,audience,letterboxd,metacritic,mal"
      );
    });
  });

  it("says when the profile's MDBList sign-in stands in for a key", async () => {
    vi.mocked(api.getMdbListKeyStatus).mockResolvedValue({ hasKey: false, signedIn: true });
    await renderSettings();

    expect(screen.getByText("Using your MDBList sign-in")).toBeInTheDocument();
  });

  it("asks for no key where the server has MDBList sign-in set up", async () => {
    vi.mocked(api.getMdbListKeyStatus).mockResolvedValue({ hasKey: false, signedIn: true, signInAvailable: true });
    await renderSettings();

    expect(screen.queryByLabelText("MDBList API key")).not.toBeInTheDocument();
    expect(screen.getByText("Using your MDBList sign-in")).toBeInTheDocument();
    // What the ratings look like is still this profile's to choose.
    expect(screen.getByRole("switch", { name: "Show MDBList ratings on detail pages" })).toBeInTheDocument();
  });

  it("points a profile that hasn't signed in at the sign-in, not at a key", async () => {
    vi.mocked(api.getMdbListKeyStatus).mockResolvedValue({ hasKey: false, signedIn: false, signInAvailable: true });
    await renderSettings();

    expect(screen.queryByLabelText("MDBList API key")).not.toBeInTheDocument();
    expect(screen.getByText(/Sign in to MDBList under Where history comes from to show/)).toBeInTheDocument();
  });

  it("still lets a key saved earlier be removed", async () => {
    vi.mocked(api.getMdbListKeyStatus).mockResolvedValue({ hasKey: true, signedIn: true, signInAvailable: true });
    await renderSettings();

    expect(screen.getByRole("button", { name: /remove key/i })).toBeInTheDocument();
  });

  it("saves a pasted key, and shows MDBList's refusal of a bad one", async () => {
    vi.mocked(api.setMdbListKey)
      .mockRejectedValueOnce(new ApiError("MDBList didn't accept that API key", 400))
      .mockResolvedValueOnce({ hasKey: true, signedIn: false });
    await renderSettings();

    await userEvent.type(screen.getByLabelText("MDBList API key"), "wrong");
    await userEvent.click(screen.getByRole("button", { name: "Save API key" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("MDBList didn't accept that API key");

    await userEvent.clear(screen.getByLabelText("MDBList API key"));
    await userEvent.type(screen.getByLabelText("MDBList API key"), " right-key ");
    await userEvent.click(screen.getByRole("button", { name: "Save API key" }));

    expect(await screen.findByText("API key saved")).toBeInTheDocument();
    expect(api.setMdbListKey).toHaveBeenLastCalledWith("right-key");
    expect(screen.getByRole("button", { name: /remove key/i })).toBeInTheDocument();
  });
});
