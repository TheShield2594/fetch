import { describe, expect, it } from "vitest";
import { listOrderFingerprint } from "./list-order.js";

const a = { type: "movie", imdbId: "tt1" };
const b = { type: "series", imdbId: "tt2" };
const c = { type: "movie", imdbId: "tt3" };

describe("listOrderFingerprint", () => {
  it("is the same for the same titles in the same order", () => {
    expect(listOrderFingerprint([a, b, c])).toBe(listOrderFingerprint([{ ...a }, { ...b }, { ...c }]));
  });

  it("differs when the order differs", () => {
    expect(listOrderFingerprint([a, b, c])).not.toBe(listOrderFingerprint([a, c, b]));
  });

  it("differs between a stretch and its prefix, and between types", () => {
    expect(listOrderFingerprint([a, b])).not.toBe(listOrderFingerprint([a]));
    expect(listOrderFingerprint([a])).not.toBe(listOrderFingerprint([{ type: "series", imdbId: "tt1" }]));
  });

  it("ignores extra fields on the refs", () => {
    expect(listOrderFingerprint([{ ...a, position: 3 } as typeof a])).toBe(listOrderFingerprint([a]));
  });

  it("has a value for an empty order", () => {
    expect(listOrderFingerprint([])).toMatch(/^[0-9a-z]+$/);
  });
});
