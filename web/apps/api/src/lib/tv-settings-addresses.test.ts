import { describe, expect, it } from "vitest";
import { keepAddressSettings, withoutAddressSettings } from "./tv-settings-addresses.js";

const ADDON = "https://addon.example/KEY123";
const text = (value: string) => ({ type: "string", value });

const STORED = {
  version: 1,
  features: {
    live_tv_settings: {
      live_tv_enabled: { type: "boolean", value: true },
      xmltv_urls: text(JSON.stringify({ [ADDON]: "http://guide.example/xmltv.php?username=me&password=hunter2" })),
      live_tv_favourites: { type: "string_set", value: [`addon:${ADDON}:tv:all|bbc1`] },
      [`live_tv_genre:addon:${ADDON}:tv:all`]: text("News"),
    },
    layout_settings: {
      selected_layout: text("MODERN"),
      custom_poster_url_pattern: text("https://posters.example/KEY456/{imdb_id}.jpg"),
    },
    stream_badges: { stream_badge_rules: text('{"imports":[{"sourceUrl":"https://badges.example/pack.json"}]}') },
  },
};

describe("withoutAddressSettings", () => {
  it("leaves out every setting with an address in its name or value, and keeps the rest", () => {
    const shown = withoutAddressSettings(STORED);
    expect(shown).toEqual({
      version: 1,
      features: {
        live_tv_settings: { live_tv_enabled: { type: "boolean", value: true } },
        layout_settings: { selected_layout: text("MODERN") },
        stream_badges: STORED.features.stream_badges,
      },
    });
    expect(JSON.stringify(shown)).not.toMatch(/KEY123|KEY456|hunter2/);
  });

  it("sees an address whose slashes were escaped, and one outside the features", () => {
    expect(
      withoutAddressSettings({
        backup: "https://x.example/KEY",
        features: { new_feature: { url: text('{"a":"https:\\/\\/x.example\\/KEY"}') }, odd: "http://x.example" },
      })
    ).toEqual({ features: { new_feature: {} } });
  });

  it("gives an empty document for anything that isn't one", () => {
    expect(withoutAddressSettings(null)).toEqual({});
    expect(withoutAddressSettings(["https://x.example"])).toEqual({});
  });
});

describe("keepAddressSettings", () => {
  it("puts back what the helper wasn't shown, so saving what they were sent changes nothing", () => {
    expect(keepAddressSettings(withoutAddressSettings(STORED), STORED)).toEqual(STORED);
  });

  it("keeps the helper's own edits, and settings they removed stay removed", () => {
    const saved = keepAddressSettings({ version: 1, features: { layout_settings: { selected_layout: text("CLASSIC") } } }, STORED);
    expect(saved.features).toEqual({
      layout_settings: {
        selected_layout: text("CLASSIC"),
        custom_poster_url_pattern: STORED.features.layout_settings.custom_poster_url_pattern,
      },
      live_tv_settings: {
        xmltv_urls: STORED.features.live_tv_settings.xmltv_urls,
        live_tv_favourites: STORED.features.live_tv_settings.live_tv_favourites,
        [`live_tv_genre:addon:${ADDON}:tv:all`]: text("News"),
      },
    });
  });

  it("takes an address the helper sent over the stored one", () => {
    const mine = text('{"https://mine.example":"https://mine.example/guide.xml"}');
    const saved = keepAddressSettings({ features: { live_tv_settings: { xmltv_urls: mine } } }, STORED) as typeof STORED;
    expect(saved.features.live_tv_settings.xmltv_urls).toEqual(mine);
  });

  it("changes nothing when there is nothing to put back", () => {
    const sent = { version: 1 };
    expect(keepAddressSettings(sent, {})).toEqual(sent);
    expect(keepAddressSettings(sent, null)).toEqual(sent);
  });

  it("reads a very long setting without an address at once", () => {
    const long = { features: { player_settings: { note: text("a".repeat(700_000)) } } };
    const started = performance.now();
    expect(withoutAddressSettings(long)).toEqual(long);
    // Under 10 ms; it took minutes when the check started over at each letter.
    expect(performance.now() - started).toBeLessThan(2_000);
  });
});
