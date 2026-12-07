import { Play } from "lucide-react";
import { readAppearancePreview, type TvSettingsDocument } from "@fetch/shared/tv-settings";

/**
 * A corner of the TV drawn in the Appearance page's current choices (saved or
 * not): the theme's ground, a card and a focused card, the Play button in the
 * accent, and a line of text in the chosen font. Fonts other than Schibsted
 * Grotesk aren't on the website, so a similar one stands in for them.
 */
export function AppearancePreview({ document }: { document: TvSettingsDocument }) {
  const look = readAppearancePreview(document);

  return (
    <div className="space-y-2">
      <div
        role="img"
        aria-label="Preview of the TV's colours and font"
        data-testid="appearance-preview"
        className="overflow-hidden rounded-xl border p-4"
        style={{ borderColor: "var(--border-strong)", background: look.background, fontFamily: look.fontFamily }}
      >
        <div aria-hidden="true" className="space-y-3">
          <div className="flex items-center gap-3">
            <span
              data-testid="appearance-preview-play"
              className="inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-sm font-semibold"
              style={{ background: look.accentFill, color: look.onAccent }}
            >
              <Play size={14} fill="currentColor" /> Play
            </span>
            <span className="text-sm font-semibold" style={{ color: "#ffffff" }}>
              Continue Watching
            </span>
          </div>
          <div className="flex gap-3">
            <span className="block aspect-[2/3] w-16 rounded-md" style={{ background: look.card }} />
            <span
              data-testid="appearance-preview-focused"
              className="block aspect-[2/3] w-16 rounded-md"
              style={{ background: look.focusBackground, outline: "2px solid #ffffff", outlineOffset: "2px" }}
            />
            <span className="block aspect-[2/3] w-16 rounded-md" style={{ background: look.card }} />
          </div>
          <p className="text-xs" style={{ color: "#b3b3b3" }}>
            Season 2 · Episode 4 · 42 min left
          </p>
        </div>
      </div>
      <p className="text-xs" style={{ color: "var(--text-mute)" }}>
        Font: {look.fontLabel}
        {look.fontAvailable ? "" : " (shown in a similar font)"}. Updates as you change the theme, AMOLED and font,
        before you save.
      </p>
    </div>
  );
}
