import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AddonSettings } from "./AddonSettings";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const KEY = "a".repeat(64);

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getAddonConfig: vi.fn(),
      getAiConfig: vi.fn(),
      getProfiles: vi.fn(),
      updateAddonConfig: vi.fn(),
    },
  };
});

const { api, runtimeConfig } = await import("../../api");
const getAddonConfig = vi.mocked(api.getAddonConfig);

const config = (stremioProfileKey: string | null) => ({
  config: { enabledCatalogs: [] },
  availableCatalogs: [],
  availableLists: [],
  aiConfigured: false,
  stremioProfileKey,
});

const withCatalogs = (enabledCatalogs: string[]) => ({
  ...config(KEY),
  config: { enabledCatalogs },
  availableCatalogs: [
    { id: "trending", label: "Trending" },
    { id: "popular", label: "Popular" },
  ] as never,
});

beforeEach(() => {
  vi.spyOn(runtimeConfig, "getProfileId").mockReturnValue(PROFILE_ID);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, config: null, lastGeneratedAt: null });
  vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [{ id: PROFILE_ID, name: "Alex", hasPin: false }] } as never);
});

describe("AddonSettings", () => {
  it("shows the profile's signed install URL", async () => {
    getAddonConfig.mockResolvedValue(config(KEY));
    render(<AddonSettings />);
    expect(await screen.findByText(`${runtimeConfig.getAddonBase()}/u/${PROFILE_ID}/${KEY}/manifest.json`)).toBeInTheDocument();
  });

  it("falls back to the unsigned profile URL when the API has no key", async () => {
    getAddonConfig.mockResolvedValue(config(null));
    render(<AddonSettings />);
    expect(await screen.findByText(`${runtimeConfig.getAddonBase()}/p/${PROFILE_ID}/manifest.json`)).toBeInTheDocument();
  });

  it("offers only Retry after a failed load, so no save can wipe every catalog", async () => {
    getAddonConfig.mockRejectedValueOnce(new Error("Request timed out"));
    render(<AddonSettings />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Request timed out");
    expect(screen.queryByRole("checkbox")).not.toBeInTheDocument();

    getAddonConfig.mockResolvedValue({ ...withCatalogs(["trending"]) });
    await userEvent.click(screen.getByRole("button", { name: /retry/i }));

    expect(await screen.findByRole("checkbox", { name: "Trending" })).toBeChecked();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(api.updateAddonConfig).not.toHaveBeenCalled();
  });

  // #1167: a checkbox saves as it is ticked, like every switch in Settings.
  it("saves a catalog as it is ticked, with no Save button", async () => {
    vi.mocked(api.updateAddonConfig).mockReset().mockResolvedValue(undefined as never);
    getAddonConfig.mockResolvedValue(withCatalogs(["trending"]));
    render(<AddonSettings />);

    await userEvent.click(await screen.findByRole("checkbox", { name: "Popular" }));

    expect(api.updateAddonConfig).toHaveBeenCalledWith(["trending", "popular"]);
    expect(await screen.findByText("Saved")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /save/i })).not.toBeInTheDocument();
  });

  it("puts the box back and says so when the save is refused", async () => {
    vi.mocked(api.updateAddonConfig).mockReset().mockRejectedValue(new Error("Server unavailable"));
    getAddonConfig.mockResolvedValue(withCatalogs(["trending"]));
    render(<AddonSettings />);

    await userEvent.click(await screen.findByRole("checkbox", { name: "Trending" }));

    expect(await screen.findByText("Server unavailable")).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: "Trending" })).toBeChecked();
  });

  it("says when profile details didn't load, keeps the form, and retries just the profiles", async () => {
    getAddonConfig.mockResolvedValue(config(KEY));
    vi.mocked(api.getProfiles).mockRejectedValueOnce(new Error("Request timed out"));
    render(<AddonSettings />);

    expect(await screen.findByText(/couldn't load profile details/i)).toBeInTheDocument();
    expect(screen.getByText("Changes save automatically.")).toBeInTheDocument();

    vi.mocked(api.getProfiles).mockResolvedValue({
      profiles: [
        { id: PROFILE_ID, name: "Alex", hasPin: false },
        { id: "22222222-2222-4222-8222-222222222222", name: "Sam", hasPin: false },
      ],
    } as never);
    await userEvent.click(screen.getByRole("button", { name: /retry/i }));

    expect(await screen.findByText(/each profile has its own\./i)).toBeInTheDocument();
    expect(screen.queryByText(/couldn't load profile details/i)).not.toBeInTheDocument();
    expect(getAddonConfig).toHaveBeenCalledTimes(1);
  });
});
