import { describe, expect, it } from "vitest";
import { printable } from "./printable.js";

describe("printable", () => {
  it("takes out what could drive a terminal or forge a line, and nothing else", () => {
    expect(printable("Kids\u001b[2J\r\nadmin\u009b1m\u202e")).toBe("Kids?[2J??admin?1m?");
    expect(printable("Zoë 👨‍👩‍👧 日本")).toBe("Zoë 👨‍👩‍👧 日本");
  });
});
