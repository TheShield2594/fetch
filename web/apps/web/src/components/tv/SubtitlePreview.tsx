import { useId, useState, type CSSProperties } from "react";
import { ARGB_WHITE, PLAYER_FEATURE, argbToCss, readSetting, type TvSettingsDocument } from "@fetch/shared/tv-settings";
import { useBoxWidth } from "./useBoxWidth";

/** The TV's screen in dp, and its subtitle size at 100% (`SubtitleViewStyle.kt`: 24sp). */
const TV_WIDTH_DP = 960;
const TV_SUBTITLE_SP = 24;

const SAMPLE_LINES = ["We should go before it gets dark.", "I'll bring the car round."];

const num = (value: unknown, fallback: number): number => (typeof value === "number" ? value : fallback);

/**
 * The line's distance from the bottom as a share of the screen, as the TV's
 * `applyFetchSubtitleStyle` works it out: a padding fraction of 6% plus the
 * offset/250, held to 0–40%, over extra padding of offset/400 for a positive offset.
 */
export const subtitleBottomFraction = (offset: number): number => {
  const fraction = Math.min(0.4, Math.max(0, 0.06 + offset / 250));
  const extra = Math.max(0, offset / 400);
  return extra + (1 - extra) * fraction;
};

/**
 * A sample subtitle over a dark still, in the style the Subtitles page has
 * now (saved or not): size, bold, colours, outline and position, and the HDR
 * style when "Show HDR" is on. Sizes follow the TV's: 24sp at 100% on a
 * 960×540dp screen, scaled to the box.
 */
export function SubtitlePreview({ document }: { document: TvSettingsDocument }) {
  const hdrId = useId();
  const [boxRef, width] = useBoxWidth<HTMLDivElement>(480);
  const [showHdr, setShowHdr] = useState(false);
  const setting = (key: string) => readSetting(document, PLAYER_FEATURE, key);

  const hdrEnabled = setting("subtitle_hdr_style_enabled") === true;
  const hdr = hdrEnabled && showHdr;
  // On HDR video the TV's HDR style replaces the system caption style (SubtitleStyleSettings.forVideo).
  const system = !hdr && setting("subtitle_use_system_caption_style") === true;
  const size = system ? 100 : num(setting("subtitle_size"), 100);
  const offset = num(setting("subtitle_vertical_offset"), 5);
  const bold = !system && setting("subtitle_bold") === true;
  const textColor = system ? ARGB_WHITE : num(setting(hdr ? "subtitle_hdr_text_color" : "subtitle_text_color"), ARGB_WHITE);
  const background = system ? 0 : num(setting("subtitle_background_color"), 0);
  const outline = system || setting("subtitle_outline_enabled") !== false;
  const outlineColor = system ? -16777216 : num(setting("subtitle_outline_color"), -16777216);

  const scale = width / TV_WIDTH_DP;
  const fontPx = Math.round(TV_SUBTITLE_SP * scale * (size / 100) * 10) / 10;
  const stroke = Math.max(1, Math.round(fontPx * 0.06 * 10) / 10);
  const outlineCss = argbToCss(outlineColor);

  const sampleStyle: CSSProperties = {
    fontSize: `${fontPx}px`,
    fontWeight: bold ? 700 : 400,
    color: argbToCss(textColor),
    opacity: hdr ? num(setting("subtitle_hdr_brightness"), 40) / 100 : 1,
    textShadow: outline
      ? [`-${stroke}px -${stroke}px`, `${stroke}px -${stroke}px`, `-${stroke}px ${stroke}px`, `${stroke}px ${stroke}px`]
          .map((at) => `${at} 0 ${outlineCss}`)
          .join(", ")
      : "none",
  };

  return (
    <div className="space-y-2">
      <div
        ref={boxRef}
        role="img"
        aria-label="Preview of subtitles on the TV"
        className="relative aspect-video w-full overflow-hidden rounded-xl border"
        style={{
          borderColor: "var(--border-strong)",
          background: "radial-gradient(ellipse at 30% 35%, #3a4a5c 0%, #1b2430 45%, #07090c 100%)",
        }}
      >
        <div
          aria-hidden="true"
          data-testid="subtitle-sample"
          className="absolute inset-x-0 text-center leading-snug"
          style={{ ...sampleStyle, bottom: `${subtitleBottomFraction(offset) * 100}%`, fontFamily: "Roboto, Arial, sans-serif" }}
        >
          {SAMPLE_LINES.map((line) => (
            <div key={line}>
              <span className="px-[0.2em]" style={{ background: argbToCss(background) }}>
                {line}
              </span>
            </div>
          ))}
        </div>
      </div>
      <div className="flex flex-wrap items-center justify-between gap-3 text-xs" style={{ color: "var(--text-mute)" }}>
        <span>{system ? "Uses the TV's caption settings." : "Updates as you change the style, before you save."}</span>
        {hdrEnabled && (
          <label htmlFor={hdrId} className="flex items-center gap-2" style={{ color: "var(--text-dim)" }}>
            Show HDR
            <input
              id={hdrId}
              type="checkbox"
              role="switch"
              className="switch-control"
              checked={showHdr}
              onChange={(e) => setShowHdr(e.target.checked)}
            />
          </label>
        )}
      </div>
    </div>
  );
}
