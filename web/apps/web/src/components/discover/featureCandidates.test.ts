import { describe, expect, it } from "vitest";
import type { TrendingMeta } from "../../api";
import { FEATURE_MAX, pickFeatureCandidates } from "./featureCandidates";

/*
 * Which titles Discover's lead holds (#1083), and the personal pick that can
 * lead it (#1084).
 */

const title = (name: string, background = true): TrendingMeta => ({
  id: `tt-${name.toLowerCase()}`,
  name,
  type: "movie",
  ...(background ? { background: `https://img.example/${name}.jpg` } : {}),
});
const TRENDING = [title("Arrival"), title("Solaris", false), title("Stalker"), title("Mirror")];
const none = new Set<string>();
const names = (list: readonly TrendingMeta[]) => list.map((m) => m.name);

describe("pickFeatureCandidates", () => {
  it("keeps unseen, unsaved trending titles, those with a backdrop first", () => {
    const picked = pickFeatureCandidates(TRENDING, new Set(["tt-stalker"]), new Set(["tt-mirror"]));

    expect(names(picked)).toEqual(["Arrival", "Solaris"]);
    expect(picked.every((m) => m.pickReason === undefined)).toBe(true);
  });

  it("leads with the first personal pick, with its reason, and keeps the rest trending", () => {
    const dark = title("Dark");
    const picked = pickFeatureCandidates(TRENDING, none, none, [
      { item: dark, reason: "Because you watched Fargo" },
      { item: title("Ozark"), reason: "Because you watched Fargo" },
    ]);

    expect(names(picked)).toEqual(["Dark", "Arrival", "Stalker", "Mirror", "Solaris"]);
    expect(picked[0]?.pickReason).toBe("Because you watched Fargo");
    expect(picked.slice(1).every((m) => m.pickReason === undefined)).toBe(true);
    expect(picked).toHaveLength(FEATURE_MAX);
  });

  it("skips personal picks already watched or saved", () => {
    const picked = pickFeatureCandidates(TRENDING, new Set(["tt-dark"]), new Set(["tt-ozark"]), [
      { item: title("Dark"), reason: "Because you watched Fargo" },
      { item: title("Ozark"), reason: "Because you watched Fargo" },
      { item: title("Severance"), reason: "Picked for you" },
    ]);

    expect(picked[0]?.name).toBe("Severance");
    expect(picked[0]?.pickReason).toBe("Picked for you");
  });

  it("doesn't show a personal pick that is also trending twice", () => {
    const picked = pickFeatureCandidates(TRENDING, none, none, [{ item: TRENDING[2]!, reason: "Picked for you" }]);

    expect(names(picked)).toEqual(["Stalker", "Arrival", "Mirror", "Solaris"]);
  });
});
