import { LAYOUT_FEATURE, readSetting, readTvValue, type TvSettingsDocument } from "@fetch/shared/tv-settings";
import { useHomeRows } from "./HomeRowsPreview";
import { useBoxWidth } from "./useBoxWidth";

/*
 * Sizes in the TV's dp on its 960×540 screen, from `rememberModernHomeLayout`
 * (app/.../ui/screens/home/ModernHomeLayout.kt) and the theme's tokens.
 */
const TV_WIDTH_DP = 960;
const TV_HEIGHT_DP = 540;
const ROW_TITLE_DP = 20;
const ROW_TITLE_BOTTOM_DP = 14;
const ROW_SPACING_DP = 24;
const FOCUS_ALLOWANCE_DP = 8;
const ROWS_MAX_FRACTION = 0.66;
const NO_HERO_TOP_DP = 80;
const SIDE_PADDING_DP = 48;
const LABEL_DP = 12;
/** The theme's card radius (`FetchTheme.radii.sm`), for "Follow the theme". */
const THEME_RADIUS_DP = 8;

/** Rows to name when the profile's Home layout can't be read. */
const PLACEHOLDER_ROWS = ["Popular movies", "Popular shows", "New releases"];

const num = (value: unknown, fallback: number): number => (typeof value === "number" ? value : fallback);

type Card = { width: number; height: number };

/** The card sizes the TV works out from the poster settings, in dp. */
export const homeCardSizes = (document: TvSettingsDocument) => {
  const setting = (key: string) => readSetting(document, LAYOUT_FEATURE, key);
  const baseWidth = num(setting("poster_card_width_dp"), 126);
  // Not a field of its own: the TV keeps it at 3:2 with the width.
  const baseHeight = num(readTvValue(document, LAYOUT_FEATURE, "poster_card_height_dp"), Math.round((baseWidth * 3) / 2));
  const landscape = setting("modern_landscape_posters_enabled") !== false;
  const portrait: Card = { width: baseWidth * 0.84 * 1.08, height: baseHeight * 0.84 * 1.08 };
  const wideWidth = baseWidth * 1.24 * 1.34;
  const catalog: Card = landscape ? { width: wideWidth, height: wideWidth / 1.77 } : portrait;
  const style = String(setting("continue_watching_card_style") ?? "CARD");
  const continueWatching: Card =
    style === "POSTER"
      ? portrait
      : style === "WIDE"
        ? { width: baseWidth * 2.1, height: baseWidth * 2.1 * 0.4 }
        : { width: baseWidth * 1.24 * 1.34, height: (baseWidth * 1.24 * 1.34) / 1.77 };
  return { catalog, continueWatching, landscape };
};

/**
 * A rough Home screen in the Layout page's current choices (saved or not):
 * the hero, Continue Watching in its card style, and the profile's first
 * rows, with grey cards at the TV's sizes. No artwork is fetched.
 */
export function HomeLayoutPreview({ document, profileId }: { document: TvSettingsDocument; profileId: string }) {
  const [frameRef, width] = useBoxWidth<HTMLDivElement>(480);
  const { rows } = useHomeRows(profileId);
  const setting = (key: string) => readSetting(document, LAYOUT_FEATURE, key);

  const scale = width / TV_WIDTH_DP;
  const px = (dp: number) => `${Math.round(dp * scale * 10) / 10}px`;
  const hero = setting("hero_section_enabled") !== false;
  const fullBackdrop = hero && setting("modern_hero_full_screen_backdrop") !== false;
  const continueWatching = setting("continue_watching_enabled") !== false;
  const labels = setting("poster_labels_enabled") !== false;
  const radiusSetting = num(setting("poster_card_corner_radius_dp"), -1);
  const radius = radiusSetting < 0 ? THEME_RADIUS_DP : radiusSetting;
  const { catalog, continueWatching: cwCard, landscape } = homeCardSizes(document);

  const names = (rows ?? [])
    .filter((row) => !row.hidden && row.source !== "builtin")
    .slice(0, 3)
    .map((row) => row.title);
  const rowNames = names.length > 0 ? names : PLACEHOLDER_ROWS;

  const firstCardHeight = continueWatching ? Math.max(cwCard.height, catalog.height) : catalog.height;
  const twoRows = (ROW_TITLE_DP + ROW_TITLE_BOTTOM_DP) * 2 + firstCardHeight + catalog.height + ROW_SPACING_DP + FOCUS_ALLOWANCE_DP;
  const rowsHeight = hero
    ? Math.min(Math.max(TV_HEIGHT_DP * (landscape ? 0.49 : 0.52), twoRows), TV_HEIGHT_DP * ROWS_MAX_FRACTION)
    : TV_HEIGHT_DP - NO_HERO_TOP_DP;
  const heroHeight = TV_HEIGHT_DP - rowsHeight;

  const row = (title: string, card: Card, key: string) => (
    <div key={key} style={{ marginBottom: px(ROW_SPACING_DP) }}>
      <div
        className="truncate font-semibold"
        style={{ height: px(ROW_TITLE_DP), marginBottom: px(ROW_TITLE_BOTTOM_DP), fontSize: px(14), lineHeight: px(ROW_TITLE_DP), color: "#ffffff" }}
      >
        {title}
      </div>
      <div className="flex" style={{ gap: px(12) }}>
        {Array.from({ length: 8 }, (_, index) => (
          <div key={index} className="flex-none">
            <div
              data-testid="home-preview-card"
              style={{ width: px(card.width), height: px(card.height), borderRadius: px(radius), background: "#2d2d2d" }}
            />
            {labels && (
              <div
                style={{ width: px(card.width * 0.7), height: px(LABEL_DP * 0.6), marginTop: px(6), borderRadius: px(2), background: "#3a3a3a" }}
              />
            )}
          </div>
        ))}
      </div>
    </div>
  );

  return (
    <figure className="space-y-2">
      <div
        ref={frameRef}
        aria-hidden="true"
        data-testid="home-preview"
        className="relative aspect-video w-full overflow-hidden rounded-xl border"
        style={{ borderColor: "var(--border-strong)", background: "#0a0a0b", fontFamily: '"Schibsted Grotesk", sans-serif' }}
      >
        {hero && (
          <div
            data-testid="home-preview-hero"
            className="absolute inset-x-0 top-0"
            style={{
              height: fullBackdrop ? "100%" : px(heroHeight),
              background: fullBackdrop
                ? "linear-gradient(180deg, #3b4350 0%, #262b33 45%, #0a0a0b 80%)"
                : "linear-gradient(180deg, #3b4350 0%, #262b33 70%, #0a0a0b 100%)",
            }}
          >
            <div className="absolute" style={{ left: px(SIDE_PADDING_DP), top: px(heroHeight * 0.35) }}>
              <div style={{ width: px(220), height: px(28), borderRadius: px(4), background: "rgba(255,255,255,0.85)" }} />
              <div style={{ width: px(300), height: px(10), marginTop: px(12), borderRadius: px(2), background: "rgba(255,255,255,0.35)" }} />
              <div style={{ width: px(260), height: px(10), marginTop: px(6), borderRadius: px(2), background: "rgba(255,255,255,0.35)" }} />
            </div>
          </div>
        )}
        <div className="absolute inset-x-0" style={{ top: px(heroHeight), paddingLeft: px(SIDE_PADDING_DP) }}>
          {continueWatching && row("Continue Watching", cwCard, "continue-watching")}
          {rowNames.map((name, index) => row(name, catalog, `row-${index}`))}
        </div>
      </div>
      <figcaption className="text-xs" style={{ color: "var(--text-mute)" }}>
        Rough preview: sizes are to scale, artwork is not.
      </figcaption>
    </figure>
  );
}
