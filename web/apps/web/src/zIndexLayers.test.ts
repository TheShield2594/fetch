import { describe, expect, it } from "vitest";
import config from "../tailwind.config";

/**
 * The named stacking layers (#1070). The order is the contract: every shell
 * surface and overlay takes one of these names, so a pair of them landing in
 * the wrong order is the bug class the scale exists to rule out.
 */
const layers = config.theme.extend.zIndex;
const z = (name: keyof typeof layers) => Number(layers[name]);

describe("z-index layers", () => {
  it("runs lowest to highest in the order the config documents", () => {
    const order = Object.keys(layers) as (keyof typeof layers)[];
    expect(order).toEqual([
      "sticky",
      "header",
      "rail",
      "overlay",
      "overlay-nested",
      "palette",
      "update",
      "sheet",
      "toast",
      "blocking",
    ]);
    const values = order.map(z);
    expect(values).toEqual([...values].sort((a, b) => a - b));
    expect(new Set(values).size).toBe(values.length);
  });

  it("keeps an in-page sticky bar under the top bar and the rail", () => {
    expect(z("sticky")).toBeLessThan(z("header"));
    expect(z("sticky")).toBeLessThan(z("rail"));
  });

  it("raises a toast over the profile sheet", () => {
    expect(z("toast")).toBeGreaterThan(z("sheet"));
  });

  // The sheet's focus trap makes everything outside it inert. Drawn over the
  // sheet, the update prompt was visible but dead, covered the sheet's discard
  // confirmation, and its Reload could throw away an unsaved draft.
  it("keeps the update prompt under the profile sheet", () => {
    expect(z("update")).toBeLessThan(z("sheet"));
  });
});
