import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import { AppearancePreview } from "./AppearancePreview";

const theme = (entries: Record<string, unknown>): TvSettingsDocument => ({ version: 1, features: { theme_settings: entries } });
const str = (value: string) => ({ type: "string", value });
const bool = (value: boolean) => ({ type: "boolean", value });

const play = () => screen.getByTestId("appearance-preview-play");
const tile = () => screen.getByTestId("appearance-preview");

describe("AppearancePreview", () => {
  it("draws Fetch red on Fetch's ground by default, in Schibsted Grotesk", () => {
    render(<AppearancePreview document={{}} />);
    expect(screen.getByRole("img", { name: "Preview of the TV's colours and font" })).toBeInTheDocument();
    expect(play().style.background).toBe("rgb(220, 43, 51)");
    expect(play().style.color).toBe("rgb(255, 255, 255)");
    expect(tile().style.background).toBe("rgb(10, 10, 11)");
    expect(tile().style.fontFamily).toContain("Schibsted Grotesk");
    expect(screen.queryByText(/shown in a similar font/)).not.toBeInTheDocument();
  });

  it("switches the accent with the theme", () => {
    const { rerender } = render(<AppearancePreview document={theme({ selected_theme: str("OCEAN") })} />);
    expect(play().style.background).toBe("rgb(76, 181, 245)");
    expect(play().style.color).toBe("rgb(10, 15, 20)");
    rerender(<AppearancePreview document={theme({ selected_theme: str("EMERALD") })} />);
    expect(play().style.background).toBe("rgb(61, 214, 140)");
  });

  it("goes pure black with AMOLED, and takes the cards with it with pure-black surfaces", () => {
    const { rerender } = render(<AppearancePreview document={theme({ amoled_mode: bool(true) })} />);
    expect(tile().style.background).toBe("rgb(0, 0, 0)");
    const card = () => tile().querySelector<HTMLElement>("span.aspect-\\[2\\/3\\]")!;
    expect(card().style.background).toBe("rgb(21, 21, 23)");
    rerender(<AppearancePreview document={theme({ amoled_mode: bool(true), amoled_surfaces_mode: bool(true) })} />);
    expect(card().style.background).toBe("rgb(0, 0, 0)");
  });

  it("draws a Custom theme from its colours, as a gradient when they differ", () => {
    const { rerender } = render(
      <AppearancePreview document={theme({ selected_theme: str("CUSTOM"), custom_theme_colors: str("#112233,#445566,#778899") })} />
    );
    expect(play().style.background).toContain("linear-gradient");
    rerender(<AppearancePreview document={theme({ selected_theme: str("CUSTOM"), custom_theme_colors: str("#FFEE00,#FFEE00,#FFEE00") })} />);
    expect(play().style.background).toBe("rgb(255, 238, 0)");
    // A dark label reads better on yellow.
    expect(play().style.color).toBe("rgb(0, 0, 0)");
  });

  it("sets the chosen font and says when a similar one stands in", () => {
    render(<AppearancePreview document={theme({ selected_font: str("DM_SANS") })} />);
    expect(tile().style.fontFamily).toContain("DM Sans");
    expect(screen.getByText(/Font: DM Sans \(shown in a similar font\)/)).toBeInTheDocument();
  });
});
