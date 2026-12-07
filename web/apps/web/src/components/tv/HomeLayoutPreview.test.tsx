import { render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import type { HomeRow } from "../../api";
import { HomeLayoutPreview } from "./HomeLayoutPreview";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getHomeLayout: vi.fn() } };
});

const { api } = await import("../../api");
const getHomeLayout = vi.mocked(api.getHomeLayout);

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const row = (over: Partial<HomeRow>): HomeRow => ({
  key: "addon:a:movie:x",
  title: "Row",
  defaultTitle: "Row",
  hidden: false,
  source: "addon",
  addonName: "Addon",
  type: "movie",
  available: true,
  ...over,
});

const layout = (entries: Record<string, unknown>): TvSettingsDocument => ({ version: 1, features: { layout_settings: entries } });
const bool = (value: boolean) => ({ type: "boolean", value });
const int = (value: number) => ({ type: "int", value });

const firstCardWidth = () => screen.getAllByTestId("home-preview-card")[0]!.style.width;

describe("HomeLayoutPreview", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getHomeLayout.mockResolvedValue({
      rows: [
        row({ key: "builtin:continue_watching", title: "Continue Watching", source: "builtin" }),
        row({ key: "addon:a:movie:1", title: "Hidden row", hidden: true }),
        row({ key: "addon:a:movie:2", title: "Trending films" }),
        row({ key: "list:l1", title: "Watchlist", source: "list" }),
        row({ key: "addon:a:series:3", title: "Top shows" }),
        row({ key: "addon:a:series:4", title: "Fourth row" }),
      ],
      version: 1,
      updatedAt: null,
    });
  });

  it("names its rows from the profile's first visible Home rows", async () => {
    render(<HomeLayoutPreview document={{}} profileId={PROFILE_ID} />);
    expect(await screen.findByText("Trending films")).toBeInTheDocument();
    expect(screen.getByText("Watchlist")).toBeInTheDocument();
    expect(screen.getByText("Top shows")).toBeInTheDocument();
    expect(screen.queryByText("Fourth row")).not.toBeInTheDocument();
    expect(screen.queryByText("Hidden row")).not.toBeInTheDocument();
    expect(getHomeLayout).toHaveBeenCalledWith(PROFILE_ID);
    expect(screen.getByTestId("home-preview")).toHaveAttribute("aria-hidden", "true");
    expect(screen.getByText("Rough preview: sizes are to scale, artwork is not.")).toBeInTheDocument();
  });

  it("still draws, with placeholder row names, when the Home layout can't be read", async () => {
    getHomeLayout.mockRejectedValue(new Error("down"));
    render(<HomeLayoutPreview document={{}} profileId={PROFILE_ID} />);
    await waitFor(() => expect(getHomeLayout).toHaveBeenCalled());
    expect(screen.getByText("Popular movies")).toBeInTheDocument();
    expect(screen.getByTestId("home-preview")).toBeInTheDocument();
  });

  it("hides the hero band with the hero off", () => {
    const { rerender } = render(<HomeLayoutPreview document={{}} profileId={PROFILE_ID} />);
    expect(screen.getByTestId("home-preview-hero")).toBeInTheDocument();
    rerender(<HomeLayoutPreview document={layout({ hero_section_enabled: bool(false) })} profileId={PROFILE_ID} />);
    expect(screen.queryByTestId("home-preview-hero")).not.toBeInTheDocument();
  });

  it("fills the frame with the backdrop only with the full-screen backdrop on", () => {
    const { rerender } = render(<HomeLayoutPreview document={{}} profileId={PROFILE_ID} />);
    expect(screen.getByTestId("home-preview-hero").style.height).toBe("100%");
    rerender(<HomeLayoutPreview document={layout({ modern_hero_full_screen_backdrop: bool(false) })} profileId={PROFILE_ID} />);
    expect(screen.getByTestId("home-preview-hero").style.height).not.toBe("100%");
  });

  it("sizes cards from the poster width, shape and corners", () => {
    const { rerender } = render(<HomeLayoutPreview document={layout({ continue_watching_enabled: bool(false) })} profileId={PROFILE_ID} />);
    // Landscape at 126dp, in a 480px-wide frame (half the TV's 960dp): 126 × 1.24 × 1.34 / 2.
    expect(firstCardWidth()).toBe("104.7px");
    rerender(
      <HomeLayoutPreview
        document={layout({ continue_watching_enabled: bool(false), poster_card_width_dp: int(140), poster_card_height_dp: int(210) })}
        profileId={PROFILE_ID}
      />
    );
    expect(firstCardWidth()).toBe("116.3px");
    rerender(
      <HomeLayoutPreview
        document={layout({ continue_watching_enabled: bool(false), modern_landscape_posters_enabled: bool(false), poster_card_corner_radius_dp: int(16) })}
        profileId={PROFILE_ID}
      />
    );
    const card = screen.getAllByTestId("home-preview-card")[0]!;
    expect(card.style.width).toBe("57.2px");
    expect(card.style.borderRadius).toBe("8px");
  });

  it("leads with Continue Watching in its card style, and leaves it out when off", () => {
    const { rerender } = render(<HomeLayoutPreview document={layout({ continue_watching_card_style: { type: "string", value: "WIDE" } })} profileId={PROFILE_ID} />);
    expect(screen.getByText("Continue Watching")).toBeInTheDocument();
    expect(firstCardWidth()).toBe("132.3px");
    rerender(<HomeLayoutPreview document={layout({ continue_watching_enabled: bool(false) })} profileId={PROFILE_ID} />);
    expect(screen.queryByText("Continue Watching")).not.toBeInTheDocument();
  });
});
