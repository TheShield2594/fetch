import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import { SubtitlePreview, subtitleBottomFraction } from "./SubtitlePreview";

const player = (entries: Record<string, unknown>): TvSettingsDocument => ({ version: 1, features: { player_settings: entries } });

const sample = () => screen.getByTestId("subtitle-sample");

describe("SubtitlePreview", () => {
  it("draws the TV's defaults: white, regular, outlined, 24sp on a 960dp screen", () => {
    render(<SubtitlePreview document={{}} />);
    expect(screen.getByRole("img", { name: "Preview of subtitles on the TV" })).toBeInTheDocument();
    expect(sample()).toHaveAttribute("aria-hidden", "true");
    // The box isn't laid out in tests, so it counts as 480px wide: half the TV's 960dp.
    expect(sample().style.fontSize).toBe("12px");
    expect(sample().style.fontWeight).toBe("400");
    expect(sample().style.color).toBe("rgb(255, 255, 255)");
    // An opaque black outline. Serialized the way a browser does, as rgb().
    expect(sample().style.textShadow).toContain("rgb(0, 0, 0)");
  });

  it("follows size, bold, colours and outline", () => {
    render(
      <SubtitlePreview
        document={player({
          subtitle_size: { type: "int", value: 150 },
          subtitle_bold: { type: "boolean", value: true },
          subtitle_text_color: { type: "int", value: -256 }, // #ffff00
          subtitle_outline_enabled: { type: "boolean", value: false },
        })}
      />
    );
    expect(sample().style.fontSize).toBe("18px");
    expect(sample().style.fontWeight).toBe("700");
    expect(sample().style.color).toBe("rgb(255, 255, 0)");
    expect(sample().style.textShadow).toBe("none");
  });

  it("shows the HDR colour and brightness with Show HDR on", async () => {
    render(
      <SubtitlePreview
        document={player({
          // The caption-style key is unset, so it reads as the TV's caption style; on HDR video
          // the HDR style still wins, as on the TV.
          subtitle_hdr_style_enabled: { type: "boolean", value: true },
          subtitle_hdr_text_color: { type: "int", value: -8355712 }, // #808080
          subtitle_hdr_brightness: { type: "int", value: 60 },
        })}
      />
    );
    expect(sample().style.opacity).toBe("1");
    await userEvent.click(screen.getByRole("switch", { name: "Show HDR" }));
    expect(sample().style.color).toBe("rgb(128, 128, 128)");
    expect(sample().style.opacity).toBe("0.6");
  });

  it("shows the HDR style over the TV's caption settings, as the TV does on HDR video", async () => {
    render(
      <SubtitlePreview
        document={player({
          subtitle_use_system_caption_style: { type: "boolean", value: true },
          subtitle_hdr_style_enabled: { type: "boolean", value: true },
          subtitle_hdr_text_color: { type: "int", value: -8355712 }, // #808080
          subtitle_size: { type: "int", value: 150 },
        })}
      />
    );
    expect(screen.getByText("Uses the TV's caption settings.")).toBeInTheDocument();
    expect(sample().style.fontSize).toBe("12px");
    await userEvent.click(screen.getByRole("switch", { name: "Show HDR" }));
    expect(sample().style.color).toBe("rgb(128, 128, 128)");
    expect(sample().style.fontSize).toBe("18px");
  });

  it("offers no HDR switch while the HDR style is off", () => {
    render(<SubtitlePreview document={{}} />);
    expect(screen.queryByRole("switch", { name: "Show HDR" })).not.toBeInTheDocument();
  });

  it("shows the default style with the TV's caption settings in use", () => {
    render(
      <SubtitlePreview
        document={player({
          subtitle_use_system_caption_style: { type: "boolean", value: true },
          subtitle_size: { type: "int", value: 200 },
          subtitle_bold: { type: "boolean", value: true },
        })}
      />
    );
    expect(sample().style.fontSize).toBe("12px");
    expect(sample().style.fontWeight).toBe("400");
    expect(screen.getByText("Uses the TV's caption settings.")).toBeInTheDocument();
  });

  it("puts the line where the TV does", () => {
    expect(subtitleBottomFraction(0)).toBeCloseTo(0.06);
    expect(subtitleBottomFraction(-20)).toBe(0);
    expect(subtitleBottomFraction(50)).toBeCloseTo(0.125 + 0.875 * 0.26);
  });
});
