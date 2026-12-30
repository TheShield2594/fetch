import { describe, expect, it } from "vitest";
import { stripTrailingSlashes } from "./strip-trailing-slashes.js";

describe("stripTrailingSlashes", () => {
  it.each([
    ["https://tv.example/", "https://tv.example"],
    ["https://tv.example/base///", "https://tv.example/base"],
    ["https://tv.example//base", "https://tv.example//base"],
    ["///", ""],
    ["", ""],
  ])("%j becomes %j", (value, expected) => {
    expect(stripTrailingSlashes(value)).toBe(expected);
  });

  // The regex it replaces needs minutes for this one.
  it("takes a long run of slashes that isn't at the end in its stride", () => {
    const value = `${"/".repeat(1_000_000)}x`;
    const started = performance.now();
    expect(stripTrailingSlashes(value)).toBe(value);
    expect(performance.now() - started).toBeLessThan(1_000);
  });
});
