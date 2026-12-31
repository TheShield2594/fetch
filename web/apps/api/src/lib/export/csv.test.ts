import { describe, expect, it } from "vitest";
import { parseCsv } from "./csv.js";

describe("parseCsv limits", () => {
  it("skips blank lines, whatever ends them", () => {
    expect(parseCsv("\n\r\na,b\n\n1,2\r\n\r\n")).toEqual([["a", "b"], ["1", "2"]]);
  });

  it("holds nothing for a file of only line breaks", () => {
    expect(parseCsv("\n".repeat(5_000_000), { rows: 1, cells: 1 })).toEqual([]);
  });

  it("gives up at the row or cell past the limit", () => {
    const limits = { rows: 2, cells: 6 };
    expect(parseCsv("a\nb\n", limits)).toHaveLength(2);
    expect(parseCsv("a\nb\nc\n", limits)).toBeNull();
    expect(parseCsv("a\nb\nc", limits)).toBeNull();
    expect(parseCsv(",".repeat(20), limits)).toBeNull();
  });
});
